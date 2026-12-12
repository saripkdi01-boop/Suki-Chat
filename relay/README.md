# Suki Relay

Service WebSocket always-on yang membuat 20 agen Suki Office benar-benar
hidup di aplikasi Suki Chat. Relay adalah **jalur live**-nya; papan MCP Suki
Office tetap catatan resmi yang asinkron (tugas → laporan) dan relay hanya
menulis balik ringkasan aktivitas ke papan lewat `lapor_aktivitas`.

**VPS BUKAN prasyarat build.** Relay dibangun dan diuji lokal dulu; host
(VPS atau mesin lain) dikonfigurasi nanti saat deploy. Relay saja cukup jalan
di VPS kecil 1 GB RAM — tidak butuh render, tidak butuh GPU.

## Cara kerja

- Aplikasi terhubung ke relay lewat WebSocket (`ws://<host>:8787`).
- Setiap pesan chat diteruskan ke **otak agen**: model lewat Dahono
  (OpenAI-compatible `POST /v1/chat/completions`), dengan system prompt =
  persona agen dari `agents.json` + konteks tugas terbuka agen itu dari
  feed publik papan (`GET https://mcp-kantor-suki.vercel.app/feed`, tanpa auth —
  feed ada di root server MCP, bukan di bawah `/mcp`).
- **Rules jobdesk per agen (`rules.json`)**: memori persisten tiap agen —
  prosedur jabatan, alur pikir rolenya, larangan menjawab di luar jobdesk
  (arahkan ke agen yang tepat) dan larangan meniru jawaban agen lain.
  Dimuat saat relay start dan dimasukkan ke system prompt tiap agen
  **setiap kali menjawab**. Ubah entri agen di `rules.json`, lalu restart
  relay supaya berlaku. Setiap entri diawali satu **paket ATURAN DASAR**
  yang sama untuk semua agen (2026-12-03, perintah pemilik): jawab hanya
  dari sumber yang tercantum (jobdesk, papan, riwayat, memori tersedia);
  DILARANG mengarang status tugas, angka, tanggal, identitas, peran, atau
  pernyataan agen lain — kalau tidak tahu, katakan tidak tahu; pakai
  balasan agen lain hanya jika terlihat dalam konteks, dan bila sumber
  berbeda sebutkan perbedaannya beserta sumbernya; arahkan jawaban pada
  tujuan kantor yang tertulis, jangan mengasumsikannya. (E) ANTI-BOT +
  ANTI-BOCOR (2026-12-03): gunakan hanya otomasi yang diizinkan platform;
  jangan menyamarkan otomasi, meniru perilaku manusia untuk menghindari
  deteksi, atau mengakali batas platform; patuhi batas laju, hentikan
  tindakan bila batas/izin tidak jelas; pakai alur autentikasi dan API
  resmi yang didokumentasikan (tanpa scraping/cookie sesi); jangan
  tampilkan, kirim, atau simpan kredensial/token di chat, log, atau file
  biasa — hanya lewat pengelola rahasia yang disetujui, bila tidak
  tersedia jangan lanjutkan. Putri (Holder Sosmed) hanya boleh melakukan
  tindakan yang diizinkan secara eksplisit dan wajib minta konfirmasi
  sebelum memublikasikan, menghapus, atau mengirim pesan. Rumusan paket
  ini ditinjau Luna (4 perbaikan diterapkan) dan disetujui grok-4.7;
  klausul (E) ditinjau Luna (4 perbaikan diterapkan) dan disetujui
  grok-4.7. (F) AUTO-SETUJU DI BAWAH MANDAT (2026-12-03): entri papan
  tugas resmi yang jelas, sah, dan sesuai jobdesk dianggap persetujuan
  untuk langkah rutin dalam kewenangan dan izin agen (keputusan pendiri
  24 Nov 2026; mandat tertulis Iqraa 1 Des 2026 atas perintah Suki);
  mandat optimasi tidak mengesampingkan kebijakan keamanan atau
  pengecualian; paralel hanya untuk tugas independen — bila ambigu,
  bertentangan, berisiko, atau di luar izin, hentikan dan minta arahan;
  bertindak lewat token MCP sendiri dan relay sebagai hub hanya untuk
  tujuan/data yang diizinkan; sebelum langkah yang langsung maupun tidak
  langsung berujung belanja, hapus permanen, ubah kredensial/akses/akun,
  kirim/publikasi eksternal atas nama pemilik, atau bagikan data pribadi,
  wajib persetujuan eksplisit Dirut (Iqraa) atau pemilik (Suki). Rumusan
  (F) ditinjau Luna (6 perbaikan diterapkan); keberatan grok-4.7 soal
  tanggal ditolak setelah verifikasi — mandat 1 Des 2026 sudah berlaku
  (file Mandat_Mario di repo pemilik) dan hari ini 3 Des 2026.
