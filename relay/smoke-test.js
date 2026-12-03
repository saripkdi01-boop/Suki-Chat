// Smoke test Suki Relay: connect WS, kirim hello + satu chat ke Ren,
// tunggu agent_message, cetak balasan + detik yang berlalu.
// Exit 0 kalau sukses, 1 kalau timeout (120 detik) atau error.
// Jalankan relay dulu, misal: PORT=8787 BRAIN_MODE=local-client node server.js

'use strict';

const WebSocket = require('ws');

const PORT = Number(process.env.PORT || 8787);
const URL = process.env.RELAY_WS_URL || `ws://127.0.0.1:${PORT}`;
const TIMEOUT_MS = 120000;

const MESSAGE = {
  type: 'chat',
  agentId: 'ren',
  text: 'Ren, sebutkan satu tugas 3D-mu yang masih backlog, singkat.',
  messageId: 'smoke-1',
};

const started = Date.now();
const elapsed = () => ((Date.now() - started) / 1000).toFixed(1);

let done = false;
const timer = setTimeout(() => {
  if (done) return;
  done = true;
  console.error(`[smoke] TIMEOUT ${elapsed()} dtk — tidak ada agent_message untuk smoke-1`);
  process.exit(1);
}, TIMEOUT_MS);

console.log(`[smoke] connect ke ${URL} ...`);
const ws = new WebSocket(URL);

ws.on('open', () => {
  console.log(`[smoke] terhubung (${elapsed()} dtk) — kirim hello`);
  ws.send(JSON.stringify({ type: 'hello', role: 'app' }));
});

ws.on('message', (raw) => {
  let msg;
  try {
    msg = JSON.parse(String(raw));
  } catch {
    console.log(`[smoke] pesan bukan JSON: ${raw}`);
    return;
  }
  console.log(`[smoke] terima (${elapsed()} dtk): ${JSON.stringify(msg).slice(0, 300)}`);
  if (msg.type === 'welcome') {
    console.log(`[smoke] kirim chat: ${JSON.stringify(MESSAGE)}`);
    ws.send(JSON.stringify(MESSAGE));
  } else if (msg.type === 'agent_message' && msg.messageId === 'smoke-1') {
    done = true;
    clearTimeout(timer);
    console.log(`[smoke] SUKSES ${elapsed()} dtk — balasan Ren: ${msg.text}`);
    ws.close();
    process.exit(0);
  } else if (msg.type === 'error') {
    done = true;
    clearTimeout(timer);
    console.error(`[smoke] GAGAL ${elapsed()} dtk — relay error: ${msg.message}`);
    ws.close();
    process.exit(1);
  }
});

ws.on('error', (err) => {
  if (done) return;
  done = true;
  clearTimeout(timer);
  console.error(`[smoke] GAGAL ${elapsed()} dtk — WS error: ${err.message}`);
  process.exit(1);
});
