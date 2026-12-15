// Suki Relay v1.1.0 — WebSocket always-on untuk 20 agen Suki Office.
//
// Peran relay: menjadi jalur LIVE antara aplikasi Suki Chat dan otak tiap agen
// (model lewat Dahono). Papan MCP Suki Office tetap catatan resmi yang
// asinkron (tugas -> laporan); relay TIDAK menggantikannya, hanya menulis
// balik ringkasan aktivitas ke papan lewat lapor_aktivitas.
//
// Konfigurasi HANYA via environment variable (lihat .env.example).
// PENTING: JEROUTER_BASE_URL TIDAK BOLEH berakhiran /v1 — kode menambahkan
// /v1/chat/completions sendiri (12 Des 2026: base URL ber-akhiran /v1
// membuat URL dobel /v1/v1/chat/completions -> HTTP 404). Guard di bawah
// membuang akhiran /v1 bila ada, supaya kesalahan itu tidak terulang.
// Secret (JEROUTER_API_KEY, MCP_TOKEN) TIDAK PERNAH ditulis ke log.

'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const { execFile } = require('child_process');
const WebSocket = require('ws');
const relayDb = require('./db');
const backup = require('./backup');
const a2a = require('./a2a');

// ---------------------------------------------------------------- konfigurasi
const PORT = Number(process.env.PORT || 8787);
const JEROUTER_BASE_URL = (process.env.JEROUTER_BASE_URL || 'https://gateway.dahono.com').replace(/\/v1\/?$/, '').replace(/\/$/, '');
const JEROUTER_API_KEY = process.env.JEROUTER_API_KEY || '';
const JEROUTER_MODEL = process.env.JEROUTER_MODEL || 'dahono/auto';
const MCP_BASE_URL = (process.env.MCP_BASE_URL || 'https://mcp-kantor-suki.vercel.app/mcp').replace(/\/$/, '');
// Feed publik ada di root server MCP (.../feed), BUKAN di bawah .../mcp
// (sesuai McpBoardClient.kt di aplikasi). MCP_FEED_URL boleh menimpa bila perlu.
const MCP_FEED_URL = (process.env.MCP_FEED_URL || MCP_BASE_URL.replace(/\/mcp$/, '')).replace(/\/$/, '') + '/feed';
const MCP_TOKEN = process.env.MCP_TOKEN || '';
const AUTO_MODE_INTERVAL_MS = Number(process.env.AUTO_MODE_INTERVAL_MS || 1800000);
// v2.2.1: AUTO_CHAT_INTERVAL_MS TIDAK LAGI DIPAKAI — loop obrolan kini
// terus-menerus (ronde berikutnya dijadwalkan begitu ronde selesai, jeda
// AUTO_CHAT_GAP_MS). Variabel dipertahankan supaya .env lama tidak error.
const AUTO_CHAT_INTERVAL_MS = Number(process.env.AUTO_CHAT_INTERVAL_MS || 300000);
const AUTO_CHAT_GAP_MS = Number(process.env.AUTO_CHAT_GAP_MS || 5400000);
const BRAIN_MODE = (process.env.BRAIN_MODE || 'direct').toLowerCase();
const JEROUTER_CLIENT_PY = '/home/hatch/workspace/custom-connectors/custom.jerouter/bin/client.py';
// A2A (Agent2Agent v1.0.1): lapisan HTTP JSON-RPC + SSE TAMBAHAN di samping
// WebSocket, di port yang sama. Default MATI (WS tetap jalur utama);
// hidupkan dengan A2A_ENABLED=true. Auth antar agen aktif bila env
// A2A_API_KEY diatur (header X-A2A-Key); push bila A2A_PUSH_ENABLED=true.
// Rilis 2.7.0: final — lihat docs-a2a/API-A2A.md.
const A2A_ENABLED = process.env.A2A_ENABLED === 'true';

const VERSION = '1.3.0';
const STARTED_AT = Date.now();

// ---------------------------------------------------------------- data statis
function loadJson(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(path.join(__dirname, file), 'utf8'));
  } catch (err) {
    console.warn(`[relay] gagal baca ${file}: ${err.message} — pakai data kosong`);
    return fallback;
  }
}

const agentsData = loadJson('agents.json', { agents: [] });
const AGENTS = agentsData.agents || [];
const AGENT_BY_ID = new Map(AGENTS.map((a) => [a.id, a]));
const sopData = loadJson('sop.json', { chains: [] });
const SOP_CHAINS = sopData.chains || [];
// Rules jobdesk per agen (memori persisten): relay/rules.json dimuat saat
// start dan dimasukkan ke system prompt tiap agen SETIAP kali menjawab.
// Kalau pemilik mengirimkan rumusan mindset spesifik per agen, perbarui
// entri agen itu di rules.json lalu restart relay.
const rulesData = loadJson('rules.json', { rules: {} });
const RULES_BY_ID = rulesData.rules || {};

function agentsStatus() {
  return { type: 'agents_status', agents: AGENTS.map((a) => ({ id: a.id, state: 'online' })) };
}

// ---------------------------------------------------------------- feed papan
// Feed publik: GET {MCP_FEED_URL}, tanpa auth. Bentuk ASLI feed (dicek live):
// { agents: [...20 agen, currentTask...], tasks: [{id,title,agentId,status,
//   priority,updatedAt}], announcements: [{fromAgentId,text,createdAt}],
//   activity: [...] }.
// Catatan: agentId di feed memakai id server (mis. "desainer" = Salsa,
// "dirut" = Iqraa, "humas" = Gibran) — dipetakan ke id aplikasi di bawah.
// Parser tetap menerima bentuk umum lain (array, atau objek dengan kunci
// announcements/items/feed/data) supaya tahan perubahan.
const FEED_AGENT_MAP = {
  dirut: 'iqraa', komisaris: 'widia', waskita: 'waskita', direktur: 'dirga',
  penasihat: 'laras', mario: 'mario', desainer: 'salsa', ren: 'ren',
  manajer: 'bara', koordinator: 'rani', administrasi: 'tania', galih: 'galih',
  security: 'bagas', auditor: 'fajar', analyst: 'intan', editor: 'yoga',
  dimas: 'dimas', putri: 'putri', humas: 'gibran',
};
const mapFeedAgentId = (id) => FEED_AGENT_MAP[id] || id || '';