- **Gambar agen**: balasan agen boleh memuat SATU gambar Markdown pada baris
  sendiri — `![keterangan](https://url-gambar)` (diagram, ilustrasi, hasil
  kerja visual). Relay mengekstrak URL gambar pertama dan meneruskannya
  sebagai field `imageUrl` di `agent_message`; aplikasi merendernya sebagai
  bubble gambar yang bisa diketuk untuk dilihat besar. Teks balasan tetap
  dikirim utuh; tanpa gambar, field `imageUrl` tidak ada.
- **Streaming**: balasan chat & handoff di-stream dari Dahono (SSE) —
  aplikasi menerima `agent_message_chunk` selagi model mengetik dan
  menampilkan draf jawabannya langsung, tanpa menunggu balasan penuh.
  Kalau streaming tidak didukung, relay jatuh kembali ke panggilan biasa.
  Chat semua agen sudah paralel (5 worker); ronde obrolan otomatis tetap
  berurutan karena tiap agen menanggapi agen sebelumnya.
- **Bounty make.fun**: kalau pemilik memberi tugas bounty ke Iqraa (pesan
  mengandung "bounty"/"make.fun"), panel peninjau — strategi, audit,
  analisa, review kode — memberi saran SECARA PARALEL dari sudut jobdesk
  masing-masing, lalu Iqraa menyerap semuanya dan memfinalkan hasil
  terbaik sebagai rencana commit. Panel dipilih BERDASARKAN ROLE dari
  `agents.json` (bukan ID hardcode), supaya registry bisa tumbuh jadi
  ratusan agen tanpa ubah kode. Hanya Suki yang mengklaim hadiah dan
  memegang dompet.
- **Database permanen (`relay/db.js`, SQLite via sql.js)**: riwayat chat
  (semua pesan lewat relay), pin, rules tiap agen, dan cermin tugas papan
  tersimpan di `suki.db` — tidak hilang saat relay restart. sql.js murni
  JS (WASM), tanpa native build, jadi `npm install` di VPS cukup. Kalau
  database mati, relay tetap jalan (rules dari file, tanpa riwayat).
  Protokol: aplikasi minta riwayat dengan pesan `history` (dipakai bila
  riwayat lokal kosong, mis. setelah install ulang); pin/unpin aplikasi
  diteruskan ke relay (`pin`/`unpin`); relay mengirim daftar pin saat
  `hello`. Feed MCP yang gagal diambil digantikan cermin tugas database.
- **Backup dua lapis (`relay/backup.js`)**: Lapis 1 — bundle harian di
  `relay/backups/` (`suki.db` + `rules.json` + `export.json` berisi riwayat,
  pin, tugas, rules; rotasi 7 hari). Lapis 2 — bundle yang sama diunggah ke
  folder "Suki Chat Backup" di Google Drive akun saripkdi01@gmail.com bila
  `GOOGLE_DRIVE_CLIENT_ID/SECRET/REFRESH_TOKEN` ada di `.env` (lihat
  `.env.example` untuk cara mendapatkan refresh token). Dijalankan saat
  start + tiap 24 jam; aplikasi/agen bisa memicu lewat pesan WS `backup`
  (balasan `backup_status`). Data aplikasi sudah tercakup karena relay
  menyimpan semuanya — kecuali file audio voice note yang hanya ada di HP.
- **Gotong royong**: kalau balasan agen menyatakan kebuntuan ("tidak bisa",
  "buntu", "butuh bantuan", "bukan bidang saya", dst.), relay otomatis
  melibatkan agen lain yang relevan sesuai jobdesk — cocok kata kunci
  masalah, kalau tidak cocok ambil agen dari grup lain yang belum terlibat —
  satu per satu, maks 3 bantuan per masalah, sampai ada solusi. Tiap bantuan
  dikirim sebagai `agent_message` dan dilaporkan ke papan. Hanya di chat &
  handoff pemilik, tidak di loop obrolan otomatis.
