// Tes E2E final A2A 2.7.0 untuk Suki Relay.
//
// Menguji rilis final (auth, dedupe, cancel, SSE resume, timeout, push,
// extended card, rate limit, content-type) lewat createSukiA2aHandler
// ASLI dengan mock askBrain + database SQLite asli (suki.db).
// Exit 0 hanya bila SEMUA pemeriksaan PASS, 1 bila ada yang FAIL.
// Jalankan: node test-a2a-final.js   (atau: npm run test:a2a-final)
// Butuh `sql.js` terpasang di relay/ (npm install).
//
// CATATAN: server menulis suki.db di folder relay saat jalan. File itu
// TIDAK di-commit — tes ini menghapusnya lagi bila dibuat selama pengujian
// (bila sudah ada sebelumnya, dibiarkan utuh).
'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const { createSukiA2aHandler, assertPublicWebhookUrl } = require('./a2a');
const relayDb = require('./db');

const RELAY_DIR = __dirname;
const PORT_A = 18090;
const PORT_B = 18091;
const PORT_C = 18093;
const PORT_HOOK = 18092;
const BASE_A = `http://127.0.0.1:${PORT_A}`;
const BASE_B = `http://127.0.0.1:${PORT_B}`;
const BASE_C = `http://127.0.0.1:${PORT_C}`;
const API_KEY = 'test-key-123';
const REQUEST_TIMEOUT_MS = 30000;

const started = Date.now();
const elapsed = () => ((Date.now() - started) / 1000).toFixed(1);

let failures = 0;
let checks = 0;
function check(name, ok, detail) {
  checks += 1;
  if (ok) {
    console.log(`[a2a-final] PASS ${elapsed()} dtk — ${name}`);
  } else {
    failures += 1;
    console.error(`[a2a-final] FAIL ${elapsed()} dtk — ${name}${detail ? ` — ${detail}` : ''}`);
  }
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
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
        res.on('data', (c) => { raw += c; });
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

// POST JSON-RPC ke server A (auth X-A2A-Key bila key !== false).
function rpcA(slug, body, opts) {
  const o = opts || {};
  const headers = { 'A2A-Version': '1.0' };
  if (o.key !== false) headers['X-A2A-Key'] = o.key || API_KEY;
  return httpJson('POST', `${BASE_A}/a2a/${slug}`, body, headers);
}

function rpcB(slug, body) {
  return httpJson('POST', `${BASE_B}/a2a/${slug}`, body, { 'A2A-Version': '1.0' });
}

function rpcC(slug, body) {
  return httpJson('POST', `${BASE_C}/a2a/${slug}`, body, { 'A2A-Version': '1.0' });
}

function sendMessageBody(messageId, text, extra) {
  const message = {
    messageId,
    role: 'ROLE_USER',
    parts: [{ text }],
  };
  if (extra && extra.contextId) message.contextId = extra.contextId;
  if (extra && extra.taskId) message.taskId = extra.taskId;
  const params = { message };
  if (extra && extra.configuration) params.configuration = extra.configuration;
  return { jsonrpc: '2.0', id: `e2e-${messageId}`, method: 'SendMessage', params };
}

// Membuka SSE SendStreamingMessage; kembalikan { frames, done, destroy }.
// frames: [{ id, data, json }] — hanya frame `data:` yang dihitung.
function openSse(base, slug, body, extraHeaders) {
  const u = new URL(`${base}/a2a/${slug}`);
  const payload = JSON.stringify(body);
  const frames = [];
  let doneResolve;
  const done = new Promise((r) => { doneResolve = r; });
  let buffer = '';
  const req = http.request(
    {
      hostname: u.hostname,
      port: u.port,
      path: u.pathname,
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': Buffer.byteLength(payload),
        'A2A-Version': '1.0',
        Accept: 'text/event-stream',
        'X-A2A-Key': API_KEY,
        ...(extraHeaders || {}),
      },
    },
    (res) => {
      let current = { id: null, data: '' };
      res.setEncoding('utf8');
      res.on('data', (chunk) => {
        buffer += chunk;
        let idx;
        while ((idx = buffer.indexOf('\n')) !== -1) {
          const line = buffer.slice(0, idx).replace(/\r$/, '');
          buffer = buffer.slice(idx + 1);
          if (line === '') {
            if (current.data) {
              let parsed = null;
              try { parsed = JSON.parse(current.data); } catch (_e) { /* mentah */ }
              frames.push({ id: current.id, data: current.data, json: parsed });
            }
            current = { id: null, data: '' };
          } else if (line.startsWith('id:')) {
            current.id = line.slice(3).trim();
          } else if (line.startsWith('data:')) {
            current.data += (current.data ? '\n' : '') + line.slice(5).replace(/^ /, '');
          }
          // Baris ': ...' (ping) dan 'retry:' bukan frame data.
        }
      });
      res.on('end', () => doneResolve({ status: res.statusCode, closed: true }));
    }
  );
  req.on('error', (e) => doneResolve({ status: 0, closed: false, error: e.message }));
  req.write(payload);
  req.end();
  return {
    frames,
    done,
    destroy() { try { req.destroy(); } catch (_e) { /* abaikan */ } },
  };
}