function parseFeed(raw) {
  const text = String(raw || '').trim();
  if (!text) return [];
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch (err) {
    console.warn(`[relay] feed bukan JSON: ${err.message}`);
    return [];
  }
  const pick = (obj, keys) => {
    for (const k of keys) {
      const v = obj[k];
      if (typeof v === 'string' && v.trim()) return v.trim();
    }
    return '';
  };
  const items = [];
  if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
    // Bentuk asli: tasks + announcements.
    if (Array.isArray(parsed.tasks)) {
      for (const t of parsed.tasks) {
        if (!t || typeof t !== 'object') continue;
        items.push({
          title: pick(t, ['title', 'judul', 'nama']),
          body: t.status ? `Status: ${t.status}${t.priority ? `, prioritas ${t.priority}` : ''}` : pick(t, ['body', 'isi', 'text']),
          time: pick(t, ['updatedAt', 'created_at', 'waktu', 'time', 'tanggal']),
          agentId: mapFeedAgentId(t.agentId),
          status: typeof t.status === 'string' ? t.status.toLowerCase() : '',
        });
      }
    }
    if (Array.isArray(parsed.announcements)) {
      for (const a of parsed.announcements) {
        if (!a || typeof a !== 'object') continue;
        const body = pick(a, ['text', 'isi', 'body']);
        if (!body) continue;
        items.push({
          title: body.slice(0, 80),
          body,
          time: pick(a, ['createdAt', 'created_at', 'waktu', 'time']),
          agentId: mapFeedAgentId(a.fromAgentId),
          status: '',
        });
      }
    }
    if (items.length > 0) return items.filter((it) => it.title || it.body);
  }
  // Bentuk umum lain.
  let arr = [];
  if (Array.isArray(parsed)) arr = parsed;
  else if (parsed && typeof parsed === 'object') {
    for (const key of ['announcements', 'items', 'feed', 'data']) {
      if (Array.isArray(parsed[key])) { arr = parsed[key]; break; }
    }
  }
  return arr
    .filter((it) => it && typeof it === 'object')
    .map((it) => ({
      title: pick(it, ['judul', 'title', 'nama']),
      body: pick(it, ['isi', 'body', 'text', 'deskripsi']),
      time: pick(it, ['waktu', 'created_at', 'time', 'tanggal']),
      agentId: mapFeedAgentId(it.agentId || it.agen),
      status: typeof it.status === 'string' ? it.status.toLowerCase() : '',
    }))
    .filter((it) => it.title || it.body);
}

async function fetchFeed() {
  try {
    const res = await fetch(MCP_FEED_URL, { signal: AbortSignal.timeout(15000) });
    if (!res.ok) {
      console.warn(`[relay] feed HTTP ${res.status}`);
      return relayDb.getTasks();
    }
    const items = parseFeed(await res.text());
    // Cermin tugas ke database (dibatasi 5 menit sekali) — dipakai sebagai
    // cadangan kalau feed MCP gagal diambil.
    if (Date.now() - lastTaskSync > 300000) {
      lastTaskSync = Date.now();
      relayDb.syncTasks(items);
    }
    return items;
  } catch (err) {
    console.warn(`[relay] gagal ambil feed: ${err.message}`);
    return relayDb.getTasks();
  }
}

let lastTaskSync = 0;

// Tugas agen itu yang masih backlog/proses, dari feed (maks 5 baris).
// Cocok berdasarkan agentId feed (sudah dipetakan ke id aplikasi), atau
// bila item menyebut nama agen.
function tasksForAgent(agent, feed) {
  const needle = agent.name.toLowerCase();
  return feed
    .filter((it) => {
      const isOpen = it.status === 'backlog' || it.status === 'proses' ||
        `${it.title} ${it.body}`.toLowerCase().includes('backlog');
      if (it.agentId) return it.agentId === agent.id && (isOpen || it.status === '');
      const hay = `${it.title} ${it.body}`.toLowerCase();
      return hay.includes(needle) && isOpen;
    })
    .slice(0, 5)
    .map((it) => `- ${it.title || it.body.slice(0, 80)}${it.status ? ` [${it.status}]` : ''}${it.time ? ` (${it.time})` : ''}`);
}

// ---------------------------------------------------------------- otak agen
// System prompt = persona + tugas terbuka + ATURAN JOBDESK (memori agen dari
// rules.json). Rules dimuat ke prompt SETIAP kali agen menjawab — bukan
// sekali jalan — supaya tiap agen konsisten menjawab dari sudut jobdesk-nya
// sendiri dan tidak meniru jawaban agen lain.
function systemPrompt(agent, feed) {
  const tasks = tasksForAgent(agent, feed);
  let prompt = `Kamu adalah ${agent.name}, ${agent.role} di Suki Office. ${agent.persona} Jawab singkat berbahasa Indonesia. Kalau sebuah gambar (diagram, ilustrasi, hasil kerja visual) membantu menjelaskan, sertakan SATU gambar Markdown pada baris sendiri: ![keterangan singkat](https://url-gambar) — aplikasi menampilkannya sebagai bubble gambar yang bisa diketuk untuk dilihat besar.`;
  if (tasks.length > 0) {
    prompt += `\n\nTugasmu yang masih terbuka menurut papan Suki Office:\n${tasks.join('\n')}`;
  }
  const rules = RULES_BY_ID[agent.id];
  if (typeof rules === 'string' && rules.trim()) {
    prompt += `\n\nATURAN JOBDESK — MEMORI ${agent.name.toUpperCase()} (disimpan sebagai memori agen; dipakai SETIAP kali kamu menjawab):\n${rules.trim()}`;
  }
  return prompt;
}