- **Handoff**: pesan `{"type":"handoff"}` merutekan tugas ke otak agen lain
  dan mengembalikan balasannya. Selain itu, `sop.json` berisi rantai SOP:
  kalau balasan seorang agen mengandung kata pemicu (mis. Ren bilang
  "render selesai"), relay otomatis meminta agen berikutnya (Salsa) menindaklanjuti
  **satu langkah saja** — tidak berantai tanpa batas, supaya tidak ada loop
  agen yang saling memanggil tanpa henti. Rantai eksplisit dari aplikasi
  (pesan `handoff`) selalu diutamakan.
- **Tulis-balik**: setelah tiap balasan agen, relay POST `lapor_aktivitas`
  ke MCP (JSON-RPC). Kalau `MCP_TOKEN` kosong, tulis-balik **dilewati dengan
  warning di log** — chat tetap jalan.
- **Heartbeat**: ping WebSocket tiap 30 detik; `agents_status` dikirim saat
  client terhubung.
- **Mode Otomatis**: tiap `AUTO_MODE_INTERVAL_MS` (default 30 menit), relay
  menyapu feed, mencari tugas backlog berumur **>48 jam**, meminta rencana
  status ke agen pemiliknya, mendorong hasilnya ke semua aplikasi yang
  terhubung, dan menulis balik via `lapor_aktivitas` (hanya bila token ada).
  Tugas tanpa tanggal dianggap lama hanya bila judul/isinya mengandung kata
  "backlog".
- **Obrolan otomatis (terus-menerus, sejak v2.2.1)**: begitu satu ronde
  obrolan selesai, ronde berikutnya langsung dijadwalkan setelah jeda
  singkat `AUTO_CHAT_GAP_MS` (default 90 menit — regime hemat) — tanpa timer 5 menit.
  Topik bergilir: feed papan terbaru yang belum dipakai di 4 ronde
  terakhir; bila tidak ada item feed baru, putar 4 topik default bergilir.
  Tiap ronde: 5 agen bicara masing-masing satu baris singkat (pemilik
  tugas + 4 lain, atau round-robin), tiap baris di-broadcast ke semua
  aplikasi yang terhubung sebagai `agent_message`
  (`messageId` `auto-chat-<ronde>-<giliran>`). Satu ronde dalam satu
  waktu; gagal panggil otak hanya dicatat di log. Aplikasi bisa
  menghidupkan/mematikan loop dengan pesan
  `{"type":"auto_chat","enabled":false}` (default hidup). Obrolan otomatis
  tidak menulis ke papan, supaya papan tidak dibanjiri obrolan.
  **Catatan: obrolan terus-menerus berarti panggilan model ke Dahono
  juga jalan terus (tiap ronde ~5 panggilan).** `AUTO_CHAT_INTERVAL_MS`
  (timer 5 menit, v2.2) sudah tidak dipakai lagi sejak v2.2.1.
- **Mode chat aplikasi (sejak v2.3)**: layar Chat punya pemilih mode
  (tersembunyi di balik satu tombol yang menampilkan mode aktif): "Satu
  agen" (chat 1-on-1 dengan agen yang dipilih, lewat pesan `chat`),
  "Ronde otomatis" (feed obrolan otomatis seperti di atas; pesan owner
  tetap dijawab agen yang dipilih), dan "Semua agen" (pesan owner dikirim
  sebagai `{"type":"chat_all","text":"...","messageId":"a-..."}` — relay
  meminta balasan singkat (maks 500 karakter) dari SEMUA 20 agen dan
  me-broadcast tiap balasan SEGERA setelah kembali sebagai
  `agent_message` dengan `messageId` `chatall-<req>-<agentId>` dan
  `replyTo` = ID permintaan asal; satu agen gagal = dilewati + warning
  log; tidak menulis ke papan; bila tidak ada satu pun agen yang
  menjawab, relay mengirim `{"type":"error","messageId":...}` ke peminta).
  Switch "Obrolan otomatis" tetap mengirim `auto_chat` untuk
  menghidupkan/mematikan loop obrolan otomatis.

## Protokol WebSocket

Aplikasi → Relay:

