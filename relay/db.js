// Suki Relay — penyimpanan permanen (SQLite via sql.js).
//
// SQLite murni-JS (WASM) — TIDAK butuh toolchain C++/node-gyp di VPS,
// jadi `npm install` di /opt/suki-relay cukup. File database: suki.db
// di folder relay. Kalau sql.js gagal dimuat (mis. npm install belum
// jalan), semua fungsi jadi no-op dan relay tetap jalan seperti
// sebelumnya (rules dari file, tanpa riwayat permanen).
//
// Tabel:
// - chat_history: semua pesan yang lewat relay (owner + agen) — riwayat
//   permanen di server, bukan cuma JSON lokal di HP (maks 100 pesan).
// - pins: pesan yang di-pin (sinkron dengan aplikasi).
// - agent_rules: memori/rules tiap agen — disalin dari rules.json saat
//   pertama start; setelah itu database yang jadi sumber utama.
// - tasks: cermin feed papan MCP — dipakai kalau feed gagal diambil.
// - a2a_tasks: task A2A (Agent2Agent v1.0.1) — status + hasil ringkas.
// - a2a_messages: pesan di dalam task A2A (dedupe lewat message_id).
// - a2a_push_configs: config webhook push notification per task A2A (2.7.0).
'use strict';

const fs = require('fs');
const path = require('path');

const DB_PATH = path.join(__dirname, 'suki.db');
let SQL = null;
let db = null;
let enabled = false;

function persist() {
  if (!db) return;
  try {
    fs.writeFileSync(DB_PATH, Buffer.from(db.export()));
  } catch (err) {
    console.warn(`[relay-db] gagal tulis ${DB_PATH}: ${err.message}`);
  }
}