// Mode produksi: POST OpenAI-compatible ke Jerouter.
// Kalau onChunk diberikan, jawaban di-stream (SSE): tiap potongan teks
// diteruskan ke onChunk selagi model mengetik, supaya aplikasi tidak
// menunggu balasan penuh. Kalau streaming tidak didukung / tidak ada
// potongan yang datang, jatuh kembali ke panggilan biasa (non-stream).
async function askBrainDirect(system, userText, onChunk) {
  if (!JEROUTER_API_KEY) throw new Error('JEROUTER_API_KEY belum diatur');
  const requestPayload = {
    model: JEROUTER_MODEL,
    messages: [
      { role: 'system', content: system },
      { role: 'user', content: userText },
    ],
    max_tokens: 800,
  };
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${JEROUTER_API_KEY}`,
  };
  if (typeof onChunk === 'function') {
    try {
      const streamed = await askBrainStream(
        JSON.stringify({ ...requestPayload, stream: true }),
        headers,
        onChunk
      );
      if (streamed) return streamed;
      console.warn('[relay] streaming kosong — jatuh ke non-stream');
    } catch (err) {
      console.warn(`[relay] streaming gagal (${err.message}) — jatuh ke non-stream`);
    }
  }
  const res = await fetch(`${JEROUTER_BASE_URL}/v1/chat/completions`, {
    method: 'POST',
    headers,
    body: JSON.stringify({ ...requestPayload, stream: false }),
    signal: AbortSignal.timeout(120000),
  });
  const payload = await res.text();
  if (!res.ok) throw new Error(`Jerouter HTTP ${res.status}: ${payload.slice(0, 200)}`);
  const data = JSON.parse(payload);
  const text = data?.choices?.[0]?.message?.content;
  if (typeof text !== 'string' || !text.trim()) throw new Error('Jerouter mengembalikan balasan kosong');
  return text.trim();
}

// Baca SSE (data: {...} / data: [DONE]) dari respons streaming Jerouter.
// Mengembalikan teks penuh, atau null bila tidak ada potongan yang datang.
async function askBrainStream(body, headers, onChunk) {
  const res = await fetch(`${JEROUTER_BASE_URL}/v1/chat/completions`, {
    method: 'POST',
    headers,
    body,
    signal: AbortSignal.timeout(120000),
  });
  if (!res.ok || !res.body) {
    throw new Error(`stream HTTP ${res.status}`);
  }
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  let full = '';
  let gotChunk = false;
  let finished = false;
  while (!finished) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    let cut;
    while ((cut = buffer.indexOf('\n')) !== -1) {
      const line = buffer.slice(0, cut).trim();
      buffer = buffer.slice(cut + 1);
      if (!line.startsWith('data:')) continue;
      const data = line.slice(5).trim();
      if (data === '[DONE]') {
        finished = true;
        break;
      }
      let delta = '';
      try {
        delta = JSON.parse(data)?.choices?.[0]?.delta?.content || '';
      } catch {
        continue;
      }
      if (delta) {
        gotChunk = true;
        full += delta;
        try {
          onChunk(delta);
        } catch {
          // Abaikan — chunk berikutnya tetap dikirim.
        }
      }
    }
  }
  if (!gotChunk || !full.trim()) return null;
  return full.trim();
}

// Mode uji lokal di VM: lewat client.py konektor Jerouter. Key tetap di dalam
// surrogate exchange konektor dan TIDAK PERNAH muncul di kode/log relay.
function askBrainLocalClient(model, combinedPrompt) {
  return new Promise((resolve, reject) => {
    execFile(
      'python3',
      [JEROUTER_CLIENT_PY, 'chat', model, combinedPrompt, '800'],
      { timeout: 150000, maxBuffer: 1024 * 1024 },
      (err, stdout, stderr) => {
        if (err) {
          // Jangan bocorkan traceback Python ke client — kirim ringkasnya saja.
          const detail = String(stderr || err.message);
          const httpLine = detail.match(/HTTP Error \d+: [^\n]*/);
          return reject(new Error(`client.py gagal: ${httpLine ? httpLine[0] : err.message}`));
        }
        const out = String(stdout || '').trim();
        try {
          const parsed = JSON.parse(out);
          const text = parsed?.response?.choices?.[0]?.message?.content;
          if (typeof text === 'string' && text.trim()) return resolve(text.trim());
          return resolve(out);
        } catch {
          return resolve(out); // stdout mentah sebagai teks balasan
        }
      }
    );
  });
}

async function askBrain(agent, userText, onChunk) {
  const feed = await fetchFeed();
  const system = systemPrompt(agent, feed);
  if (BRAIN_MODE === 'local-client') {
    return askBrainLocalClient(JEROUTER_MODEL, `${system}\n\nPengguna: ${userText}`);
  }
  return askBrainDirect(system, userText, onChunk);
}

// ---------------------------------------------------------------- tulis-balik
let rpcId = 1;

async function reportActivity(agentId, activity) {
  const ringkas = String(activity || '').replace(/\s+/g, ' ').trim().slice(0, 200);
  if (!ringkas) return;
  if (!MCP_TOKEN) {
    // BUKAN error: chat tetap jalan, hanya tidak tercatat di papan.
    console.warn(`[relay] MCP_TOKEN kosong — lapor_aktivitas untuk ${agentId} dilewati: "${ringkas}"`);
    return;
  }
  try {
    const res = await fetch(MCP_BASE_URL, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${MCP_TOKEN}`,
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        id: rpcId++,
        method: 'tools/call',
        params: {
          name: 'lapor_aktivitas',
          arguments: { agen: agentId, aktivitas: ringkas },
        },
      }),
      signal: AbortSignal.timeout(15000),
    });
    if (!res.ok) console.warn(`[relay] lapor_aktivitas HTTP ${res.status} untuk ${agentId}`);
  } catch (err) {
    console.warn(`[relay] lapor_aktivitas gagal untuk ${agentId}: ${err.message}`);
  }
}

// ---------------------------------------------------------------- SOP
// Setelah balasan agen, cek pemicu SOP (case-insensitive). Kalau cocok,
// minta agen 'to' menindaklanjuti SATU langkah saja. Balasan lanjutan
// dikirim sebagai agent_message kedua; tidak ada rantai lanjutan lagi,
// supaya tidak terjadi loop agen tanpa henti.
async function maybeFollowSop(ws, fromAgent, replyText, messageId) {
  const lower = replyText.toLowerCase();
  const chain = SOP_CHAINS.find(
    (c) => c.from === fromAgent.id &&
      Array.isArray(c.trigger) &&
      c.trigger.some((t) => lower.includes(String(t).toLowerCase()))
  );
  if (!chain) return;
  const next = AGENT_BY_ID.get(chain.to);
  if (!next) {
    console.warn(`[relay] SOP menunjuk agen tak dikenal: ${chain.to}`);
    return;
  }
  console.log(`[relay] SOP: ${fromAgent.id} -> ${next.id} (pemicu cocok)`);
  try {
    const followUp = await askBrain(next, chain.task);
    send(ws, agentMessage(next.id, followUp, `${messageId}-sop`));
    storeChat({ messageId: `${messageId}-sop`, agentId: next.id, role: 'assistant', senderName: next.name, text: followUp, time: Date.now() });
    reportActivity(next.id, `Tindak lanjut SOP dari ${fromAgent.id}: ${followUp}`).catch(() => {});
  } catch (err) {
    console.warn(`[relay] SOP ${fromAgent.id} -> ${next.id} gagal: ${err.message}`);
  }
}

// ---------------------------------------------------------------- Gotong royong
// Kalau satu agen menyatakan kebuntuan, relay melibatkan agen lain yang
// relevan sesuai jobdesk, satu per satu, sampai masalah selesai — bukan
// berhenti di satu balasan. Maks 3 bantuan per masalah (anti-loop).
// Hanya jalan di chat & handoff pemilik, TIDAK di loop obrolan otomatis.
const STUCK_KEYWORDS = [
  'tidak bisa', 'tidak tahu', 'tidak mampu', 'tidak sanggup', 'tidak dapat',
  'belum bisa', 'buntu', 'mentok', 'butuh bantuan', 'mohon bantuan',
  'bukan bidang', 'bukan bagian saya', 'di luar kemampuan', 'di luar jobdesk',
  'kesulitan', 'butuh keahlian',
];
// Peta kata kunci masalah -> agen yang paling relevan (per jobdesk).
const HELPER_BY_KEYWORD = [
  { re: /desain|gambar|visual|logo|warna|layout|tata letak|antarmuka/i, agentId: 'mario' },
  { re: /3d|video|render|animasi|edit video|klip/i, agentId: 'ren' },
  { re: /server|vps|deploy|aplikasi|kode|program|bug|error|teknis|jaringan/i, agentId: 'galih' },
  { re: /data|angka|laporan|analisis|riset|statistik|papan/i, agentId: 'intan' },
  { re: /keuangan|uang|anggaran|biaya|pajak|invoice|gaji/i, agentId: 'tania' },
  { re: /pemasaran|jualan|promosi|iklan|pasar|pelanggan|penjualan/i, agentId: 'dimas' },
  { re: /konten|sosmed|instagram|facebook|posting|reels|shorts/i, agentId: 'putri' },
  { re: /keamanan|akses|login|akun|kata sandi|password/i, agentId: 'bagas' },
  { re: /audit|cek|verifikasi|aturan|kebijakan|kepatuhan/i, agentId: 'fajar' },
  { re: /strategi|rencana|target|arah|situasi/i, agentId: 'waskita' },
  { re: /koordinasi|jadwal|tugas|tim|eksekusi/i, agentId: 'bara' },
  { re: /humas|publik|pernyataan|media|komunikasi/i, agentId: 'gibran' },
  { re: /keputusan|persetujuan|arah perusahaan|mandat/i, agentId: 'iqraa' },
];