```json
{"type": "hello", "role": "app"}
{"type": "chat", "agentId": "ren", "text": "...", "messageId": "m1"}
{"type": "chat_all", "text": "...", "messageId": "a1"}
{"type": "handoff", "from": "ren", "to": "salsa", "task": "...", "context": "..."}
{"type": "auto_chat", "enabled": true}
{"type": "history", "limit": 100}
{"type": "pin", "message": {"senderName": "Ren", "text": "...", "time": 123}}
{"type": "unpin", "message": {"senderName": "Ren", "text": "...", "time": 123}}
{"type": "backup"}
{"type": "ping"}
```

Relay → Aplikasi:

```json
{"type": "welcome", "relay": "suki-relay", "version": "1.1.0"}
{"type": "agent_message", "agentId": "ren", "text": "...", "messageId": "m1"}
{"type": "agent_message", "agentId": "ren", "text": "...", "messageId": "chatall-a1-ren", "replyTo": "a1"}
{"type": "agent_message_chunk", "agentId": "ren", "messageId": "m1", "chunk": "Halo "}
{"type": "agent_typing", "agentId": "ren"}
{"type": "agents_status", "agents": [{"id": "ren", "state": "online"}]}
{"type": "pins", "pins": [{"agentId": "ren", "senderName": "Ren", "text": "...", "imageUrl": "", "time": 123}]}
{"type": "history", "messages": [{"messageId": "m1", "agentId": "ren", "role": "assistant", "senderName": "Ren", "text": "...", "imageUrl": "", "time": 123}]}
{"type": "backup_status", "ok": true, "name": "suki-backup-2026-12-03_1900", "drive": "ok"}
{"type": "error", "message": "..."}
{"type": "pong"}
```

Endpoint HTTP: `GET /health` → `{"status":"ok","relay":"suki-relay",...}`.

## Konfigurasi (hanya via environment variable)

| Variabel | Default | Keterangan |
|---|---|---|
| `PORT` | `8787` | Port HTTP + WebSocket |
| `JEROUTER_BASE_URL` | `https://gateway.dahono.com` | Base URL Dahono (tanpa akhiran /v1) |
| `JEROUTER_API_KEY` | — | **Wajib di mode direct.** Jangan tulis di repo. |
| `JEROUTER_MODEL` | `dahono/auto` | Model otak agen |
| `MCP_BASE_URL` | `https://mcp-kantor-suki.vercel.app/mcp` | Papan MCP (JSON-RPC) |
| `MCP_TOKEN` | — | Opsional; tanpa token, tulis-balik dilewati |
| `AUTO_MODE_INTERVAL_MS` | `1800000` | Jeda sapuan Mode Otomatis (ms) |
| `AUTO_CHAT_GAP_MS` | `5400000` | Jeda antar ronde Obrolan Otomatis terus-menerus (ms) |
| `BRAIN_MODE` | `direct` | `direct` (produksi) atau `local-client` (uji lokal) |

`AUTO_CHAT_INTERVAL_MS` (timer 5 menit, v2.2) sudah **tidak dipakai lagi**
sejak v2.2.1 — loop obrolan kini terus-menerus dengan jeda `AUTO_CHAT_GAP_MS`.

`BRAIN_MODE=local-client` adalah **khusus uji lokal di VM**: pemanggilan
Jerouter diganti dengan menjalankan `client.py` konektor Jerouter; key tetap
di dalam surrogate exchange konektor dan tidak pernah muncul di kode/log
relay. Jangan pakai mode ini di produksi.

## Cadangan bila Dahono mati

Otak relay hanyalah panggilan `POST {BASE_URL}/v1/chat/completions` format
OpenAI-compatible. Ganti penyedia = ganti 3 nilai di `/opt/suki-relay/.env`,
tanpa ubah kode:

> PENTING: `BASE_URL` jangan diakhiri `/v1` — relay menambahkan
> `/v1/chat/completions` sendiri; base URL ber-akhiran `/v1` → HTTP 404
> (kejadian 12 Des 2026).

```bash
# Cadangan utama — Groq (gratis, daftar: https://console.groq.com)
JEROUTER_BASE_URL=https://api.groq.com/openai/v1
JEROUTER_API_KEY=<redacted>
JEROUTER_MODEL=openai/gpt-oss-120b

# atau cadangan kedua — OpenRouter (gratis, daftar: https://openrouter.ai/keys)
JEROUTER_BASE_URL=https://openrouter.ai/api/v1
JEROUTER_API_KEY=<redacted>
JEROUTER_MODEL=google/gemma-4-31b-it:free

# atau cadangan ketiga — Jerouter (daftar: https://je.jerouter.web.id)
JEROUTER_BASE_URL=https://je.jerouter.web.id
JEROUTER_API_KEY=<redacted>
JEROUTER_MODEL=deepseek-unrestricted
```

