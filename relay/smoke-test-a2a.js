// Smoke test A2A (Agent2Agent v1.0.1) untuk Suki Relay.
//
// Menyalakan server.js ASLI sebagai child process (PORT 18087,
// A2A_ENABLED=true, TANPA JEROUTER_API_KEY dan TANPA MCP_TOKEN —
// panggilan otak sengaja gagal cepat, jadi SendMessage yang valid
// diharapkan menghasilkan task TASK_STATE_FAILED, BUKAN balasan otak),
// lalu memeriksa endpoint A2A + WebSocket yang tidak berubah.
// Di akhir, satu spawn lagi dengan A2A MATI membuktikan default OFF.
//
// Exit 0 hanya bila SEMUA pemeriksaan PASS, 1 bila ada yang FAIL.
// Jalankan: npm run test:a2a   (atau: node smoke-test-a2a.js)
// Butuh `ws` + `sql.js` terpasang di relay/ (npm install).
//
// CATATAN: server menulis suki.db + backups/ di folder relay saat jalan.
// File-file itu TIDAK di-commit — smoke test ini menghapusnya lagi bila
// dibuat selama pengujian (bila sudah ada sebelumnya, dibiarkan utuh).
'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');
const WebSocket = require('ws');
const { validateAgentCard } = require('./a2a');

const RELAY_DIR = __dirname;
const PORT = 18087;
const BASE = `http://127.0.0.1:${PORT}`;
const PORT_OFF = 18088;
const BASE_OFF = `http://127.0.0.1:${PORT_OFF}`;
const REQUEST_TIMEOUT_MS = 30000;

const started = Date.now();
const elapsed = () => ((Date.now() - started) / 1000).toFixed(1);

let failures = 0;
let checks = 0;
function check(name, ok, detail) {
  checks += 1;
  if (ok) {
    console.log(`[a2a-smoke] PASS ${elapsed()} dtk — ${name}`);
  } else {
    failures += 1;
    console.error(`[a2a-smoke] FAIL ${elapsed()} dtk — ${name}${detail ? ` — ${detail}` : ''}`);
  }
}

function httpJson(method, url, body, extraHeaders) {
  return new Promise((resolve, reject) => {
    const u = new URL(url);
    const payload = body === undefined ? null : (typeof body === 'string' ? body : JSON.stringify(body));
    const req = http.request(
      {
        hostname: u.hostname,
        port: u.port,
        path: u.pathname + u.search,
        method,
        headers: {
          ...(payload !== null ? { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(payload) } : {}),
          ...(extraHeaders || {}),
        },
      },
      (res) => {
        let raw = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => { raw += chunk; });
        res.on('end', () => {
          let parsed = null;
          try { parsed = JSON.parse(raw); } catch (_e) { /* bukan JSON */ }
          resolve({ status: res.statusCode, headers: res.headers, raw, json: parsed });
        });
      }
    );
    req.setTimeout(REQUEST_TIMEOUT_MS, () => req.destroy(new Error(`timeout ${REQUEST_TIMEOUT_MS} ms`)));
    req.on('error', reject);
    if (payload !== null) req.write(payload);
    req.end();
  });
}

// POST JSON-RPC A2A (header A2A-Version: 1.0 kecuali bila diminta lain).
function rpc(slug, body, versionHeader) {
  const headers = {};
  if (versionHeader !== null) headers['A2A-Version'] = versionHeader === undefined ? '1.0' : versionHeader;
  return httpJson('POST', `${BASE}/a2a/${slug}`, body, headers);
}

function startRelay(port, a2aEnabled) {
  const env = {
    ...process.env,
    PORT: String(port),
    A2A_ENABLED: a2aEnabled ? 'true' : 'false',
    JEROUTER_API_KEY: '',
    MCP_TOKEN: '',
    BRAIN_MODE: 'direct',
  };
  delete env.JEROUTER_API_KEY;
  delete env.MCP_TOKEN;
  const child = spawn('node', ['server.js'], { cwd: RELAY_DIR, env, stdio: ['ignore', 'pipe', 'pipe'] });
  child.stdout.on('data', (d) => process.stdout.write(`[relay:${port}] ${d}`));
  child.stderr.on('data', (d) => process.stdout.write(`[relay:${port}:err] ${d}`));
  return child;
}

async function waitReady(base, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const r = await httpJson('GET', `${base}/health`);
      if (r.status === 200) return true;
    } catch (_e) { /* belum jalan */ }
    await new Promise((r) => setTimeout(r, 300));
  }
  return false;
}