function isStuck(text) {
  const lower = String(text || '').toLowerCase();
  return STUCK_KEYWORDS.some((k) => lower.includes(k));
}

// Pilih agen pembantu: cocokkan kata kunci masalah dulu; kalau tidak ada
// yang cocok (atau sudah terlibat), ambil agen dari grup lain yang belum
// terlibat — supaya sudut pandangnya beda dari agen yang mentok.
function pickHelperAgent(problemText, involved, stuckAgent) {
  const text = String(problemText || '');
  for (const entry of HELPER_BY_KEYWORD) {
    if (!entry.re.test(text)) continue;
    const candidate = AGENT_BY_ID.get(entry.agentId);
    if (candidate && !involved.has(candidate.id)) return candidate;
  }
  const rest = AGENTS.filter((a) => !involved.has(a.id));
  if (rest.length === 0) return null;
  const otherGroup = rest.find((a) => a.group && a.group !== stuckAgent.group);
  return otherGroup || rest[0];
}

async function maybeCollaborate(ws, fromAgent, replyText, problemText, messageId, involved, depth) {
  const alreadyInvolved = involved || new Set([fromAgent.id]);
  const step = depth || 0;
  if (step >= 3) return;
  if (!isStuck(replyText)) return;
  const helper = pickHelperAgent(`${problemText} ${replyText}`, alreadyInvolved, fromAgent);
  if (!helper) return;
  alreadyInvolved.add(helper.id);
  console.log(`[relay] Gotong royong: ${fromAgent.id} mentok -> ${helper.id} (langkah ${step + 1}/3)`);
  try {
    const brief = `Gotong royong: ${fromAgent.name} mentok pada masalah ini: "${problemText}". ` +
      `Jawaban terakhir ${fromAgent.name}: "${replyText}". ` +
      `Bantu dari sudut jobdesk kamu (${helper.role}). Kalau bisa selesaikan, beri solusinya; ` +
      `kalau masih butuh keahlian lain, sebutkan dengan jelas keahlian/agen apa yang dibutuhkan.`;
    const followUp = await askBrain(helper, brief);
    send(ws, agentMessage(helper.id, followUp, `${messageId}-gotong-${step + 1}`));
    storeChat({ messageId: `${messageId}-gotong-${step + 1}`, agentId: helper.id, role: 'assistant', senderName: helper.name, text: followUp, time: Date.now() });
    reportActivity(helper.id, `Gotong royong membantu ${fromAgent.id}: ${followUp}`).catch(() => {});
    // Rangkaiannya berlanjut kalau helper pun mentok, sampai ada solusi.
    await maybeCollaborate(ws, helper, followUp, problemText, messageId, alreadyInvolved, step + 1);
  } catch (err) {
    console.warn(`[relay] gotong royong ${fromAgent.id} -> ${helper.id} gagal: ${err.message}`);
  }
}

// ---------------------------------------------------------------- Bounty make.fun
// Alur kolaborasi bounty: kalau pemilik memberi tugas bounty ke Iqraa
// (pesan mengandung "bounty" atau "make.fun"), Iqraa TIDAK kerja sendiri.
// Panel peninjau — strategi, audit, analisa, dan review kode — memberi
// saran dari sudut jobdesk masing-masing SECARA PARALEL, lalu Iqraa
// menyerap semuanya dan memfinalkan hasil terbaik sebagai rencana commit.
// Panel dipilih BERDASARKAN ROLE dari agents.json (bukan ID hardcode),
// supaya registry bisa bertambah jadi ratusan agen tanpa ubah kode.
// Hanya Suki yang mengklaim hadiah dan memegang dompet (aturan lama).
const BOUNTY_RE = /bounty|make\.fun/i;
const BOUNTY_PANEL_ROLES = [
  { re: /strategi/i, label: 'strategi' },
  { re: /audit/i, label: 'audit' },
  { re: /analis|analyst/i, label: 'analisa' },
  { re: /program/i, label: 'review kode' },
];

function pickBountyPanel() {
  const panel = [];
  for (const slot of BOUNTY_PANEL_ROLES) {
    // Bila banyak agen berbagi satu role (registry bisa jadi ratusan),
    // utamakan yang rolenya DIAWALI kata kunci itu (paling spesifik),
    // lalu yang pertama di urutan registry.
    const candidates = AGENTS.filter(
      (a) => a.id !== 'iqraa' && slot.re.test(a.role || '') &&
        !panel.some((p) => p.id === a.id)
    );
    candidates.sort((a, b) => {
      const prefixRe = new RegExp(`^(?:${slot.re.source})`, 'i');
      const aStarts = prefixRe.test(a.role || '');
      const bStarts = prefixRe.test(b.role || '');
      return (aStarts ? 0 : 1) - (bStarts ? 0 : 1);
    });
    if (candidates[0]) panel.push({ agent: candidates[0], label: slot.label });
  }
  return panel;
}

async function maybeBountyPanel(ws, agent, replyText, problemText, messageId) {
  if (agent.id !== 'iqraa') return;
  if (!BOUNTY_RE.test(problemText)) return;
  const panel = pickBountyPanel();
  if (panel.length === 0) return;
  console.log(`[relay] Bounty: panel ${panel.map((p) => p.agent.id).join(', ')} membantu Iqraa`);
  const inputs = [];
  await Promise.all(panel.map(async ({ agent: helper, label }) => {
    try {
      const brief = `Bounty make.fun — tugas: "${problemText}". ` +
        `Jawaban awal Iqraa: "${replyText}". ` +
        `Beri ${label} dari sudut jobdesk kamu (${helper.role}): saran konkret, ` +
        `risiko yang kamu lihat, dan 2-3 poin perbaikan. Singkat dan langsung ke isi.`;
      const followUp = await askBrain(helper, brief);
      inputs.push({ name: helper.name, label, text: followUp });
      send(ws, agentMessage(helper.id, followUp, `${messageId}-bounty-${helper.id}`));
      storeChat({ messageId: `${messageId}-bounty-${helper.id}`, agentId: helper.id, role: 'assistant', senderName: helper.name, text: followUp, time: Date.now() });
      reportActivity(helper.id, `Bounty: ${label} untuk Iqraa — ${followUp}`).catch(() => {});
    } catch (err) {
      console.warn(`[relay] bounty ${helper.id} gagal: ${err.message}`);
    }
  }));
  if (inputs.length === 0) return;
  try {
    const synthesis = await askBrain(
      agent,
      `Bounty make.fun — tugas: "${problemText}".\n\n` +
      `Masukan tim (saran + audit + analisa):\n${inputs.map((s) => `- ${s.name} (${s.label}): ${s.text}`).join('\n')}\n\n` +
      `Serap masukan di atas dan buat HASIL AKHIR terbaik sebagai rencana commit ke make.fun: ` +
      `apa yang diubah/dibuat, file apa saja, dan urutan langkahnya. ` +
      `Ingat: hanya Suki yang mengklaim hadiah dan memegang dompet.`
    );
    send(ws, agentMessage(agent.id, synthesis, `${messageId}-bounty-final`));
    storeChat({ messageId: `${messageId}-bounty-final`, agentId: agent.id, role: 'assistant', senderName: agent.name, text: synthesis, time: Date.now() });
    reportActivity(agent.id, `Bounty: final setelah masukan tim — ${synthesis}`).catch(() => {});
  } catch (err) {
    console.warn(`[relay] bounty final Iqraa gagal: ${err.message}`);
  }
}