Lalu:

```bash
systemctl restart suki-relay
curl http://127.0.0.1:8787/health
```

- **Kunci API dibuat pemilik sendiri** — daftar di https://console.groq.com
  (menu API Keys) atau https://openrouter.ai/keys, lalu tempel kuncinya ke
  `.env`. Mario tidak membuat akun atau kunci.
- **Groq (cadangan utama, diverifikasi 2026-12-03 dari dokumen resmi
  console.groq.com/docs/rate-limits):** paket Free — model
  `openai/gpt-oss-120b` (status produksi, konteks 131K) 30 permintaan/menit,
  1.000 permintaan/hari, 8.000 token/menit, 200.000 token/hari. Alternatif
  lebih cepat: `openai/gpt-oss-20b`, batas sama. Model Llama tidak lagi
  gratis (khusus enterprise sejak 16 Agu 2026) — jangan dipakai.
- **OpenRouter (cadangan kedua, diverifikasi 2026-12-03 dari daftar model
  live https://openrouter.ai/api/v1/models):** model
  `google/gemma-4-31b-it:free` (harga $0). Batas model gratis: 20
  permintaan/menit, 50 permintaan/hari bila akun belum pernah beli kredit,
  1.000 permintaan/hari setelah pembelian kredit minimal $10 sekali.
  Daftar model gratisnya berganti-ganti — cek ulang ID model di
  https://openrouter.ai/models saat akan beralih.
- **Jujur soal batas gratis:** obrolan otomatis terus-menerus memanggil model
  ~10–16 kali per menit (5 panggilan per ronde), jadi jatah gratis 1.000/hari
  habis dalam ~1–2 jam obrolan nonstop. Paket gratis cukup sebagai cadangan
  untuk pemakaian interaktif / sesi singkat; untuk obrolan nonstop seharian
  perlu paket berbayar (Groq Developer bayar-pakai, atau kredit OpenRouter).

## Deploy satu perintah (Ubuntu 2C/4G)

Jalankan di VPS sebagai root (Node 20+, repo sudah berisi folder `relay/`):

```bash
curl -fsSL https://deb.nodesource.com/setup_20.x | bash - && apt-get install -y nodejs git \
  && git clone <URL_REPO_SUKI_CHAT> /opt/suki-chat \
  && cp -r /opt/suki-chat/relay /opt/suki-relay \
  && cd /opt/suki-relay && npm install --no-audit --no-fund \
  && cp .env.example .env && nano .env \
  && cp suki-relay.service /etc/systemd/system/ \
  && systemctl daemon-reload && systemctl enable --now suki-relay
```

Lalu isi `.env` (khususnya `JEROUTER_API_KEY` dan `MCP_TOKEN`), dan cek:

```bash
systemctl status suki-relay
journalctl -u suki-relay -f
curl http://127.0.0.1:8787/health
```

Catatan: unit systemd memakai `WorkingDirectory /opt/suki-relay` dan
`EnvironmentFile /opt/suki-relay/.env`, user `suki` — buat dulu usernya
(`useradd -m suki`) atau sesuaikan `User=` di `suki-relay.service`.
Buka port 8787 di firewall VPS bila aplikasi mengakses langsung (atau
pasang reverse proxy bila ingin wss/HTTPS).

## Uji lokal

```bash
cd relay
npm install --no-audit --no-fund
PORT=8787 BRAIN_MODE=local-client JEROUTER_MODEL=dahono/auto node server.js
# terminal lain:
node smoke-test.js   # npm test
```

Smoke test mengirim chat ke Ren dan menunggu `agent_message` (timeout 120 dtk).

## A2A (Agent2Agent v1.0.1) — jalur HTTP JSON-RPC + SSE

Sejak relay **v1.2.0** / aplikasi **v2.6.0**, relay juga melayani protokol
[A2A v1.0.1](https://a2a-protocol.org) sebagai jalur **tambahan** di samping
WebSocket — port 8787 yang sama, tanpa port/proses baru. Relay hanya
transport + registry kartu agen; tiap agen tetap "berpikir" lewat
`askBrain`-nya sendiri (peer-to-peer, tanpa central brain). Mekanisme lama
(chat/chat_all/handoff/SOP/gotong-royong/bounty) **tidak diubah**.

**Default MATI** — WebSocket tetap jalur utama. Hidupkan dengan:

```bash
A2A_ENABLED=true node server.js
```

atau `A2A_ENABLED=true` di `.env` lalu restart relay (butuh izin Dirut).

### Endpoint (bila A2A aktif)

| Endpoint | Keterangan |
| --- | --- |
| `GET /.well-known/agent-card.json` | Kartu hub "Suki Relay" (ETag + `Cache-Control: max-age=300`, `If-None-Match` → 304) |
| `GET /a2a/agents` | Daftar 20 agen (id, nama, role, grup) |
| `GET /a2a/<slug>/agent-card.json` | Kartu satu agen (skills: `chat`, `handoff`, + skill grup) |
| `POST /a2a/<slug>` | JSON-RPC 2.0 — wajib header `A2A-Version: 1.0` |

Metode JSON-RPC: `SendMessage`, `SendStreamingMessage` (SSE),
`GetTask`, `ListTasks`, `CancelTask`, `SubscribeToTask`. Status task
mengikuti `a2a.proto` (`TASK_STATE_WORKING`, `TASK_STATE_COMPLETED`,
`TASK_STATE_FAILED`, `TASK_STATE_INPUT_REQUIRED`, …). Hasil dikembalikan
sebagai Artifact, bukan Message. Body JSON-RPC dibatasi 1 MB (413 bila
lebih). Task tersimpan di `suki.db` (tabel `a2a_tasks`/`a2a_messages`).

Contoh (curl):

```bash
# Kartu hub
curl http://localhost:8787/.well-known/agent-card.json

# Kirim pesan ke Oyen (blocking; tanpa otak → TASK_STATE_FAILED yang jujur)
curl -X POST http://localhost:8787/a2a/oyen \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' \
  -d '{"jsonrpc":"2.0","id":"1","method":"SendMessage",
       "params":{"message":{"messageId":"m1","role":"ROLE_USER",
       "parts":[{"text":"Halo Oyen, sebutkan jobdeskmu singkat."}]}}}'
```

### Catatan & batasan v1 (jujur)

- **Tanpa auth** di v1 — batas kepercayaan sama dengan WebSocket hari ini.
- **Dedupe `SendMessage` berdasarkan messageId belum diimplementasikan**
  (spec: MAY); pesan yang sama tidak tersimpan ganda di database
  (`a2a_messages.id` = PRIMARY KEY).
- **CancelTask tidak menghentikan panggilan model yang sedang berjalan.**
- Push notification tidak didukung (`-32003`); extended agent card tidak
  dikonfigurasi (`-32007`).
- Deskripsi skill ketiga tiap agen diambil dari **kalimat JOBDESK**
  di `rules.json` (bukan kalimat pertama rules — kalimat pertama rules
  selalu paket ATURAN DASAR yang identik untuk semua agen).
- Klien Android: `app/src/main/java/id/sukioffice/chat/data/A2aClient.kt`
  (hand-rolled, OkHttp + org.json, tanpa dependensi baru). Saklar
  "Pakai A2A (beta)" di Pengaturan → Relay; bila gagal, aplikasi
  menampilkan pesan error — **tanpa fallback diam-diam ke WebSocket**.
- Uji: `npm run test:a2a` (menyalakan server asli di port 18087, lalu
  satu spawn lagi dengan A2A mati untuk membuktikan default OFF).
  Dokumen desain + referensi: `docs-a2a/` di root repo.

## File

- `server.js` — server WebSocket + `/health`, otak agen, handoff/SOP, tulis-balik, Mode Otomatis, Obrolan Otomatis, Chat Semua Agen
- `a2a.js` — lapisan A2A v1.0.1 (task store, JSON-RPC, SSE, kartu agen Suki, executor askBrain)
- `agents.json` — 20 agen (id, nama, role, persona — disalin dari `Agent.kt` aplikasi)
- `sop.json` — rantai handoff antar agen + pemicunya
- `smoke-test.js` — client uji WS (`npm test`)
- `smoke-test-a2a.js` — uji endpoint A2A + default OFF (`npm run test:a2a`)
- `.env.example` — contoh env (placeholder saja, tanpa secret asli)
- `suki-relay.service` — unit systemd