async function waitForFrames(sse, count, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (sse.frames.length >= count) return true;
    await sleep(50);
  }
  return false;
}

async function waitFor(predicate, timeoutMs, intervalMs) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return true;
    await sleep(intervalMs || 100);
  }
  return false;
}

// --- Mock otak -------------------------------------------------------------
// Dikendalikan lewat teks: LAMBAT (3 chunk lambat), REPLAY (chunk yang
// ditahan lewat replayControl.step), JANGAN JAWAB (menggantung),
// BUTUH INFO (balasan mentok → INPUT_REQUIRED).
const replayControl = { step: 0 };
function waitForStep(n, timeoutMs) {
  const deadline = Date.now() + (timeoutMs || 10000);
  return new Promise((resolve) => {
    const t = setInterval(() => {
      if (replayControl.step >= n) {
        clearInterval(t);
        resolve(true);
      } else if (Date.now() > deadline) {
        clearInterval(t);
        resolve(false);
      }
    }, 25);
  });
}

async function mockAskBrain(agent, userText, onChunk) {
  const text = String(userText || '');
  if (text.includes('JANGAN JAWAB')) {
    return new Promise(() => {}); // menggantung selamanya
  }
  if (text.includes('REPLAY')) {
    if (typeof onChunk === 'function') onChunk('replay-chunk-1');
    await sleep(100);
    if (typeof onChunk === 'function') onChunk('replay-chunk-2');
    await waitForStep(1);
    if (typeof onChunk === 'function') onChunk('replay-chunk-3');
    await waitForStep(2);
    return 'replay selesai.';
  }
  if (text.includes('LAMBAT')) {
    for (let i = 1; i <= 3; i += 1) {
      await sleep(250);
      if (typeof onChunk === 'function') onChunk(`lambat-chunk-${i}`);
    }
    return 'lambat selesai.';
  }
  const reply = text.includes('BUTUH INFO')
    ? 'BUTUH INFO: tolong sebutkan nomor adegan yang dimaksud.'
    : `Baik — ${agent.name} sudah terima: ${text}`;
  if (typeof onChunk === 'function') onChunk(reply);
  return reply;
}

const agents = [
  { id: 'oyen', name: 'Oyen', role: 'Spesialis Video, Desain & Editing', persona: 'Spesialis video dan editing.', group: 'Konten' },
  { id: 'yoga', name: 'Yoga', role: 'Editor Video', persona: 'Editor video yang peka ritme.', group: 'Konten' },
];
const rulesById = {
  oyen: 'JOBDESK: Membuat dan mengedit video untuk Suki Office.',
  yoga: 'JOBDESK: Mengedit video dan memeriksa klip adegan.',
};
const isStuck = (text) => String(text || '').includes('BUTUH INFO');

function makeHandler(config) {
  return createSukiA2aHandler({
    agents,
    rulesById,
    version: '1.3.0',
    askBrain: mockAskBrain,
    isStuck,
    storeChat: () => {},
    reportActivity: () => Promise.resolve(),
    db: relayDb,
    config,
  });
}

function serve(handler, port) {
  const server = http.createServer((req, res) => {
    handler(req, res).catch(() => {
      if (!res.headersSent) {
        res.writeHead(500, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: 'handler error' }));
      }
    });
  });
  return new Promise((resolve) => server.listen(port, () => resolve(server)));
}

function closeServer(server) {
  return new Promise((resolve) => {
    try {
      server.close(() => resolve());
    } catch (_e) {
      resolve();
    }
  });
}

// Penerima webhook push (server A, allowPrivateWebhooks=true).
const hookPosts = [];
const hookServer = http.createServer((req, res) => {
  let raw = '';
  req.on('data', (c) => { raw += c; });
  req.on('end', () => {
    hookPosts.push({ headers: req.headers, body: raw });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true }));
  });
});

function taskFromRpc(res) {
  return res.json && res.json.result && (res.json.result.task || res.json.result);
}