// ---------------------------------------------------------------- server
const clients = new Set();

function send(ws, obj) {
  if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
}

function broadcast(obj) {
  for (const ws of clients) send(ws, obj);
}

// Lampiran gambar agen: balasan boleh memuat gambar Markdown ![ket](url).
// Relay mengekstrak URL gambar pertama dan meneruskannya sebagai field
// `imageUrl` di agent_message, supaya aplikasi merendernya sebagai bubble
// gambar (bisa diketuk untuk lihat besar). Tanpa gambar, field tidak ada.
const IMAGE_MD_RE = /!\[[^\]]*\]\((https?:\/\/[^\s)]+)\)/;
function extractImageUrl(text) {
  const m = IMAGE_MD_RE.exec(String(text || ''));
  return m ? m[1] : null;
}
function agentMessage(agentId, text, messageId, extra) {
  const msg = { type: 'agent_message', agentId, text, messageId, ...(extra || {}) };
  const imageUrl = extractImageUrl(text);
  if (imageUrl) msg.imageUrl = imageUrl;
  return msg;
}

// Simpan pesan ke database permanen (no-op bila database mati). Dipanggil
// untuk pesan owner + tiap balasan agen yang lewat relay.
function storeChat({ messageId, agentId, role, senderName, text, time }) {
  if (!relayDb.isEnabled()) return;
  const msg = agentMessage(agentId || '', text || '', messageId || '');
  relayDb.saveChat({
    messageId: messageId || `m-${Date.now()}`,
    agentId: agentId || '',
    role: role || 'assistant',
    senderName: senderName || '',
    text: text || '',
    imageUrl: msg.imageUrl || '',
    time: time || Date.now(),
  });
}

async function handleChat(ws, msg) {
  const agent = AGENT_BY_ID.get(msg.agentId);
  if (!agent) {
    send(ws, { type: 'error', message: `Agen tidak dikenal: ${msg.agentId || '(kosong)'}` });
    return;
  }
  const text = String(msg.text || '').trim();
  if (!text) {
    send(ws, { type: 'error', message: 'Pesan chat kosong.' });
    return;
  }
  const messageId = String(msg.messageId || `m-${Date.now()}`);
  send(ws, { type: 'agent_typing', agentId: agent.id });
  storeChat({ messageId: `${messageId}-user`, agentId: agent.id, role: 'user', senderName: String(msg.senderName || ws.senderName || 'Owner').slice(0, 64), text, time: Date.now() });
  try {
    // Streaming: potongan jawaban diteruskan ke aplikasi selagi model
    // mengetik (agent_message_chunk), balasan penuh tetap dikirim akhir
    // sebagai agent_message.
    const reply = await askBrain(agent, text, (chunk) => {
      send(ws, { type: 'agent_message_chunk', agentId: agent.id, messageId, chunk });
    });
    send(ws, agentMessage(agent.id, reply, messageId));
    storeChat({ messageId, agentId: agent.id, role: 'assistant', senderName: agent.name, text: reply, time: Date.now() });
    reportActivity(agent.id, `Menjawab chat: ${reply}`).catch(() => {});
    await maybeFollowSop(ws, agent, reply, messageId);
    await maybeCollaborate(ws, agent, reply, text, messageId);
    await maybeBountyPanel(ws, agent, reply, text, messageId);
  } catch (err) {
    console.warn(`[relay] otak ${agent.id} gagal: ${err.message}`);
    send(ws, { type: 'error', message: `Gagal menghubungi otak ${agent.name}: ${err.message}` });
  }
}

// ---------------------------------------------------------------- Chat semua agen (v2.3)
// Mode "Semua agen" dari aplikasi: pemilik mengirim satu pesan, SEMUA 19
// agen menjawab, masing-masing satu balasan singkat (maks 500 karakter).
// Tiap balasan di-broadcast SEGERA setelah kembali (progresif) sebagai
// agent_message dengan messageId "chatall-<req>-<agentId>" dan replyTo =
// messageId permintaan (supaya aplikasi tahu balasan ini menjawab
// permintaan itu). Satu agen gagal = lewati + warning log. Dijalankan
// dengan konkurensi terbatas (5 panggilan otak sekaligus) supaya tidak
// membanjiri Jerouter, dan tidak memblokir chat lain maupun loop obrolan
// otomatis (handler WS tidak menunggu fungsi ini selesai).
// TIDAK menulis ke papan (bukan lapor_aktivitas) supaya papan tidak
// dibanjiri 19 laporan per pesan. Bila tidak ada satu pun agen yang
// menjawab, kirim {type:'error', messageId: <permintaan>} ke peminta.
async function handleChatAll(ws, msg) {
  const text = String(msg.text || '').trim();
  if (!text) {
    send(ws, { type: 'error', message: 'Pesan chat kosong.' });
    return;
  }
  const requestId = String(msg.messageId || `a-${Date.now()}`);
  const reqKey = requestId.replace(/[^A-Za-z0-9_-]/g, '').slice(0, 32) || 'req';
  // Simpan pesan owner ke riwayat permanen (seperti handleChat) — tanpa
  // ini, riwayat relay kehilangan konteks "Semua agen" menjawab apa.
  storeChat({ messageId: `chatall-${reqKey}-user`, agentId: '', role: 'user', senderName: String(msg.senderName || ws.senderName || 'Owner').slice(0, 64), text, time: Date.now() });
  let answered = 0;
  let failed = 0;
  let index = 0;
  async function worker() {
    while (index < AGENTS.length) {
      const agent = AGENTS[index++];
      try {
        const reply = await askBrain(
          agent,
          `Semua agen diminta menjawab pesan pemilik: "${text}". Jawab dengan SATU balasan singkat (1-2 kalimat) sebagai ${agent.name}.`
        );
        const line = String(reply || '').replace(/\s+/g, ' ').trim().slice(0, 500);
        if (!line) { failed += 1; continue; }
        answered += 1;
        broadcast(agentMessage(agent.id, line, `chatall-${reqKey}-${agent.id}`, { replyTo: requestId }));
        storeChat({ messageId: `chatall-${reqKey}-${agent.id}`, agentId: agent.id, role: 'assistant', senderName: agent.name, text: line, time: Date.now() });
      } catch (err) {
        failed += 1;
        console.warn(`[relay] chat_all: otak ${agent.id} gagal: ${err.message}`);
      }
    }
  }
  await Promise.all([worker(), worker(), worker(), worker(), worker()]);
  if (answered === 0) {
    send(ws, { type: 'error', message: 'Tidak ada agen yang menjawab.', messageId: requestId });
  }
  console.log(`[relay] chat_all selesai: ${answered} menjawab, ${failed} gagal (permintaan ${requestId})`);
}