function kill(child) {
  return new Promise((resolve) => {
    if (!child || child.exitCode !== null) return resolve();
    child.once('exit', resolve);
    child.kill('SIGTERM');
    setTimeout(() => { try { child.kill('SIGKILL'); } catch (_e) { /* sudah mati */ } }, 5000);
  });
}

async function main() {
  const dbExisted = fs.existsSync(path.join(RELAY_DIR, 'suki.db'));
  const backupsExisted = fs.existsSync(path.join(RELAY_DIR, 'backups'));

  // ---- Spawn 1: A2A AKTIF -------------------------------------------------
  const child = startRelay(PORT, true);
  const ready = await waitReady(BASE, 20000);
  check('relay A2A aktif jalan (GET /health 200)', ready);
  if (!ready) {
    await kill(child);
    finish(1);
    return;
  }

  // (1) /health: versi 1.2.0, a2aEnabled true.
  const health = await httpJson('GET', `${BASE}/health`);
  check(
    'GET /health: version 1.2.0, a2aEnabled true',
    health.status === 200 && health.json && health.json.version === '1.2.0' && health.json.a2aEnabled === true,
    `status=${health.status} body=${health.raw.slice(0, 200)}`
  );

  // (2) Kartu hub + ETag + 304.
  const hub = await httpJson('GET', `${BASE}/.well-known/agent-card.json`);
  const hubOk = hub.status === 200 && hub.json && hub.json.name === 'Suki Relay'
    && hub.json.supportedInterfaces && hub.json.supportedInterfaces[0]
    && hub.json.supportedInterfaces[0].protocolBinding === 'JSONRPC'
    && hub.json.supportedInterfaces[0].url === `${BASE}/a2a`
    && Array.isArray(hub.json.skills) && hub.json.skills.length >= 3
    && validateAgentCard(hub.json).length === 0;
  check('GET /.well-known/agent-card.json: Suki Relay, JSONRPC, url {base}/a2a, card valid', hubOk,
    `status=${hub.status} errors=${hub.json ? validateAgentCard(hub.json).join('; ') : 'bukan JSON'}`);
  const etag = hub.headers.etag;
  check('kartu hub membawa header ETag', typeof etag === 'string' && etag.length > 2, `etag=${etag}`);
  if (etag) {
    const notModified = await httpJson('GET', `${BASE}/.well-known/agent-card.json`, undefined, { 'If-None-Match': etag });
    check('GET kartu hub dengan If-None-Match → 304', notModified.status === 304, `status=${notModified.status}`);
  } else {
    check('GET kartu hub dengan If-None-Match → 304', false, 'tidak ada ETag untuk diuji');
  }

  // (3) Daftar agen.
  const agentsRes = await httpJson('GET', `${BASE}/a2a/agents`);
  const agentIds = Array.isArray(agentsRes.json && agentsRes.json.agents)
    ? agentsRes.json.agents.map((a) => a.id)
    : [];
  check('GET /a2a/agents: 20 agen', agentsRes.status === 200 && agentIds.length === 20,
    `status=${agentsRes.status} jumlah=${agentIds.length}`);

  // (4) Kartu tiap agen valid v1.0.1.
  let cardsOk = 0;
  let cardErrors = [];
  for (const id of agentIds) {
    const r = await httpJson('GET', `${BASE}/a2a/${id}/agent-card.json`);
    if (r.status === 200 && r.json) {
      const errs = validateAgentCard(r.json);
      if (errs.length === 0 && r.json.supportedInterfaces[0].url === `${BASE}/a2a/${id}`) cardsOk += 1;
      else cardErrors.push(`${id}: ${errs.join('; ') || 'url salah'}`);
    } else {
      cardErrors.push(`${id}: status ${r.status}`);
    }
  }
  check(`GET /a2a/<slug>/agent-card.json: ${cardsOk}/20 kartu valid`, cardsOk === 20, cardErrors.slice(0, 3).join(' | '));

  // (5) Slug tidak dikenal → 404.
  const unknown = await httpJson('GET', `${BASE}/a2a/tidak-ada-agen/agent-card.json`);
  check('GET kartu slug tidak dikenal → 404', unknown.status === 404, `status=${unknown.status}`);

  // (6) SendMessage tanpa header A2A-Version → -32009.
  const noVersion = await rpc('oyen', {
    jsonrpc: '2.0', id: 'smoke-1', method: 'SendMessage',
    params: { message: { messageId: 'smoke-m1', role: 'ROLE_USER', parts: [{ text: 'Halo' }] } },
  }, null);
  check('SendMessage tanpa A2A-Version → -32009', noVersion.json && noVersion.json.error && noVersion.json.error.code === -32009,
    `body=${noVersion.raw.slice(0, 200)}`);

  // (7) Method v0.3 message/send → -32601.
  const oldMethod = await rpc('oyen', {
    jsonrpc: '2.0', id: 'smoke-2', method: 'message/send',
    params: { message: { messageId: 'smoke-m2', role: 'ROLE_USER', parts: [{ text: 'Halo' }] } },
  });
  check('method v0.3 message/send → -32601', oldMethod.json && oldMethod.json.error && oldMethod.json.error.code === -32601,
    `body=${oldMethod.raw.slice(0, 200)}`);

  // (8) GetTask id tidak dikenal → -32001.
  const unknownTask = await rpc('oyen', { jsonrpc: '2.0', id: 'smoke-3', method: 'GetTask', params: { id: 'task-tidak-ada' } });
  check('GetTask id tidak dikenal → -32001', unknownTask.json && unknownTask.json.error && unknownTask.json.error.code === -32001,
    `body=${unknownTask.raw.slice(0, 200)}`);

  // (9) Body bukan JSON → -32700.
  const badJson = await httpJson('POST', `${BASE}/a2a/oyen`, '{bukan json', { 'A2A-Version': '1.0' });
  check('body bukan JSON → -32700', badJson.json && badJson.json.error && badJson.json.error.code === -32700,
    `status=${badJson.status} body=${badJson.raw.slice(0, 200)}`);

  // (10) SendMessage valid → task FAILED (tanpa JEROUTER_API_KEY — jujur,
  // bukan balasan otak), lalu CancelTask atasnya → -32002 (sudah terminal).
  const send = await rpc('oyen', {
    jsonrpc: '2.0', id: 'smoke-4', method: 'SendMessage',
    params: { message: { messageId: 'smoke-m4', role: 'ROLE_USER', parts: [{ text: 'Halo Oyen, sebutkan jobdeskmu singkat.' }] } },
  });
  const task = send.json && (send.json.result && (send.json.result.task || send.json.result));
  const failedOk = send.json && task && task.status && task.status.state === 'TASK_STATE_FAILED';
  check('SendMessage valid tanpa otak → TASK_STATE_FAILED', failedOk, `body=${send.raw.slice(0, 300)}`);
  if (task && task.id) {
    const cancel = await rpc('oyen', { jsonrpc: '2.0', id: 'smoke-5', method: 'CancelTask', params: { id: task.id } });
    check('CancelTask atas task terminal → -32002', cancel.json && cancel.json.error && cancel.json.error.code === -32002,
      `body=${cancel.raw.slice(0, 200)}`);
    const got = await rpc('oyen', { jsonrpc: '2.0', id: 'smoke-6', method: 'GetTask', params: { id: task.id } });
    check('GetTask task FAILED tadi → TASK_STATE_FAILED', got.json && got.json.result && got.json.result.status && got.json.result.status.state === 'TASK_STATE_FAILED',
      `body=${got.raw.slice(0, 200)}`);
  } else {
    check('CancelTask atas task terminal → -32002', false, 'tidak ada task.id dari SendMessage');
    check('GetTask task FAILED tadi → TASK_STATE_FAILED', false, 'tidak ada task.id dari SendMessage');
  }

  // (11) SendStreamingMessage valid → SSE: event pertama snapshot task,
  // lalu event terminal, stream menutup.
  const streamResult = await new Promise((resolve) => {
    const u = new URL(`${BASE}/a2a/oyen`);
    const payload = JSON.stringify({
      jsonrpc: '2.0', id: 'smoke-7', method: 'SendStreamingMessage',
      params: { message: { messageId: 'smoke-m7', role: 'ROLE_USER', parts: [{ text: 'Halo streaming.' }] } },
    });
    const req = http.request(
      {
        hostname: u.hostname, port: u.port, path: u.pathname, method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(payload), 'A2A-Version': '1.0', Accept: 'text/event-stream' },
      },
      (res) => {
        let raw = '';
        res.setEncoding('utf8');
        res.on('data', (c) => { raw += c; });
        res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, raw }));
      }
    );
    req.setTimeout(REQUEST_TIMEOUT_MS, () => req.destroy(new Error('timeout SSE')));
    req.on('error', (e) => resolve({ status: 0, headers: {}, raw: '', error: e.message }));
    req.write(payload);
    req.end();
  });
  const sseEvents = (streamResult.raw.match(/^data: /gm) || []).length;
  const sseJsons = streamResult.raw.split('\n').filter((l) => l.startsWith('data: ')).map((l) => {
    try { return JSON.parse(l.slice(6)); } catch (_e) { return null; }
  }).filter(Boolean);
  const firstIsTask = !!(sseJsons.length > 0 && sseJsons[0].result && sseJsons[0].result.task);
  // Event terminal bisa dua bentuk: snapshot task {task:{status}} (atau
  // task langsung), atau statusUpdate {statusUpdate:{status:{state}}}.
  const TERMINAL = ['TASK_STATE_FAILED', 'TASK_STATE_COMPLETED', 'TASK_STATE_CANCELED'];
  const hasTerminal = sseJsons.some((j) => {
    const r = j.result;
    if (!r) return false;
    const t = r.task || r;
    if (t && t.status && TERMINAL.includes(t.status.state)) return true;
    const st = r.statusUpdate && r.statusUpdate.status && r.statusUpdate.status.state;
    return TERMINAL.includes(st);
  });
  check('SendStreamingMessage → SSE (event task + event terminal, stream menutup)',
    streamResult.status === 200 && String(streamResult.headers['content-type'] || '').includes('text/event-stream')
      && sseEvents >= 2 && firstIsTask && hasTerminal,
    `status=${streamResult.status} events=${sseEvents} firstIsTask=${firstIsTask} hasTerminal=${hasTerminal} raw=${streamResult.raw.slice(0, 300)}`);

  // (12) WebSocket tidak berubah: hello → welcome + agents_status.
  const wsOk = await new Promise((resolve) => {
    const ws = new WebSocket(`ws://127.0.0.1:${PORT}`);
    let sawWelcome = false;
    let sawAgents = false;
    const timer = setTimeout(() => { try { ws.close(); } catch (_e) { /* abaikan */ } resolve(false); }, 10000);
    ws.on('open', () => ws.send(JSON.stringify({ type: 'hello', role: 'app' })));
    ws.on('message', (raw) => {
      let msg;
      try { msg = JSON.parse(String(raw)); } catch (_e) { return; }
      if (msg.type === 'welcome') sawWelcome = true;
      if (msg.type === 'agents_status' && Array.isArray(msg.agents) && msg.agents.length === 20) sawAgents = true;
      if (sawWelcome && sawAgents) {
        clearTimeout(timer);
        ws.close();
        resolve(true);
      }
    });
    ws.on('error', () => { clearTimeout(timer); resolve(false); });
  });
  check('WebSocket hello → welcome + agents_status (20 agen)', wsOk);

  await kill(child);

  // ---- Spawn 2: A2A MATI (default OFF) -----------------------------------
  const childOff = startRelay(PORT_OFF, false);
  const readyOff = await waitReady(BASE_OFF, 20000);
  check('relay A2A mati jalan (GET /health 200)', readyOff);
  if (readyOff) {
    const healthOff = await httpJson('GET', `${BASE_OFF}/health`);
    check('GET /health (A2A mati): a2aEnabled false',
      healthOff.status === 200 && healthOff.json && healthOff.json.a2aEnabled === false,
      `body=${healthOff.raw.slice(0, 200)}`);
    const cardOff = await httpJson('GET', `${BASE_OFF}/.well-known/agent-card.json`);
    check('kartu hub dengan A2A mati → 404', cardOff.status === 404, `status=${cardOff.status}`);
    const agentsOff = await httpJson('GET', `${BASE_OFF}/a2a/agents`);
    check('GET /a2a/agents dengan A2A mati → 404', agentsOff.status === 404, `status=${agentsOff.status}`);
  } else {
    check('GET /health (A2A mati): a2aEnabled false', false, 'relay kedua tidak jalan');
    check('kartu hub dengan A2A mati → 404', false, 'relay kedua tidak jalan');
    check('GET /a2a/agents dengan A2A mati → 404', false, 'relay kedua tidak jalan');
  }
  await kill(childOff);

  // ---- Bersihkan artefak pengujian (bila baru dibuat) ----------------------
  if (!dbExisted) {
    try { fs.unlinkSync(path.join(RELAY_DIR, 'suki.db')); console.log('[a2a-smoke] suki.db pengujian dihapus.'); } catch (_e) { /* tidak ada */ }
  }
  if (!backupsExisted) {
    try { fs.rmSync(path.join(RELAY_DIR, 'backups'), { recursive: true, force: true }); console.log('[a2a-smoke] backups/ pengujian dihapus.'); } catch (_e) { /* tidak ada */ }
  }

  finish(failures === 0 ? 0 : 1);
}

function finish(code) {
  console.log(`[a2a-smoke] SELESAI ${elapsed()} dtk — ${checks} pemeriksaan, ${failures} gagal.`);
  process.exit(code);
}

main().catch((err) => {
  console.error(`[a2a-smoke] ERROR tak terduga: ${err && err.stack ? err.stack : err}`);
  process.exit(1);
});