async function init(seedRules) {
  try {
    const initSqlJs = require('sql.js');
    SQL = await initSqlJs({
      locateFile: (f) => path.join(__dirname, 'node_modules', 'sql.js', 'dist', f),
    });
  } catch (err) {
    console.warn(`[relay-db] sql.js tidak bisa dimuat (${err.message}) — relay jalan tanpa database. Jalankan npm install di /opt/suki-relay.`);
    return false;
  }
  try {
    db = fs.existsSync(DB_PATH)
      ? new SQL.Database(fs.readFileSync(DB_PATH))
      : new SQL.Database();
    db.run(`CREATE TABLE IF NOT EXISTS chat_history (
      message_id TEXT PRIMARY KEY, agent_id TEXT NOT NULL, role TEXT NOT NULL,
      sender_name TEXT NOT NULL DEFAULT '', text TEXT NOT NULL DEFAULT '',
      image_url TEXT NOT NULL DEFAULT '', time INTEGER NOT NULL
    )`);
    db.run(`CREATE TABLE IF NOT EXISTS pins (
      key TEXT PRIMARY KEY, agent_id TEXT NOT NULL DEFAULT '',
      sender_name TEXT NOT NULL DEFAULT '', text TEXT NOT NULL DEFAULT '',
      image_url TEXT NOT NULL DEFAULT '', time INTEGER NOT NULL,
      created_at INTEGER NOT NULL
    )`);
    db.run(`CREATE TABLE IF NOT EXISTS agent_rules (
      agent_id TEXT PRIMARY KEY, rules TEXT NOT NULL DEFAULT '',
      updated_at INTEGER NOT NULL
    )`);
    db.run(`CREATE TABLE IF NOT EXISTS tasks (
      key TEXT PRIMARY KEY, agent_id TEXT NOT NULL DEFAULT '',
      title TEXT NOT NULL DEFAULT '', body TEXT NOT NULL DEFAULT '',
      status TEXT NOT NULL DEFAULT '', time TEXT NOT NULL DEFAULT '',
      updated_at INTEGER NOT NULL
    )`);
    db.run(`CREATE TABLE IF NOT EXISTS a2a_tasks (
      id TEXT PRIMARY KEY, context_id TEXT NOT NULL DEFAULT '',
      from_agent TEXT NOT NULL DEFAULT '', to_agent TEXT NOT NULL DEFAULT '',
      state TEXT NOT NULL DEFAULT '', input_text TEXT NOT NULL DEFAULT '',
      result_text TEXT NOT NULL DEFAULT '',
      created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
    )`);
    db.run(`CREATE TABLE IF NOT EXISTS a2a_messages (
      id TEXT PRIMARY KEY, task_id TEXT NOT NULL DEFAULT '',
      context_id TEXT NOT NULL DEFAULT '', role TEXT NOT NULL DEFAULT '',
      agent_id TEXT NOT NULL DEFAULT '', text TEXT NOT NULL DEFAULT '',
      time INTEGER NOT NULL
    )`);
    db.run(`CREATE TABLE IF NOT EXISTS a2a_push_configs (
      id TEXT PRIMARY KEY, task_id TEXT NOT NULL DEFAULT '',
      url TEXT NOT NULL DEFAULT '', authentication TEXT NOT NULL DEFAULT '',
      created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
    )`);
    // Seed rules dari file rules.json bila tabel masih kosong.
    const count = db.exec('SELECT COUNT(*) AS n FROM agent_rules')[0].values[0][0];
    if (count === 0 && seedRules && typeof seedRules === 'object') {
      const now = Date.now();
      const stmt = db.prepare('INSERT INTO agent_rules (agent_id, rules, updated_at) VALUES (?, ?, ?)');
      for (const [agentId, rules] of Object.entries(seedRules)) {
        if (typeof rules === 'string' && rules.trim()) stmt.run([agentId, rules, now]);
      }
      stmt.free();
      persist();
      console.log(`[relay-db] rules ${Object.keys(seedRules).length} agen disalin ke database.`);
    }
    // Prune riwayat lama (maks 2000 baris) supaya file tidak membengkak.
    db.run(`DELETE FROM chat_history WHERE message_id IN (
      SELECT message_id FROM chat_history ORDER BY time DESC LIMIT -1 OFFSET 2000
    )`);
    // Prune task A2A yang sudah terminal >30 hari (task aktif tidak disentuh).
    const thirtyDaysAgo = Date.now() - 30 * 24 * 60 * 60 * 1000;
    db.run(`DELETE FROM a2a_tasks WHERE updated_at < ? AND state IN (
      'TASK_STATE_COMPLETED', 'TASK_STATE_FAILED', 'TASK_STATE_CANCELED',
      'TASK_STATE_REJECTED', 'TASK_STATE_INPUT_REQUIRED', 'TASK_STATE_AUTH_REQUIRED'
    )`, [thirtyDaysAgo]);
    persist();
    enabled = true;
    console.log('[relay-db] SQLite aktif (suki.db).');
    return true;
  } catch (err) {
    console.warn(`[relay-db] gagal buka database (${err.message}) — relay jalan tanpa database.`);
    db = null;
    return false;
  }
}

function isEnabled() {
  return enabled;
}

function saveChat({ messageId, agentId, role, senderName, text, imageUrl, time }) {
  if (!db) return;
  try {
    db.run(
      'INSERT OR IGNORE INTO chat_history (message_id, agent_id, role, sender_name, text, image_url, time) VALUES (?, ?, ?, ?, ?, ?, ?)',
      [
        String(messageId || `m-${Date.now()}`),
        String(agentId || ''),
        String(role || 'assistant'),
        String(senderName || ''),
        String(text || ''),
        String(imageUrl || ''),
        Number(time || Date.now()),
      ]
    );
    persist();
  } catch (err) {
    console.warn(`[relay-db] saveChat gagal: ${err.message}`);
  }
}