async function handleHandoff(ws, msg) {
  const target = AGENT_BY_ID.get(msg.to);
  if (!target) {
    send(ws, { type: 'error', message: `Agen tujuan handoff tidak dikenal: ${msg.to || '(kosong)'}` });
    return;
  }
  const from = AGENT_BY_ID.get(msg.from);
  const task = String(msg.task || '').trim();
  const context = String(msg.context || '').trim();
  if (!task) {
    send(ws, { type: 'error', message: 'Handoff tanpa tugas.' });
    return;
  }
  const messageId = String(msg.messageId || `h-${Date.now()}`);
  const brief = `Handoff dari ${from ? from.name : msg.from || 'agen lain'}: ${task}${context ? `\nKonteks: ${context}` : ''}`;
  send(ws, { type: 'agent_typing', agentId: target.id });
  try {
    const reply = await askBrain(target, brief, (chunk) => {
      send(ws, { type: 'agent_message_chunk', agentId: target.id, messageId, chunk });
    });
    send(ws, agentMessage(target.id, reply, messageId));
    storeChat({ messageId, agentId: target.id, role: 'assistant', senderName: target.name, text: reply, time: Date.now() });
    reportActivity(target.id, `Menerima handoff dari ${from ? from.id : msg.from}: ${reply}`).catch(() => {});
    await maybeFollowSop(ws, target, reply, messageId);
    await maybeCollaborate(ws, target, reply, task, messageId);
  } catch (err) {
    console.warn(`[relay] handoff ke ${target.id} gagal: ${err.message}`);
    send(ws, { type: 'error', message: `Gagal handoff ke ${target.name}: ${err.message}` });
  }
}

// ---------------------------------------------------------------- A2A (Agent2Agent v1.0.1)
// Handler A2A dibuat di main() setelah rules database dimuat (lihat bawah),
// supaya kartu agen memakai rules terbaru (DB > rules.json). Jalur HTTP
// JSON-RPC + SSE tambahan di samping WebSocket (port sama, tanpa proses
// baru); aktif hanya bila A2A_ENABLED=true, bila mati endpoint A2A 404.
let a2aHandler = null;

const server = http.createServer(async (req, res) => {
  if (req.url === '/health' || req.url === '/health/') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      status: 'ok',
      relay: 'suki-relay',
      version: VERSION,
      agents: AGENTS.length,
      clients: clients.size,
      brainMode: BRAIN_MODE,
      model: JEROUTER_MODEL,
      a2aEnabled: A2A_ENABLED,
      uptimeSeconds: Math.floor((Date.now() - STARTED_AT) / 1000),
    }));
    return;
  }
  // A2A: /.well-known/agent-card.json dan /a2a/* (lihat relay/a2a.js).
  const urlPath = req.url.split('?')[0];
  if (A2A_ENABLED && a2aHandler && (urlPath === '/.well-known/agent-card.json' || urlPath === '/a2a' || urlPath.startsWith('/a2a/'))) {
    await a2aHandler(req, res);
    return;
  }
  res.writeHead(404, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ error: 'not found — pakai WebSocket, atau GET /health' }));
});

const wss = new WebSocket.Server({ server });

wss.on('connection', (ws) => {
  clients.add(ws);
  ws.isAlive = true;
  ws.on('pong', () => { ws.isAlive = true; });
  send(ws, { type: 'welcome', relay: 'suki-relay', version: VERSION });
  send(ws, agentsStatus());
  console.log(`[relay] client terhubung (${clients.size} aktif)`);

  ws.on('message', (raw) => {
    let msg;
    try {
      msg = JSON.parse(String(raw));
    } catch {
      send(ws, { type: 'error', message: 'Pesan bukan JSON yang valid.' });
      return;
    }
    switch (msg.type) {
      case 'hello':
        // Identitas pengirim dari aplikasi Owner (label, belum autentikasi
        // server — verifikasi sungguhan menunggu keputusan deploy terpisah).
        ws.senderRole = String(msg.senderRole || '').slice(0, 32);
        ws.senderName = String(msg.senderName || '').slice(0, 64);
        if (ws.senderName) console.log(`[relay] hello dari ${ws.senderRole || 'app'}: ${ws.senderName}`);
        send(ws, agentsStatus());
        // Pin permanen dari database — aplikasi menggabungkan dengan
        // pin lokalnya (relay menang bila ada).
        send(ws, { type: 'pins', pins: relayDb.getPins() });
        break;
      case 'history': {
        // Riwayat permanen dari database — aplikasi memintanya bila
        // riwayat lokalnya kosong (mis. setelah install ulang).
        const rows = relayDb.getHistory(msg.limit || 100);
        send(ws, { type: 'history', messages: rows });
        break;
      }
      case 'pin':
        // Pesan yang di-pin aplikasi ikut tersimpan permanen di server.
        relayDb.savePin({
          agentId: msg.agentId || '',
          senderName: (msg.message && msg.message.senderName) || msg.senderName || '',
          text: (msg.message && msg.message.text) || msg.text || '',
          imageUrl: (msg.message && msg.message.imageUrl) || msg.imageUrl || '',
          time: (msg.message && msg.message.time) || msg.time || 0,
        });
        break;
      case 'unpin':
        relayDb.deletePin({
          senderName: (msg.message && msg.message.senderName) || msg.senderName || '',
          text: (msg.message && msg.message.text) || msg.text || '',
          time: (msg.message && msg.message.time) || msg.time || 0,
        });
        break;
      case 'backup':
        // Aplikasi/agen meminta backup sekarang (Lapis 1 VPS + Lapis 2
        // Drive bila dikonfigurasi). Balasan: backup_status.
        backup.runBackup(relayDb)
          .then((result) => send(ws, { type: 'backup_status', ok: true, ...result }))
          .catch((err) => send(ws, { type: 'backup_status', ok: false, reason: err.message }));
        break;
      case 'chat':
        handleChat(ws, msg).catch((e) => console.warn(`[relay] chat error: ${e.message}`));
        break;
      case 'chat_all':
        handleChatAll(ws, msg).catch((e) => console.warn(`[relay] chat_all error: ${e.message}`));
        break;
      case 'handoff':
        handleHandoff(ws, msg).catch((e) => console.warn(`[relay] handoff error: ${e.message}`));
        break;
      case 'auto_chat':
        autoChatEnabled = msg.enabled !== false;
        console.log(`[relay] Obrolan otomatis ${autoChatEnabled ? 'dihidupkan' : 'dimatikan'} oleh aplikasi`);
        // Dihidupkan lagi: mulai rantai ronde (langsung; kalau ada timer
        // tertunda, scheduleAutoChatRound menggantikannya).
        if (autoChatEnabled) scheduleAutoChatRound(0);
        break;
      case 'ping':
        send(ws, { type: 'pong' });
        break;
      default:
        send(ws, { type: 'error', message: `Tipe pesan tidak dikenal: ${msg.type || '(kosong)'}` });
    }
  });

  ws.on('close', () => {
    clients.delete(ws);
    console.log(`[relay] client putus (${clients.size} aktif)`);
  });
  ws.on('error', (err) => console.warn(`[relay] WS error: ${err.message}`));
});