function taskStateOf(frameJson) {
  if (!frameJson || !frameJson.result) return null;
  if (frameJson.result.task && frameJson.result.task.status) return frameJson.result.task.status.state;
  if (frameJson.result.statusUpdate && frameJson.result.statusUpdate.status) {
    return frameJson.result.statusUpdate.status.state;
  }
  return null;
}

async function main() {
  const dbExisted = fs.existsSync(path.join(RELAY_DIR, 'suki.db'));
  const backupsExisted = fs.existsSync(path.join(RELAY_DIR, 'backups'));
  await relayDb.init({});

  const hookReady = new Promise((resolve) => hookServer.listen(PORT_HOOK, () => resolve()));
  await hookReady;

  // Server A: semua fitur 2.7.0 AKTIF (auth, push, extended card).
  const handlerA = makeHandler({
    apiKey: API_KEY,
    pushEnabled: true,
    extendedCardEnabled: true,
    sendTimeoutMs: 2000,
    executorTimeoutMs: 5000,
    rateLimitPerMinute: 1000,
    allowPrivateWebhooks: true,
  });
  const serverA = await serve(handlerA, PORT_A);

  // Server B: push + extended card MATI (untuk -32003 / -32007).
  const handlerB = makeHandler({
    pushEnabled: false,
    extendedCardEnabled: false,
    rateLimitPerMinute: 1000,
    allowPrivateWebhooks: false,
  });
  const serverB = await serve(handlerB, PORT_B);

  // Server C: rate limit rendah khusus uji 429.
  const handlerC = makeHandler({
    pushEnabled: false,
    extendedCardEnabled: false,
    rateLimitPerMinute: 5,
    allowPrivateWebhooks: false,
  });
  const serverC = await serve(handlerC, PORT_C);

  try {
    // (1) Card mendeklarasikan securitySchemes saat auth aktif.
    const cardYoga = await httpJson('GET', `${BASE_A}/a2a/yoga/agent-card.json`);
    const scheme = cardYoga.json
      && cardYoga.json.securitySchemes
      && cardYoga.json.securitySchemes['X-A2A-Key']
      && cardYoga.json.securitySchemes['X-A2A-Key'].apiKeySecurityScheme;
    check('card agen mendeklarasikan X-A2A-Key (apiKeySecurityScheme header)',
      cardYoga.status === 200 && scheme && scheme.location === 'header' && scheme.name === 'X-A2A-Key',
      `status=${cardYoga.status} body=${cardYoga.raw.slice(0, 200)}`);
    check('card agen: capabilities pushNotifications + extendedAgentCard true',
      cardYoga.json && cardYoga.json.capabilities
        && cardYoga.json.capabilities.pushNotifications === true
        && cardYoga.json.capabilities.extendedAgentCard === true,
      `caps=${JSON.stringify(cardYoga.json && cardYoga.json.capabilities)}`);
    const hubCard = await httpJson('GET', `${BASE_A}/.well-known/agent-card.json`);
    check('card hub mendeklarasikan securitySchemes saat auth aktif',
      hubCard.status === 200 && hubCard.json && hubCard.json.securitySchemes
        && hubCard.json.securitySchemes['X-A2A-Key'],
      `status=${hubCard.status}`);

    // (2) Auth: tanpa key → 401, key salah → 401, key benar → lolos (-32001).
    const noKey = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-auth-1', method: 'GetTask', params: { id: 'tidak-ada' } }, { key: false });
    check('tanpa X-A2A-Key → HTTP 401', noKey.status === 401, `status=${noKey.status} body=${noKey.raw.slice(0, 150)}`);
    const wrongKey = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-auth-2', method: 'GetTask', params: { id: 'tidak-ada' } }, { key: 'salah' });
    check('X-A2A-Key salah → HTTP 401', wrongKey.status === 401, `status=${wrongKey.status}`);
    const rightKey = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-auth-3', method: 'GetTask', params: { id: 'tidak-ada' } });
    check('X-A2A-Key benar → lolos auth (GetTask -32001)',
      rightKey.status === 200 && rightKey.json && rightKey.json.error && rightKey.json.error.code === -32001,
      `status=${rightKey.status} body=${rightKey.raw.slice(0, 150)}`);

    // (3) Handover oyen → Yoga: SendMessage → COMPLETED berartifact.
    const handover = await rpcA('yoga', sendMessageBody('e2e-handover-1', 'Yoga, tolong cek klip adegan 5 dan laporkan.', { contextId: 'e2e-ctx-handover' }));
    const handoverTask = taskFromRpc(handover);
    const handoverArtifactText = handoverTask && handoverTask.artifacts
      && handoverTask.artifacts[0] && handoverTask.artifacts[0].parts
      && handoverTask.artifacts[0].parts.map((p) => p.text || '').join(' ');
    check('handover oyen → Yoga: SendMessage → COMPLETED berartifact',
      handoverTask && handoverTask.status && handoverTask.status.state === 'TASK_STATE_COMPLETED'
        && typeof handoverArtifactText === 'string' && handoverArtifactText.includes('Yoga sudah terima'),
      `body=${handover.raw.slice(0, 300)}`);
    check('handover: metadata.toAgent = yoga',
      handoverTask && handoverTask.metadata && handoverTask.metadata.toAgent === 'yoga',
      `metadata=${JSON.stringify(handoverTask && handoverTask.metadata)}`);

    // (4) Multi-turn INPUT_REQUIRED: agen mentok → jawab dengan taskId sama → COMPLETED.
    const stuck = await rpcA('yoga', sendMessageBody('e2e-stuck-1', 'BUTUH INFO: status klip adegan 5?', { contextId: 'e2e-ctx-stuck' }));
    const stuckTask = taskFromRpc(stuck);
    check('agen mentok → TASK_STATE_INPUT_REQUIRED + status.message berisi pertanyaan',
      stuckTask && stuckTask.status && stuckTask.status.state === 'TASK_STATE_INPUT_REQUIRED'
        && stuckTask.status.message && stuckTask.status.message.parts
        && JSON.stringify(stuckTask.status.message.parts).includes('BUTUH INFO'),
      `body=${stuck.raw.slice(0, 300)}`);
    let followUpOk = false;
    if (stuckTask && stuckTask.id) {
      const followUp = await rpcA('yoga', sendMessageBody('e2e-stuck-2', 'Adegan 5', { taskId: stuckTask.id }));
      const followUpTask = taskFromRpc(followUp);
      followUpOk = followUpTask && followUpTask.id === stuckTask.id
        && followUpTask.status && followUpTask.status.state === 'TASK_STATE_COMPLETED'
        && Array.isArray(followUpTask.history) && followUpTask.history.length === 2;
      check('lanjutkan task INPUT_REQUIRED dengan taskId sama → COMPLETED (history 2 pesan)',
        followUpOk, `body=${followUp.raw.slice(0, 300)}`);
    } else {
      check('lanjutkan task INPUT_REQUIRED dengan taskId sama → COMPLETED (history 2 pesan)', false, 'tidak ada task.id dari langkah mentok');
    }

    // (5) Dedupe: messageId sama dua kali → satu taskId.
    const dedupe1 = await rpcA('yoga', sendMessageBody('e2e-dedupe-1', 'Dedupe test', { contextId: 'e2e-ctx-dedupe' }));
    const dedupeTask1 = taskFromRpc(dedupe1);
    const dedupe2 = await rpcA('yoga', sendMessageBody('e2e-dedupe-1', 'Dedupe test', { contextId: 'e2e-ctx-dedupe' }));
    const dedupeTask2 = taskFromRpc(dedupe2);
    check('dedupe: satu messageId dua kali → satu taskId',
      dedupeTask1 && dedupeTask2 && dedupeTask1.id && dedupeTask1.id === dedupeTask2.id,
      `id1=${dedupeTask1 && dedupeTask1.id} id2=${dedupeTask2 && dedupeTask2.id}`);
    if (dedupeTask1 && dedupeTask1.id) {
      const got = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-dedupe-3', method: 'GetTask', params: { id: dedupeTask1.id } });
      const gotTask = got.json && got.json.result;
      check('dedupe: pesan hanya tersimpan sekali di history',
        gotTask && Array.isArray(gotTask.history) && gotTask.history.length === 1,
        `history=${gotTask && gotTask.history && gotTask.history.length}`);
    } else {
      check('dedupe: pesan hanya tersimpan sekali di history', false, 'tidak ada task.id dedupe');
    }

    // (6) Cancel task lambat → CANCELED + tidak ada event lanjutan.
    const cancelSse = openSse(BASE_A, 'yoga', {
      jsonrpc: '2.0', id: 'e2e-cancel-1', method: 'SendStreamingMessage',
      params: { message: { messageId: 'e2e-cancel-m1', role: 'ROLE_USER', parts: [{ text: 'JANGAN JAWAB' }] } },
    });
    const gotSnapshot = await waitForFrames(cancelSse, 1, 5000);
    const cancelTaskId = gotSnapshot && cancelSse.frames[0] && cancelSse.frames[0].json
      && cancelSse.frames[0].json.result && cancelSse.frames[0].json.result.task
      && cancelSse.frames[0].json.result.task.id;
    check('cancel: snapshot SSE task WORKING didapat', Boolean(cancelTaskId), `frames=${cancelSse.frames.length}`);
    if (cancelTaskId) {
      const cancelRes = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-cancel-2', method: 'CancelTask', params: { id: cancelTaskId } });
      const canceledTask = cancelRes.json && cancelRes.json.result;
      check('cancel: CancelTask → TASK_STATE_CANCELED',
        canceledTask && canceledTask.status && canceledTask.status.state === 'TASK_STATE_CANCELED',
        `body=${cancelRes.raw.slice(0, 200)}`);
      const closed = await Promise.race([
        cancelSse.done.then((d) => d.closed),
        sleep(5000).then(() => false),
      ]);
      const framesAfterCancel = cancelSse.frames.length;
      await sleep(1000);
      check('cancel: stream SSE menutup setelah CANCELED dan tidak ada event lanjutan',
        closed === true && cancelSse.frames.length === framesAfterCancel && framesAfterCancel === 2,
        `closed=${closed} frames=${cancelSse.frames.length}`);
      const gotCanceled = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-cancel-3', method: 'GetTask', params: { id: cancelTaskId } });
      check('cancel: GetTask → tetap CANCELED',
        gotCanceled.json && gotCanceled.json.result && gotCanceled.json.result.status
          && gotCanceled.json.result.status.state === 'TASK_STATE_CANCELED',
        `body=${gotCanceled.raw.slice(0, 200)}`);
    } else {
      check('cancel: CancelTask → TASK_STATE_CANCELED', false, 'tidak ada task.id dari snapshot SSE');
      check('cancel: stream SSE menutup setelah CANCELED dan tidak ada event lanjutan', false, 'tidak ada task.id');
      check('cancel: GetTask → tetap CANCELED', false, 'tidak ada task.id');
    }

    // (7) SSE resume: putus di tengah, sambung via SubscribeToTask + Last-Event-ID → replay.
    const replaySse = openSse(BASE_A, 'yoga', {
      jsonrpc: '2.0', id: 'e2e-replay-1', method: 'SendStreamingMessage',
      params: { message: { messageId: 'e2e-replay-m1', role: 'ROLE_USER', parts: [{ text: 'REPLAY test resume' }] } },
    });
    const gotTwoFrames = await waitForFrames(replaySse, 2, 5000);
    const replayTaskId = gotTwoFrames && replaySse.frames[0] && replaySse.frames[0].json
      && replaySse.frames[0].json.result && replaySse.frames[0].json.result.task
      && replaySse.frames[0].json.result.task.id;
    const lastSeenId = gotTwoFrames && replaySse.frames[1] ? replaySse.frames[1].id : null;
    check('resume: 2 frame awal diterima (snapshot + chunk-1, id 1)',
      gotTwoFrames && lastSeenId === '1' && Boolean(replayTaskId),
      `frames=${replaySse.frames.length} lastId=${lastSeenId}`);
    if (replayTaskId) {
      replaySse.destroy();
      replayControl.step = 1; // mock lanjut emit chunk-2 selagi client putus
      await sleep(400);
      const resumeSse = openSse(BASE_A, 'yoga', {
        jsonrpc: '2.0', id: 'e2e-replay-2', method: 'SubscribeToTask',
        params: { id: replayTaskId },
      }, { 'Last-Event-ID': '1' });
      const gotReplay = await waitForFrames(resumeSse, 2, 5000);
      const replayedIds = resumeSse.frames.map((f) => f.id);
      check('resume: reconnect me-replay event yang terlewat (id 2)',
        gotReplay && replayedIds.includes('2'),
        `frames=${JSON.stringify(resumeSse.frames.map((f) => ({ id: f.id, state: taskStateOf(f.json) })))}`);
      replayControl.step = 2; // mock selesai → COMPLETED
      const closedOk = await Promise.race([
        resumeSse.done.then((d) => d.closed),
        sleep(5000).then(() => false),
      ]);
      const lastState = resumeSse.frames.length > 0
        ? taskStateOf(resumeSse.frames[resumeSse.frames.length - 1].json)
        : null;
      check('resume: stream lanjut sampai COMPLETED lalu menutup',
        closedOk === true && lastState === 'TASK_STATE_COMPLETED',
        `closed=${closedOk} lastState=${lastState} frames=${resumeSse.frames.length}`);
    } else {
      check('resume: reconnect me-replay event yang terlewat (id 2)', false, 'tidak ada task.id replay');
      check('resume: stream lanjut sampai COMPLETED lalu menutup', false, 'tidak ada task.id replay');
    }

    // (8) Timeout: SendMessage blocking dengan executor menggantung →
    // kembali WORKING setelah ~2 detik; executor timeout 5 detik → FAILED.
    const timeoutStart = Date.now();
    const timeoutRes = await rpcA('yoga', sendMessageBody('e2e-timeout-1', 'JANGAN JAWAB timeout test'));
    const timeoutElapsed = Date.now() - timeoutStart;
    const timeoutTask = taskFromRpc(timeoutRes);
    check('timeout: SendMessage kembali WORKING setelah ~2 detik (tidak gantung)',
      timeoutTask && timeoutTask.status && timeoutTask.status.state === 'TASK_STATE_WORKING'
        && timeoutElapsed >= 1500 && timeoutElapsed < 10000,
      `elapsed=${timeoutElapsed}ms state=${timeoutTask && timeoutTask.status && timeoutTask.status.state}`);
    if (timeoutTask && timeoutTask.id) {
      const failedLater = await waitFor(async () => {
        const r = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-timeout-2', method: 'GetTask', params: { id: timeoutTask.id } });
        return r.json && r.json.result && r.json.result.status
          && r.json.result.status.state === 'TASK_STATE_FAILED';
      }, 8000, 200);
      const gotTimeout = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-timeout-3', method: 'GetTask', params: { id: timeoutTask.id } });
      const failMsg = gotTimeout.json && gotTimeout.json.result && gotTimeout.json.result.status
        && gotTimeout.json.result.status.message;
      check('timeout: executor timeout 5 detik → TASK_STATE_FAILED',
        failedLater && failMsg && JSON.stringify(failMsg).includes('Executor timeout'),
        `body=${gotTimeout.raw.slice(0, 300)}`);
    } else {
      check('timeout: executor timeout 5 detik → TASK_STATE_FAILED', false, 'tidak ada task.id timeout');
    }

    // (9) Push notification: config CRUD + webhook diterima.
    const pushSend = await rpcA('yoga', sendMessageBody('e2e-push-1', 'LAMBAT push test', {
      configuration: { returnImmediately: true },
    }));
    const pushTask = taskFromRpc(pushSend);
    check('push: task dibuat WORKING (returnImmediately)',
      pushTask && pushTask.status && pushTask.status.state === 'TASK_STATE_WORKING' && Boolean(pushTask.id),
      `body=${pushSend.raw.slice(0, 200)}`);
    if (pushTask && pushTask.id) {
      const createCfg = await rpcA('yoga', {
        jsonrpc: '2.0', id: 'e2e-push-2', method: 'CreateTaskPushNotificationConfig',
        params: {
          taskId: pushTask.id,
          config: {
            url: `http://127.0.0.1:${PORT_HOOK}/hook`,
            authentication: { schemes: [{ scheme: 'bearer', credentials: 'push-secret-1' }] },
          },
        },
      });
      const savedCfg = createCfg.json && createCfg.json.result;
      check('push: CreateTaskPushNotificationConfig → 200 + id',
        createCfg.status === 200 && savedCfg && savedCfg.id && savedCfg.url === `http://127.0.0.1:${PORT_HOOK}/hook`,
        `body=${createCfg.raw.slice(0, 200)}`);
      const delivered = await waitFor(() => hookPosts.length >= 1, 8000, 100);
      let hookOk = false;
      if (delivered) {
        try {
          const posted = JSON.parse(hookPosts[0].body);
          hookOk = posted.id === pushTask.id
            && posted.status && posted.status.state === 'TASK_STATE_COMPLETED'
            && hookPosts[0].headers.authorization === 'Bearer push-secret-1';
        } catch (_e) { /* bukan JSON */ }
      }
      check('push: webhook diterima (task COMPLETED + header Bearer)',
        delivered && hookOk,
        `posts=${hookPosts.length} body=${hookPosts[0] ? hookPosts[0].body.slice(0, 200) : '-'}`);
      const getCfg = await rpcA('yoga', {
        jsonrpc: '2.0', id: 'e2e-push-3', method: 'GetTaskPushNotificationConfig',
        params: { taskId: pushTask.id },
      });
      check('push: GetTaskPushNotificationConfig → config tersimpan',
        getCfg.json && getCfg.json.result && getCfg.json.result.id === (savedCfg && savedCfg.id),
        `body=${getCfg.raw.slice(0, 200)}`);
      const listCfg = await rpcA('yoga', {
        jsonrpc: '2.0', id: 'e2e-push-4', method: 'ListTaskPushNotificationConfigs',
        params: { taskId: pushTask.id },
      });
      check('push: ListTaskPushNotificationConfigs → 1 config',
        listCfg.json && listCfg.json.result && Array.isArray(listCfg.json.result.configs)
          && listCfg.json.result.configs.length === 1,
        `body=${listCfg.raw.slice(0, 200)}`);
      if (savedCfg && savedCfg.id) {
        const delCfg = await rpcA('yoga', {
          jsonrpc: '2.0', id: 'e2e-push-5', method: 'DeleteTaskPushNotificationConfig',
          params: { taskId: pushTask.id, id: savedCfg.id },
        });
        check('push: DeleteTaskPushNotificationConfig → deleted',
          delCfg.json && delCfg.json.result && delCfg.json.result.deleted === true,
          `body=${delCfg.raw.slice(0, 200)}`);
        const getGone = await rpcA('yoga', {
          jsonrpc: '2.0', id: 'e2e-push-6', method: 'GetTaskPushNotificationConfig',
          params: { taskId: pushTask.id },
        });
        check('push: config terhapus → -32001',
          getGone.json && getGone.json.error && getGone.json.error.code === -32001,
          `body=${getGone.raw.slice(0, 200)}`);
      } else {
        check('push: DeleteTaskPushNotificationConfig → deleted', false, 'tidak ada config id');
        check('push: config terhapus → -32001', false, 'tidak ada config id');
      }
    } else {
      check('push: CreateTaskPushNotificationConfig → 200 + id', false, 'tidak ada task.id push');
      check('push: webhook diterima (task COMPLETED + header Bearer)', false, 'tidak ada task.id push');
      check('push: GetTaskPushNotificationConfig → config tersimpan', false, 'tidak ada task.id push');
      check('push: ListTaskPushNotificationConfigs → 1 config', false, 'tidak ada task.id push');
      check('push: DeleteTaskPushNotificationConfig → deleted', false, 'tidak ada task.id push');
      check('push: config terhapus → -32001', false, 'tidak ada task.id push');
    }

    // (10) Extended card: aktif → 200 + skill rate-limits; mati → -32007.
    const extA = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-ext-1', method: 'GetExtendedAgentCard', params: {} });
    const extSkills = extA.json && extA.json.result && extA.json.result.skills;
    check('extended card aktif → 200 + skill rate-limits',
      extA.status === 200 && Array.isArray(extSkills)
        && extSkills.some((s) => s.id === 'rate-limits')
        && extA.json.result.capabilities && extA.json.result.capabilities.extendedAgentCard === true,
      `body=${extA.raw.slice(0, 300)}`);
    const extB = await rpcB('yoga', { jsonrpc: '2.0', id: 'e2e-ext-2', method: 'GetExtendedAgentCard', params: {} });
    check('extended card mati → -32007',
      extB.json && extB.json.error && extB.json.error.code === -32007,
      `body=${extB.raw.slice(0, 200)}`);

    // (11) Push mati (server B) → -32003.
    const pushOff = await rpcB('yoga', {
      jsonrpc: '2.0', id: 'e2e-push-off-1', method: 'CreateTaskPushNotificationConfig',
      params: { taskId: 'apa-saja', config: { url: 'http://127.0.0.1:9/hook' } },
    });
    check('push mati → -32003',
      pushOff.json && pushOff.json.error && pushOff.json.error.code === -32003,
      `body=${pushOff.raw.slice(0, 200)}`);

    // (12) Content-Type bukan JSON → 415 + -32005.
    const badCt = await new Promise((resolve, reject) => {
      const payload = JSON.stringify({ jsonrpc: '2.0', id: 'e2e-ct-1', method: 'GetTask', params: { id: 'x' } });
      const req = http.request({
        hostname: '127.0.0.1', port: PORT_A, path: '/a2a/yoga', method: 'POST',
        headers: {
          'Content-Type': 'text/plain', 'Content-Length': Buffer.byteLength(payload),
          'A2A-Version': '1.0', 'X-A2A-Key': API_KEY,
        },
      }, (res) => {
        let raw = '';
        res.setEncoding('utf8');
        res.on('data', (c) => { raw += c; });
        res.on('end', () => {
          let parsed = null;
          try { parsed = JSON.parse(raw); } catch (_e) { /* bukan JSON */ }
          resolve({ status: res.statusCode, raw, json: parsed });
        });
      });
      req.on('error', reject);
      req.write(payload);
      req.end();
    });
    check('Content-Type text/plain → 415 + -32005',
      badCt.status === 415 && badCt.json && badCt.json.error && badCt.json.error.code === -32005,
      `status=${badCt.status} body=${badCt.raw.slice(0, 200)}`);

    // (13) SSRF guard (unit): privat ditolak, publik lolos, DNS gagal ditolak.
    let ssrfLocalRejected = false;
    try {
      await assertPublicWebhookUrl(`http://127.0.0.1:${PORT_HOOK}/hook`, false);
    } catch (e) {
      ssrfLocalRejected = String(e.message || '').includes('SSRF guard');
    }
    check('SSRF guard: URL localhost ditolak', ssrfLocalRejected);
    let ssrfPublicOk = false;
    try {
      await assertPublicWebhookUrl('http://8.8.8.8/hook', false);
      ssrfPublicOk = true;
    } catch (_e) { /* gagal */ }
    check('SSRF guard: IP publik literal lolos', ssrfPublicOk);
    let ssrfPrivateAllowed = false;
    try {
      await assertPublicWebhookUrl(`http://127.0.0.1:${PORT_HOOK}/hook`, true);
      ssrfPrivateAllowed = true;
    } catch (_e) { /* gagal */ }
    check('SSRF guard: allowPrivate=true (uji lokal) membolehkan localhost', ssrfPrivateAllowed);
    let ssrfDnsRejected = false;
    try {
      await assertPublicWebhookUrl('http://nonexistent.invalid/hook', false);
    } catch (_e) {
      ssrfDnsRejected = true;
    }
    check('SSRF guard: hostname yang tidak bisa di-resolve ditolak', ssrfDnsRejected);

    // (14) Rate limit (server C, 5/menit): 5 pertama lolos, ke-6 → 429 + Retry-After.
    const rateStatuses = [];
    let retryAfter = null;
    for (let i = 0; i < 6; i += 1) {
      const r = await rpcC('yoga', { jsonrpc: '2.0', id: `e2e-rate-${i}`, method: 'GetTask', params: { id: 'tidak-ada' } });
      rateStatuses.push(r.status);
      if (r.status === 429) retryAfter = r.headers['retry-after'];
    }
    check('rate limit: 5 pertama bukan 429, ke-6 → 429 + Retry-After',
      rateStatuses.slice(0, 5).every((s) => s !== 429) && rateStatuses[5] === 429
        && retryAfter !== null && retryAfter !== undefined,
      `statuses=${rateStatuses.join(',')} retryAfter=${retryAfter}`);

    // (15) SubscribeToTask atas task terminal → -32004.
    if (handoverTask && handoverTask.id) {
      const subTerminal = await rpcA('yoga', { jsonrpc: '2.0', id: 'e2e-sub-1', method: 'SubscribeToTask', params: { id: handoverTask.id } });
      check('SubscribeToTask atas task terminal → -32004',
        subTerminal.json && subTerminal.json.error && subTerminal.json.error.code === -32004,
        `body=${subTerminal.raw.slice(0, 200)}`);
    } else {
      check('SubscribeToTask atas task terminal → -32004', false, 'tidak ada task.id handover');
    }
  } finally {
    await closeServer(serverA);
    await closeServer(serverB);
    await closeServer(serverC);
    await new Promise((resolve) => {
      try { hookServer.close(() => resolve()); } catch (_e) { resolve(); }
    });
  }

  // ---- Bersihkan artefak pengujian (bila baru dibuat) ----------------------
  if (!dbExisted) {
    try { fs.unlinkSync(path.join(RELAY_DIR, 'suki.db')); console.log('[a2a-final] suki.db pengujian dihapus.'); } catch (_e) { /* tidak ada */ }
  }
  if (!backupsExisted) {
    try { fs.rmSync(path.join(RELAY_DIR, 'backups'), { recursive: true, force: true }); console.log('[a2a-final] backups/ pengujian dihapus.'); } catch (_e) { /* tidak ada */ }
  }

  finish(failures === 0 ? 0 : 1);
}

function finish(code) {
  console.log(`[a2a-final] SELESAI ${elapsed()} dtk — ${checks} pemeriksaan, ${failures} gagal.`);
  process.exit(code);
}

main().catch((err) => {
  console.error(`[a2a-final] ERROR tak terduga: ${err && err.stack ? err.stack : err}`);
  process.exit(1);
});