function getHistory(limit) {
  if (!db) return [];
  const n = Math.max(1, Math.min(500, Number(limit) || 100));
  const res = db.exec(
    `SELECT message_id, agent_id, role, sender_name, text, image_url, time
     FROM (SELECT * FROM chat_history ORDER BY time DESC LIMIT ${n})
     ORDER BY time ASC`
  );
  if (!res.length) return [];
  return res[0].values.map((row) => ({
    messageId: row[0],
    agentId: row[1],
    role: row[2],
    senderName: row[3],
    text: row[4],
    imageUrl: row[5],
    time: row[6],
  }));
}

function getPins() {
  if (!db) return [];
  const res = db.exec('SELECT agent_id, sender_name, text, image_url, time FROM pins ORDER BY created_at ASC');
  if (!res.length) return [];
  return res[0].values.map((row) => ({
    agentId: row[0],
    senderName: row[1],
    text: row[2],
    imageUrl: row[3],
    time: row[4],
  }));
}

function pinKey(senderName, text, time) {
  return `${Number(time || 0)}::${String(senderName || '')}::${String(text || '').slice(0, 120)}`;
}

function savePin({ agentId, senderName, text, imageUrl, time }) {
  if (!db) return;
  try {
    db.run(
      'INSERT OR REPLACE INTO pins (key, agent_id, sender_name, text, image_url, time, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)',
      [
        pinKey(senderName, text, time),
        String(agentId || ''),
        String(senderName || ''),
        String(text || ''),
        String(imageUrl || ''),
        Number(time || 0),
        Date.now(),
      ]
    );
    persist();
  } catch (err) {
    console.warn(`[relay-db] savePin gagal: ${err.message}`);
  }
}

function deletePin({ senderName, text, time }) {
  if (!db) return;
  try {
    db.run('DELETE FROM pins WHERE key = ?', [pinKey(senderName, text, time)]);
    persist();
  } catch (err) {
    console.warn(`[relay-db] deletePin gagal: ${err.message}`);
  }
}

function getRules() {
  if (!db) return {};
  const out = {};
  const res = db.exec('SELECT agent_id, rules FROM agent_rules');
  if (res.length) {
    for (const [agentId, rules] of res[0].values) out[agentId] = rules;
  }
  return out;
}

function syncTasks(items) {
  if (!db || !Array.isArray(items)) return;
  try {
    const now = Date.now();
    const stmt = db.prepare('INSERT OR REPLACE INTO tasks (key, agent_id, title, body, status, time, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)');
    for (const it of items) {
      const title = String(it.title || '');
      const body = String(it.body || '');
      if (!title && !body) continue;
      const key = `${it.agentId || ''}::${(title || body).slice(0, 120)}`;
      stmt.run([key, String(it.agentId || ''), title, body, String(it.status || ''), String(it.time || ''), now]);
    }
    stmt.free();
    persist();
  } catch (err) {
    console.warn(`[relay-db] syncTasks gagal: ${err.message}`);
  }
}

function getTasks() {
  if (!db) return [];
  const res = db.exec('SELECT agent_id, title, body, status, time FROM tasks ORDER BY updated_at DESC LIMIT 200');
  if (!res.length) return [];
  return res[0].values.map((row) => ({
    agentId: row[0],
    title: row[1],
    body: row[2],
    status: row[3],
    time: row[4],
  }));
}

function saveA2aTask({ id, contextId, fromAgent, toAgent, state, inputText, resultText }) {
  if (!db) return;
  try {
    const now = Date.now();
    db.run(
      `INSERT INTO a2a_tasks (id, context_id, from_agent, to_agent, state, input_text, result_text, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET context_id = excluded.context_id,
         from_agent = excluded.from_agent, to_agent = excluded.to_agent,
         state = excluded.state, input_text = excluded.input_text,
         result_text = excluded.result_text, updated_at = excluded.updated_at`,
      [
        String(id || ''),
        String(contextId || ''),
        String(fromAgent || ''),
        String(toAgent || ''),
        String(state || ''),
        String(inputText || ''),
        String(resultText || ''),
        now,
        now,
      ]
    );
    persist();
  } catch (err) {
    console.warn(`[relay-db] saveA2aTask gagal: ${err.message}`);
  }
}