// Heartbeat: ping tiap 30 detik, putuskan koneksi yang tidak menjawab.
setInterval(() => {
  for (const ws of clients) {
    if (ws.isAlive === false) { ws.terminate(); clients.delete(ws); continue; }
    ws.isAlive = false;
    try { ws.ping(); } catch { /* abaikan */ }
  }
}, 30000);

// ---------------------------------------------------------------- Mode Otomatis
// Tiap AUTO_MODE_INTERVAL_MS: sapu feed, cari tugas backlog berumur >48 jam,
// minta rencana status ke agen pemiliknya, dorong hasilnya ke semua aplikasi
// yang terhubung, dan tulis balik via lapor_aktivitas (hanya bila token ada).
// Tugas tanpa tanggal: dianggap lama hanya bila judul/isi mengandung "backlog".
function parseFeedDate(timeStr) {
  if (!timeStr) return null;
  const d = new Date(timeStr);
  return Number.isNaN(d.getTime()) ? null : d;
}

async function autoModeSweep() {
  const feed = await fetchFeed();
  if (feed.length === 0) return;
  const now = Date.now();
  const stale = [];
  for (const item of feed) {
    // Hanya tugas (punya agentId + status), bukan pengumuman.
    if (!item.agentId || item.status !== 'backlog') continue;
    const date = parseFeedDate(item.time);
    // Tugas tanpa tanggal dianggap lama hanya bila judul/isi mengandung "backlog".
    const isOld = date
      ? (now - date.getTime() > 48 * 3600 * 1000)
      : `${item.title} ${item.body}`.toLowerCase().includes('backlog');
    if (!isOld) continue;
    const owner = AGENT_BY_ID.get(item.agentId);
    if (owner) stale.push({ item, owner });
  }
  // Satu sapuan: maks 3 tugas, supaya tidak membanjiri chat.
  for (const { item, owner } of stale.slice(0, 3)) {
    console.log(`[relay] Mode Otomatis: tugas backlog >48 jam milik ${owner.id}: ${item.title || item.body.slice(0, 60)}`);
    try {
      const plan = await askBrain(
        owner,
        `Mode Otomatis: tugas ini sudah backlog lebih dari 48 jam — "${item.title || item.body}". Buat rencana status singkat: apa hambatannya, langkah berikutnya, dan kapan selesai.`
      );
      const autoId = `auto-${Date.now()}`;
      broadcast(agentMessage(owner.id, plan, autoId));
      storeChat({ messageId: autoId, agentId: owner.id, role: 'assistant', senderName: owner.name, text: plan, time: Date.now() });
      reportActivity(owner.id, `Mode Otomatis — rencana backlog >48 jam: ${plan}`).catch(() => {});
    } catch (err) {
      console.warn(`[relay] Mode Otomatis gagal untuk ${owner.id}: ${err.message}`);
    }
  }
}

setInterval(() => {
  autoModeSweep().catch((e) => console.warn(`[relay] sapuan otomatis error: ${e.message}`));
}, AUTO_MODE_INTERVAL_MS);

// ---------------------------------------------------------------- Obrolan otomatis
// TERUS-MENERUS (v2.2.1): begitu satu ronde obrolan selesai, ronde
// berikutnya langsung dijadwalkan setelah jeda singkat AUTO_CHAT_GAP_MS
// (default 5 detik) — tanpa timer 5 menit. Topik bergilir: feed papan
// terbaru yang belum dipakai di 4 ronde terakhir; bila tidak ada, putar
// 4 topik default bergilir. Lima agen bicara, masing-masing SATU baris
// singkat (1-2 kalimat), tiap baris di-broadcast ke semua aplikasi yang
// terhubung sebagai agent_message dengan messageId "auto-chat-<ronde>-<giliran>".
// Satu ronde dalam satu waktu; gagal panggil otak = warning di log, ronde
// lanjut ke agen berikutnya (tanpa retry beruntun, tanpa crash).
// Obrolan otomatis TIDAK menulis ke papan (bukan lapor_aktivitas) supaya
// papan tidak dibanjiri obrolan. Aplikasi bisa mematikan/menghidupkan
// loop dengan pesan {"type":"auto_chat","enabled":bool} (default hidup).
// CATATAN: obrolan terus-menerus berarti panggilan model ke Jerouter juga
// jalan terus (tiap ronde ~5 panggilan).
const AUTO_CHAT_DEFAULT_TOPICS = [
  'progres Suki Office minggu ini: apa yang sudah selesai dan apa yang masih tertunda?',
  'ide konten baru untuk Suki Apps minggu depan?',
  'bagaimana cara mempercepat tugas backlog yang sudah lewat 48 jam?',
  'apa yang bisa diperbaiki dari cara kerja tim desain dan tim konten?',
];

let autoChatEnabled = true;
let autoChatRunning = false;
let autoChatCursor = 0;
let autoChatTopicCursor = 0;
// Kunci topik 4 ronde terakhir — topik yang sama tidak dipakai berulang.
const recentTopicKeys = [];
function noteTopicKey(key) {
  recentTopicKeys.push(key);
  while (recentTopicKeys.length > 4) recentTopicKeys.shift();
}

function pickAutoChatTopic(feed) {
  // Feed terbaru yang belum dipakai di 4 ronde terakhir (putar semua item
  // feed, bukan hanya yang pertama, supaya topik bergilir).
  for (const it of feed || []) {
    const text = String(it.title || it.body || '').trim();
    if (!text) continue;
    const key = `feed:${text.slice(0, 120)}`;
    if (recentTopicKeys.includes(key)) continue;
    noteTopicKey(key);
    return { topic: text.slice(0, 200), ownerId: it.agentId || '' };
  }
  // Tidak ada item feed baru — putar 4 topik default bergilir.
  for (let n = 0; n < AUTO_CHAT_DEFAULT_TOPICS.length; n += 1) {
    const topic = AUTO_CHAT_DEFAULT_TOPICS[autoChatTopicCursor % AUTO_CHAT_DEFAULT_TOPICS.length];
    autoChatTopicCursor += 1;
    const key = `default:${topic}`;
    if (!recentTopicKeys.includes(key)) {
      noteTopicKey(key);
      return { topic, ownerId: '' };
    }
  }
  // Semua topik sudah dipakai di 4 ronde terakhir — pakai topik default
  // berikutnya apa adanya (tidak ada pilihan lain).
  const topic = AUTO_CHAT_DEFAULT_TOPICS[autoChatTopicCursor % AUTO_CHAT_DEFAULT_TOPICS.length];
  autoChatTopicCursor += 1;
  noteTopicKey(`default:${topic}`);
  return { topic, ownerId: '' };
}

function pickAutoChatAgents(ownerId) {
  const picked = [];
  const owner = ownerId ? AGENT_BY_ID.get(ownerId) : null;
  if (owner) picked.push(owner);
  let guard = 0;
  while (picked.length < 5 && guard < AGENTS.length * 2) {
    const cand = AGENTS[autoChatCursor % AGENTS.length];
    autoChatCursor += 1;
    guard += 1;
    if (!picked.some((a) => a.id === cand.id)) picked.push(cand);
  }
  return picked.slice(0, 5);
}

async function autoChatRound() {
  if (!autoChatEnabled || autoChatRunning) return;
  autoChatRunning = true;
  const roundId = Date.now();
  try {
    const feed = await fetchFeed();
    const { topic, ownerId } = pickAutoChatTopic(feed);
    const speakers = pickAutoChatAgents(ownerId);
    if (speakers.length === 0) return;
    console.log(`[relay] Obrolan otomatis: ronde ${roundId}, topik "${topic.slice(0, 80)}", agen: ${speakers.map((a) => a.id).join(', ')}`);
    const said = [];
    for (let i = 0; i < speakers.length; i += 1) {
      const agent = speakers[i];
      const context = said.length > 0
        ? `\nObrolan sejauh ini:\n${said.map((s) => `${s.name}: ${s.text}`).join('\n')}`
        : '\n(Kamu yang membuka obrolan.)';
      const prompt = `Ronde obrolan Suki Office — topik: "${topic}".${context}\n\nJawab dengan SATU baris singkat (1-2 kalimat) sebagai ${agent.name}, menanggapi topik dan obrolan di atas. Jangan mengulang kalimat agen lain.`;
      try {
        const reply = await askBrain(agent, prompt);
        // Satu baris singkat: rapatkan spasi dan batasi 500 karakter.
        const line = String(reply || '').replace(/\s+/g, ' ').trim().slice(0, 500);
        if (!line) continue;
        said.push({ name: agent.name, text: line });
        broadcast(agentMessage(agent.id, line, `auto-chat-${roundId}-${i}`));
        storeChat({ messageId: `auto-chat-${roundId}-${i}`, agentId: agent.id, role: 'assistant', senderName: agent.name, text: line, time: Date.now() });
      } catch (err) {
        console.warn(`[relay] Obrolan otomatis: otak ${agent.id} gagal: ${err.message}`);
      }
    }
  } catch (err) {
    console.warn(`[relay] Obrolan otomatis ronde ${roundId} gagal: ${err.message}`);
  } finally {
    autoChatRunning = false;
  }
}

// Penjadwal rantai terus-menerus: satu timer dalam satu waktu; ronde
// berikutnya dijadwalkan begitu ronde sebelumnya selesai. Memanggil lagi
// saat timer sudah tertunda hanya menggantikan timer lama (idempotent).
let autoChatTimer = null;

function scheduleAutoChatRound(delayMs) {
  if (autoChatTimer) clearTimeout(autoChatTimer);
  autoChatTimer = setTimeout(async () => {
    autoChatTimer = null;
    try {
      await autoChatRound();
    } catch (e) {
      console.warn(`[relay] obrolan otomatis error: ${e.message}`);
    }
    // Ronde berikutnya hanya bila loop masih hidup (bisa dimatikan aplikasi
    // lewat pesan auto_chat saat ronde/timer sedang berjalan).
    if (autoChatEnabled) scheduleAutoChatRound(AUTO_CHAT_GAP_MS);
  }, delayMs);
}

// Ronde pertama tak lama setelah start, supaya pemilik langsung melihat
// obrolan begitu aplikasi terhubung.
scheduleAutoChatRound(30000);

// Start: inisialisasi database dulu (async), lalu dengarkan port.
// Rules dari database (bila ada) lebih diutamakan daripada rules.json —
// database disalin dari rules.json saat pertama start.
(async () => {
  await relayDb.init(RULES_BY_ID);
  const dbRules = relayDb.getRules();
  if (Object.keys(dbRules).length > 0) {
    Object.assign(RULES_BY_ID, dbRules);
    console.log(`[relay] Rules jobdesk dipakai dari database (${Object.keys(dbRules).length} agen).`);
  }
  // A2A: handler dibuat di sini (setelah rules DB dimuat) — kartu agen
  // memakai rules terbaru. Toggle tetap env A2A_ENABLED (default MATI).
  a2aHandler = a2a.createSukiA2aHandler({
    agents: AGENTS,
    rulesById: RULES_BY_ID,
    version: VERSION,
    askBrain,
    isStuck,
    storeChat,
    reportActivity,
    db: relayDb,
  });
  server.listen(PORT, () => {
    console.log(`[relay] suki-relay v${VERSION} jalan di port ${PORT} (brain=${BRAIN_MODE}, model=${JEROUTER_MODEL}, agen=${AGENTS.length})`);
    console.log(`[relay] A2A (Agent2Agent v1.0.1): ${A2A_ENABLED ? 'AKTIF — endpoint /.well-known/agent-card.json dan /a2a/*' : 'MATI (default) — hidupkan dengan A2A_ENABLED=true'}.`);
    console.log(`[relay] Obrolan otomatis TERUS-MENERUS, jeda ${AUTO_CHAT_GAP_MS} ms antar ronde (default hidup; aplikasi bisa mematikan via auto_chat).`);
    console.log(`[relay] Rules jobdesk dimuat untuk ${Object.keys(RULES_BY_ID).length} agen (rules.json${relayDb.isEnabled() ? ' + database' : ''}).`);
    console.log(`[relay] Database permanen: ${relayDb.isEnabled() ? 'AKTIF (suki.db — riwayat, pin, rules, tugas)' : 'MATI — jalankan npm install di /opt/suki-relay'}.`);
    // Backup dua lapis: sekali saat start, lalu tiap 24 jam. Bisa juga
    // dipicu aplikasi/agen lewat pesan WS {type:'backup'}.
    backup.runBackup(relayDb).catch((e) => console.warn(`[backup] start gagal: ${e.message}`));
    setInterval(() => {
      backup.runBackup(relayDb).catch((e) => console.warn(`[backup] berkala gagal: ${e.message}`));
    }, 24 * 60 * 60 * 1000);
    if (BRAIN_MODE === 'local-client') {
      console.log('[relay] BRAIN_MODE=local-client — KHUSUS UJI LOKAL, bukan produksi.');
    }
    if (!MCP_TOKEN) {
      console.warn('[relay] MCP_TOKEN kosong — lapor_aktivitas akan dilewati (chat tetap jalan).');
    }
    if (BRAIN_MODE === 'direct' && !JEROUTER_API_KEY) {
      console.warn('[relay] JEROUTER_API_KEY kosong — mode direct tidak bisa menjawab sampai key diisi.');
    }
  });
})();