function saveA2aMessage({ id, taskId, contextId, role, agentId, text, time }) {
  if (!db) return;
  try {
    db.run(
      'INSERT OR IGNORE INTO a2a_messages (id, task_id, context_id, role, agent_id, text, time) VALUES (?, ?, ?, ?, ?, ?, ?)',
      [
        String(id || `a2a-m-${Date.now()}`),
        String(taskId || ''),
        String(contextId || ''),
        String(role || 'user'),
        String(agentId || ''),
        String(text || ''),
        Number(time || Date.now()),
      ]
    );
    persist();
  } catch (err) {
    console.warn(`[relay-db] saveA2aMessage gagal: ${err.message}`);
  }
}

// --- Push notification config A2A (2.7.0) ---------------------------------
function savePushConfig({ id, taskId, url, authentication }) {
  if (!db) return;
  try {
    const now = Date.now();
    db.run(
      `INSERT INTO a2a_push_configs (id, task_id, url, authentication, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET task_id = excluded.task_id,
         url = excluded.url, authentication = excluded.authentication,
         updated_at = excluded.updated_at`,
      [
        String(id || ''),
        String(taskId || ''),
        String(url || ''),
        JSON.stringify(authentication === undefined ? null : authentication),
        now,
        now,
      ]
    );
    persist();
  } catch (err) {
    console.warn(`[relay-db] savePushConfig gagal: ${err.message}`);
  }
}

function getPushConfigs(taskId) {
  if (!db) return [];
  const res = db.exec('SELECT id, task_id, url, authentication FROM a2a_push_configs WHERE task_id = ? ORDER BY created_at ASC', [String(taskId || '')]);
  if (!res.length) return [];
  return res[0].values.map((row) => {
    let authentication;
    try {
      authentication = JSON.parse(row[3] || 'null');
    } catch (_e) {
      authentication = undefined;
    }
    const cfg = { id: row[0], taskId: row[1], url: row[2] };
    if (authentication !== null && authentication !== undefined) cfg.authentication = authentication;
    return cfg;
  });
}

function deletePushConfig(taskId, configId) {
  if (!db) return false;
  try {
    db.run('DELETE FROM a2a_push_configs WHERE task_id = ? AND id = ?', [String(taskId || ''), String(configId || '')]);
    const changed = typeof db.getRowsModified === 'function' ? db.getRowsModified() : 0;
    persist();
    return changed > 0;
  } catch (err) {
    console.warn(`[relay-db] deletePushConfig gagal: ${err.message}`);
    return false;
  }
}

// --- Dedupe lintas restart (2.7.0) -----------------------------------------
function getA2aTaskIdByMessageId(messageId) {
  if (!db) return null;
  const res = db.exec('SELECT task_id FROM a2a_messages WHERE id = ? LIMIT 1', [String(messageId || '')]);
  if (!res.length || !res[0].values.length) return null;
  return res[0].values[0][0] || null;
}

function getA2aTaskSummary(taskId) {
  if (!db) return null;
  const res = db.exec('SELECT id, context_id, state, result_text, updated_at FROM a2a_tasks WHERE id = ? LIMIT 1', [String(taskId || '')]);
  if (!res.length || !res[0].values.length) return null;
  const row = res[0].values[0];
  return { id: row[0], contextId: row[1], state: row[2], resultText: row[3], updatedAt: row[4] };
}

module.exports = {
  init,
  isEnabled,
  saveChat,
  getHistory,
  getPins,
  savePin,
  deletePin,
  getRules,
  syncTasks,
  getTasks,
  saveA2aTask,
  saveA2aMessage,
  savePushConfig,
  getPushConfigs,
  deletePushConfig,
  getA2aTaskIdByMessageId,
  getA2aTaskSummary,
};
