# Desain A2A untuk Suki Chat — v2 (A2A v1.0.1)

> Status: DESAIN — ditulis 2026-12-12, diperbarui ke A2A v1.0.1 setelah riset
> (`docs-a2a/references.md` 19 referensi, `docs-a2a/spec-notes.md`).
> Acuan normatif: **A2A v1.0.1** (rilis 2026-05-28; v1.0.0 2026-03-12),
> dokumen normatif tunggal `a2a.proto` (a2aproject/A2A). Google meluncurkan A2A
> April 2025, donasi ke Linux Foundation 23 Juni 2025, hosted di Agentic AI
> Foundation sejak 2026-08-17.
> ⚠️ JANGAN pakai tutorial v0.2/v0.3: method `message/send`, state lowercase,
> `TextPart`/`FilePart`/`DataPart`, `/.well-known/agent.json` sudah usang di v1.0.
>
> Lokasi dokumen ini: `~/workspace/a2a-research/` — DI LUAR repo, karena repo
> `~/workspace/suki-chat-sync` gagal pemeriksaan risiko eksekusi dan tidak boleh
> disentuh sampai user memberi izin eksplisit (lihat §12).

## 1. Konteks & prinsip

- Suki Relay hari ini: Node.js, WebSocket port 8787, 20 agen, otak Dahono/auto
  (`JEROUTER_BASE_URL=https://gateway.dahono.com`, tanpa `/v1`, model `dahono/auto`).
  Mekanisme antar-agen yang sudah ada: `chat`, `chat_all`, `handoff`, SOP chains,
  gotong-royong (max 3 helper), bounty panel, obrolan otomatis (ronde 90 menit),
  mode otomatis (sapuan backlog 30 menit). Papan MCP tetap catatan resmi asinkron.
- Prinsip mengikat (keputusan user): **peer-to-peer, TANPA central brain**.
  A2A adalah protokol antar-agen, jadi cocok: relay hanya menjadi hub transport +
  registry kartu agen; tiap agen tetap "berpikir" lewat panggilan modelnya sendiri
  (`askBrain` → Dahono). Tidak ada agen koordinator pusat.
- Yang TIDAK berubah: semua mekanisme WebSocket di atas tetap jalan. A2A adalah
  jalur **tambahan** (HTTP JSON-RPC + SSE) di samping WebSocket, bukan pengganti.
  A2A berjalan di atas HTTP, BUKAN WebSocket (penegasan spec §9).
- Yang TIDAK boleh berubah: default Dahono/auto, 20 agen incl. oyen, port 8787
  (TIDAK ada port baru), tidak ada secret di kode/log.
- Target spec: **v1.0.1, binding JSON-RPC saja di v1** (gRPC dan REST menyusul bila
  perlu). Klien WAJIB mengirim header `A2A-Version: 1.0` di tiap request.

## 2. Arsitektur

```
Aplikasi Android (a2a-java client, OkHttp)      Klien A2A lain (Python a2a-sdk, dsb.)
        │  HTTP JSON-RPC 2.0 + SSE, port 8787              │
        ▼                                                  ▼
┌──────────────────────────────────────────────────────────────────┐
│ Suki Relay (Node.js, server.js) — SATU proses, SATU port 8787    │
│  ┌──────────────────────┐   ┌──────────────────────────────────┐ │
│  │ WebSocket (lama)     │   │ A2A HTTP (BARU, relay/a2a.js)    │ │
│  │ hello/chat/chat_all/ │   │ GET /.well-known/agent-card.json │ │
│  │ handoff/auto_chat/   │   │ GET /a2a/<slug>/agent-card.json  │ │
│  │ ping/history/pin/    │   │ GET /a2a/agents (discovery)      │ │
│  │ backup               │   │ POST /a2a/<slug> (JSON-RPC)      │ │
│  └──────────┬───────────┘   └──────────────┬───────────────────┘ │
│             ▼                              ▼                     │
│  ┌────────────────────────────────────────────────────────────┐  │
│  │ Lapisan bersama (TIDAK berubah): askBrain, systemPrompt,   │  │
│  │ storeChat, reportActivity (lapor_aktivitas ke papan MCP),  │  │
│  │ SOP, gotong-royong, bounty — dipakai WS dan A2A bersama.   │  │
│  └────────────────────────────────────────────────────────────┘  │
│  ┌────────────────────────────────────────────────────────────┐  │
│  │ db.js: chat_history/pins/agent_rules/tasks (lama) +        │  │
│  │ a2a_tasks + a2a_messages (BARU, CREATE TABLE IF NOT EXISTS) │  │
│  └────────────────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────────────────┘
```

- Satu server HTTP (`http.createServer`) sudah ada di `server.js`; handler-nya
  hari ini hanya melayani `GET /health` dan 404. Endpoint A2A ditambahkan di
  handler yang sama, SEBELUM cabang 404 — **tanpa port baru, tanpa proses baru**.
- `WebSocket.Server({ server })` tidak terganggu: upgrade WS tetap ditangani `ws`,
  request HTTP biasa ditangani handler di atas.
- Modul baru `relay/a2a.js` (pure, tanpa dependensi baru — gaya relay): builder
  agent card, dispatcher JSON-RPC, state machine task, validasi input.
  `server.js` hanya memanggilnya. Prototipe standalone modul ini
  (`a2a-research/prototype/a2a-core.js`, ditulis agy) adalah basisnya — saat
  integrasi, ganti executor mock dengan `askBrain` dan store in-memory dengan
  `db.js`.
- Dependensi v1: NOL tambahan di relay. Android: `a2a-java-sdk-client` +
  `a2a-java-sdk-http-client-android` (org.a2aproject.sdk, 1.3.2.Final — kunci
  versi saat implementasi; 1.5.1.Final sudah terlihat di Maven Central) atau
  ADK Kotlin `google-adk-kotlin-a2a:2.0.0`. Klien Kotlin MENOLAK card 0.3 —
  card relay HARUS 1.0.
- Alternatif yang dipertimbangkan dan DITOLAK untuk v1: `@a2a-js/sdk` di relay —
  SDK resmi dan terawat, tapi butuh `npm install` + Express sebagai peer dep
  (relay hari ini tanpa Express); hand-rolled `a2a.js` menjaga footprint VPS
  (1 vCPU/2 GB) tetap minimal dan mengikuti gaya kode relay. Bila SDK resmi
  diinginkan belakangan, `a2a.js` diganti tanpa mengubah endpoint.

## 3. Endpoint & method A2A v1.0.1

| Endpoint | Keterangan |
|---|---|
| `GET /.well-known/agent-card.json` | Agent Card relay (hub). |
| `GET /a2a/<slug>/agent-card.json` | Agent Card satu agen (satu card per agen — rekomendasi riset; pola Performance Hub). 404 bila slug tidak dikenal. |
| `GET /a2a/agents` | Tambahan non-spec, discovery di aplikasi: daftar ringkas 20 agen + URL card masing-masing. |
| `POST /a2a/<slug>` | JSON-RPC 2.0 untuk agen `<slug>` sebagai remote agent. Body max 1 MB, `Content-Type: application/json`, header wajib `A2A-Version: 1.0`. |

Method JSON-RPC v1.0 (PascalCase — nama lama v0.3 DITOLAK server v1.0 dengan -32601):

| Method | Perilaku di relay |
|---|---|
| `SendMessage` | Terima `Message` (role `ROLE_USER`, parts ≥1). Buat task (state `TASK_STATE_SUBMITTED` → `TASK_STATE_WORKING`), panggil `askBrain(agenTujuan, teks)` — SAMA seperti `handleChat`/`handleHandoff` — simpan ke `chat_history` + `a2a_tasks`/`a2a_messages`, tulis `lapor_aktivitas` ke papan MCP bila token ada. **Blocking default**: tunggu sampai task terminal/interrupted, kembalikan `result.task` dengan `artifacts[0]` berisi balasan (hasil kerja WAJIB Artifact, bukan Message). Dengan `configuration.returnImmediately: true`, kembalikan segera task `WORKING`; klien polling `GetTask`. Bila agen menjawab dengan tanda mentok (kata kunci `STUCK_KEYWORDS` yang sama dengan gotong-royong) → state `TASK_STATE_INPUT_REQUIRED` + `status.message` berisi pertanyaan agen. Gotong-royong TIDAK dipicu otomatis di jalur A2A v1 (pengirim yang memutuskan langkah berikut; gotong-royong tetap tersedia lewat WS). `SendMessage` MAY idempotent — dedupe berdasarkan `messageId` (simpan di `a2a_messages`). |
| `SendStreamingMessage` | Syarat `capabilities.streaming == true`. Respons `200`, `Content-Type: text/event-stream`; tiap baris `data:` berisi SATU response JSON-RPC lengkap yang `result`-nya StreamResponse. Pola: snapshot Task (`WORKING`) → `TaskArtifactUpdateEvent` per potongan `onChunk` dari `askBrain` (dipetakan dari `agent_message_chunk` yang sudah ada; `append: true`, `lastChunk` pada potongan terakhir) → `TaskStatusUpdateEvent` (`COMPLETED`/`INPUT_REQUIRED`) → tutup stream. TIDAK ada flag `final` — penutupan stream menandai akhir. |
| `GetTask` | Params `{id ✅, historyLength?}` → Task lengkap. Tidak dikenal → `TaskNotFoundError` (-32001). |
| `ListTasks` | Baru di 1.0. Params `{contextId?, status?, pageSize? (≤100, default 50), pageToken?, historyLength?, statusTimestampAfter?, includeArtifacts?}` → `{tasks, nextPageToken, pageSize, totalSize}`. Artifact WAJIB dihilangkan kecuali `includeArtifacts == true`; urut status timestamp terbaru dulu; `nextPageToken` selalu ada (string kosong di halaman terakhir). |
| `CancelTask` | Params `{id ✅}` → Task yang diperbarui (`TASK_STATE_CANCELED`). Idempotent; task terminal lain → `TaskNotCancelableError` (-32002). Pembatalan TIDAK menghentikan panggilan model yang sedang berjalan (keterbatasan v1 — didokumentasikan). |
| `SubscribeToTask` | Params `{id ✅}` → stream SSE; **event pertama WAJIB snapshot Task saat ini** (mencegah race get/subscribe). Task terminal → `UnsupportedOperationError` (-32004). |
| Push-config CRUD (`CreateTaskPushNotificationConfig`, `GetTaskPushNotificationConfig`, `ListTaskPushNotificationConfigs`, `DeleteTaskPushNotificationConfig`) | TIDAK di v1 (`capabilities.pushNotifications: false`) → `PushNotificationNotSupportedError` (-32003). Alasan: webhook butuh URL publik; Android tidak punya — pola realistis adalah polling `GetTask`/SSE saat aplikasi terbuka (FCM di luar A2A, fase 2). |
| `GetExtendedAgentCard` | TIDAK di v1 (`capabilities.extendedAgentCard: false`) → `ExtendedAgentCardNotConfiguredError` (-32007). |

- Error JSON-RPC: standar -32700 (parse), -32600 (invalid request), -32601
  (method not found), -32602 (invalid params), -32603 (internal); A2A -32001
  `TaskNotFoundError`, -32002 `TaskNotCancelableError`, -32003
  `PushNotificationNotSupportedError`, -32004 `UnsupportedOperationError`,
  -32005 `ContentTypeNotSupportedError`, -32006 `InvalidAgentResponseError`,
  -32007 `ExtendedAgentCardNotConfiguredError`, -32008
  `ExtensionSupportRequiredError`, -32009 `VersionNotSupportedError`.
  Detail error di `error.data` sebagai objek dengan key `@type`.
- Header `A2A-Version` kosong atau ≠ `1.0` → `VersionNotSupportedError` (-32009).
  (Klien 0.3 yang mengosongkan header dianggap 0.3 oleh spec — server v1 kami
  menolaknya secara eksplisit dan jujur.)
- Keamanan v1: TIDAK ada auth (batas kepercayaan sama dengan WebSocket hari ini
  — relay hanya mendengar di VPS). Card tidak mendeklarasikan `securitySchemes`.
  Follow-up (butuh izin Dirut karena mengubah akses): `apiKeySecurityScheme`
  header `X-A2A-Key` (satu token bersama di `.env` + Secure Vault) atau
  `httpAuthSecurityScheme` Bearer. Produksi WAJIB HTTPS bila endpoint terekspos
  ke internet.

## 4. Agent Card per agen (v1.0.1)

Dibangun OTOMATIS dari `agents.json` (+ `rules.json` untuk skill), tanpa file
baru per agen. Contoh (Oyen):

```json
{
  "name": "Oyen",
  "description": "Spesialis Video, Desain & Editing — Spesialis video, desain, dan editing yang teliti pada konsistensi karakter dan ritme gambar; mengubah ide menjadi video jadi, dari naskah sampai render akhir.",
  "version": "1.2.0",
  "supportedInterfaces": [
    { "url": "http://<relay-host>:8787/a2a/oyen", "protocolBinding": "JSONRPC", "protocolVersion": "1.0" }
  ],
  "capabilities": { "streaming": true, "pushNotifications": false, "extendedAgentCard": false },
  "defaultInputModes": ["text/plain"],
  "defaultOutputModes": ["text/plain"],
  "skills": [
    { "id": "chat", "name": "Chat", "description": "Menjawab chat sebagai Oyen (Konten).", "tags": ["chat", "konten"] },
    { "id": "handoff", "name": "Terima tugas", "description": "Menerima serah terima tugas dari agen lain.", "tags": ["handoff"] }
  ]
}
```

- Field wajib card: `name`, `description`, `supportedInterfaces` (terurut, entri
  pertama = preferred), `version`, `capabilities`, `defaultInputModes`,
  `defaultOutputModes`, `skills` (tiap skill wajib `id`, `name`, `description`,
  `tags`). Opsional: `provider`, `documentationUrl`, `securitySchemes`,
  `securityRequirements`, `signatures` (JWS), `iconUrl`.
- `skills` dasar (chat + handoff) untuk semua agen; skill ketiga diturunkan dari
  grup: Pimpinan → `keputusan`, Desain → `desain`, Operasional → `koordinasi`,
  Konten → `konten`. Deskripsi skill ketiga = satu kalimat pertama `rules.json`
  agen itu (dipotong 200 karakter) bila ada, bila tidak ada pakai role.
- `url` memakai host dari header `Host` request (tanpa hardcode IP VPS di kode).
  Card hub di `/.well-known/agent-card.json`: name `Suki Relay`,
  `supportedInterfaces[0].url` = `{base}/a2a`, skills = meta-skill hub
  (`chat_all`, `handoff`, `discovery`).
- Card SHOULD dikirim dengan `Cache-Control: max-age` + `ETag` (v1: ETag dari
  hash konten; revalidasi `If-None-Match` — implementasi sederhana di v1).
- JANGAN pakai field 0.3 (`url` top-level, `preferredTransport`,
  `additionalInterfaces`, `"security"`) — klien Kotlin 1.0 menolak card 0.3
  (`AgentCardResolutionError`).

## 5. Objek data (v1.0.1 — ringkas, detail di spec-notes.md)

- **Task**: `id` ✅ (dibuat SERVER — klien TIDAK boleh membuat ID task),
  `contextId`, `status` ✅ `{state, message?, timestamp}` (timestamp ISO 8601
  UTC akhiran `Z`; satu-satunya penanda waktu — tidak ada `createdAt`/
  `updatedAt`), `artifacts[]` (`artifactId` ✅, `parts` ✅ ≥1; opsional `name`,
  `description`), `history[]` (Message[]), `metadata`.
  Lifecycle (8 state, SCREAMING_SNAKE_CASE): `TASK_STATE_SUBMITTED` →
  `TASK_STATE_WORKING` → terminal (`TASK_STATE_COMPLETED` /
  `TASK_STATE_FAILED` / `TASK_STATE_CANCELED` / `TASK_STATE_REJECTED`),
  dengan loop interrupted `TASK_STATE_INPUT_REQUIRED` /
  `TASK_STATE_AUTH_REQUIRED` (lanjut via `SendMessage` dengan `taskId` sama).
  **Task terminal TIDAK bisa restart dan TIDAK menerima message lagi** —
  `SendMessage` ke task terminal → `UnsupportedOperationError` (-32004).
- **Message**: `messageId` ✅ (dibuat pengirim, UUID), `role` ✅
  (`ROLE_USER` klien→server, `ROLE_AGENT` server→klien), `parts` ✅ (≥1),
  `contextId`, `taskId` (bila ada HARUS merujuk task yang ada, kalau tidak →
  `TaskNotFoundError`; `contextId` tidak cocok dengan task-nya MUST ditolak),
  `metadata`, `extensions`, `referenceTaskIds`. `contextId` MAY dibuat server
  bila klien tidak mengirimnya (lalu server MUST mengembalikannya).
- **Part** (TANPA discriminator `kind`): TEPAT SATU dari `text` | `raw` (base64)
  | `url` | `data` (JSON apa pun); opsional `metadata`, `filename`, `mediaType`.
- **Streaming events**: `TaskStatusUpdateEvent` (`taskId`, `contextId`, `status`;
  tanpa flag `final`) dan `TaskArtifactUpdateEvent` (`taskId`, `contextId`,
  `artifact`, `append`, `lastChunk`).
- Serialisasi JSON: field camelCase, enum nama proto, field tak dikenal SHOULD
  diabaikan, field REQUIRED harus ada dan array required minimal 1 elemen.

## 6. Alur message/task antar agen (contoh nyata)

**Serah terima oyen → Yoga lewat A2A** (pengirim: aplikasi atau agen lain):

1. Pengirim `GET /a2a/yoga/agent-card.json` → dapat card + interface
   (`POST {base}/a2a/yoga`, `A2A-Version: 1.0`).
2. Pengirim `POST {base}/a2a/yoga` body JSON-RPC:
   `{"jsonrpc":"2.0","id":"req-1","method":"SendMessage","params":{"message":{"messageId":"m-1","role":"ROLE_USER","contextId":"ctx-hakim-mina-12","parts":[{"text":"Yoga, tolong potong klip adegan 5 HAKIM & MINA yang baru, 10 detik, 9:16."}]}}}`
3. Relay: validasi → buat task (server-generated id, `TASK_STATE_SUBMITTED`) →
   `TASK_STATE_WORKING` → `askBrain(yoga, brief)` (system prompt = persona Yoga
   + tugas papan + rules Yoga) → simpan chat + task → `TASK_STATE_COMPLETED`,
   `artifacts[0]` berisi balasan Yoga. `result` berisi TEPAT SATU dari
   `task` ATAU `message`.
4. Pengirim `POST {base}/a2a/yoga` `GetTask` `{"id":"...","params":{"id":"<task>"}}`
   untuk memeriksa status belakangan; atau `SendStreamingMessage` untuk jawaban live.
5. Bila Yoga mentok → task `TASK_STATE_INPUT_REQUIRED` + `status.message` berisi
   pertanyaan Yoga; pengirim membalas dengan `SendMessage` baru memakai `taskId`
   yang sama (dan `contextId` yang sama).

**Catatan pemetaan:** `handoff` WS yang sudah ada TETAP jalan dan TIDAK diubah.
A2A `SendMessage` adalah jalur kedua yang memakai `askBrain` yang sama —
bukan duplikasi logika otak, hanya transport + state task yang berbeda.

## 7. Skema database (db.js — tabel BARU)

```sql
CREATE TABLE IF NOT EXISTS a2a_tasks (
  id TEXT PRIMARY KEY,
  context_id TEXT NOT NULL DEFAULT '',
  from_agent TEXT NOT NULL DEFAULT '',
  to_agent TEXT NOT NULL DEFAULT '',
  state TEXT NOT NULL DEFAULT 'TASK_STATE_SUBMITTED',
  input_text TEXT NOT NULL DEFAULT '',
  result_text TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS a2a_messages (
  id TEXT PRIMARY KEY,
  task_id TEXT NOT NULL DEFAULT '',
  context_id TEXT NOT NULL DEFAULT '',
  role TEXT NOT NULL DEFAULT 'user',
  agent_id TEXT NOT NULL DEFAULT '',
  text TEXT NOT NULL DEFAULT '',
  time INTEGER NOT NULL
);
```

- Semua fungsi baru di `db.js` mengikuti pola yang sudah ada: no-op bila
  `db` mati, `persist()` tiap tulis, `CREATE TABLE IF NOT EXISTS` di `init()`.
- Prune: hapus task terminal berumur >30 hari saat start (sekali jalan, seperti
  prune `chat_history` 2000 baris yang sudah ada).
- Catatan: `status.timestamp` A2A (ISO string) dihitung dari `updated_at`
  saat serialisasi Task; `created_at`/`updated_at` internal tidak diekspos.

## 8. Aplikasi Android (integrasi minimal)

- Pakai SDK resmi: `a2a-java-sdk-client` + `a2a-java-sdk-http-client-android`
  (org.a2aproject.sdk, 1.3.2.Final; kunci versi saat implementasi, 1.5.1.Final
  sudah terlihat di Maven Central). Alternatif: ADK Kotlin
  `com.google.adk:google-adk-kotlin-a2a:2.0.0` + client di atas (`A2AAgent`
  suspending factory fetch card lalu mendelegasikan tugas). ADK Kotlin hanya
  bisa consume A2A, bukan serve — itu cocok karena Suki Chat memang hanya client.
  Opsi hand-rolled `A2aClient.kt` (OkHttp + org.json, tanpa dep baru) tetap
  dicatat sebagai cadangan bila SDK resmi bermasalah di Gradle — putuskan saat
  implementasi, JANGAN dua-duanya.
- `ChatRepository.kt`: tambah jalur kirim via A2A — bila toggle A2A hidup,
  `sendChat` memanggil client A2A dan memetakan balasan Task → `RelayMessage`
  yang sama, supaya `ChatScreen` tidak berubah. Default toggle: MATI (WS tetap
  jalur utama). Polling `GetTask`/SSE dipakai saat aplikasi terbuka; push
  webhook TIDAK dipakai (Android tak punya URL publik).
- `ui/RelaySettings.kt`: toggle "Pakai A2A (beta)" + tampilkan URL card agen
  terpilih (read-only) + status task terakhir. `AgentStore.kt`: tambah key
  `a2a_enabled` (boolean, default false).
- TIDAK mengubah: `RelayClient.kt` (WS), `JerouterClient.kt`, `McpBoardClient.kt`,
  `Agent.kt`/`AgentRegistry`, `ChatScreen.kt` (kecuali badge "A2A" opsional).
- Versi: app `2.5.0 (code 8)` → **`2.6.0 (code 9)`**, relay `1.1.0` → **`1.2.0`**
  (di `package.json`, `server.js` const `VERSION`, `relay/README.md`).

## 9. Rencana file yang diubah (implementasi, SETELAH izin user)

| File | Perubahan |
|---|---|
| `relay/a2a.js` | BARU — card builder, dispatcher JSON-RPC v1.0.1, state machine, validasi. Basis: `a2a-research/prototype/a2a-core.js` (ditulis agy) + wiring `askBrain`/`db.js`. |
| `relay/server.js` | Tambah route HTTP A2A di handler yang sudah ada (sebelum 404); panggil `a2a.js`; bump `VERSION` ke `1.2.0`. JANGAN ubah handler WS. |
| `relay/db.js` | Tambah tabel + helper `a2a_tasks`/`a2a_messages`. |
| `relay/package.json` | version `1.2.0`. |
| `relay/smoke-test-a2a.js` | BARU — smoke test HTTP A2A tanpa otak (lihat §10). |
| `relay/README.md`, `README.md` | Dokumentasi endpoint A2A + contoh curl. |
| `app/.../data/A2aClient.kt` ATAU SDK resmi | Client A2A (lihat §8). |
| `app/.../data/AgentStore.kt` | Key `a2a_enabled`. |
| `app/.../data/ChatRepository.kt` | Jalur kirim via A2A bila toggle hidup. |
| `app/.../ui/RelaySettings.kt` | Toggle + info card. |
| `app/build.gradle.kts` | versionCode 9, versionName `2.6.0`, dep SDK A2A bila memakai SDK resmi. |
| `docs-a2a/` (di repo, saat implementasi) | Pindahkan `references.md` + `spec-notes.md` + desain ini ke repo. |

Branch baru: **`a2a-protocol`** dari `sync-dahono-oyen-v2.5.0` (commit `4bd74f8`).

## 10. Rencana verifikasi (setelah implementasi, TANPA sentuh VPS live)

1. `node --check relay/server.js relay/a2a.js relay/db.js` — wajib lolos.
2. Validasi JSON: `agents.json`, `rules.json`, `sop.json` (parse + hitung 20 agen).
3. `node relay/smoke-test-a2a.js` dengan relay jalan lokal (`PORT=18087`, tanpa
   key): GET card hub + card per agen (20/20, field wajib v1.0.1 lengkap),
   `SendMessage` tanpa header `A2A-Version` → -32009, method v0.3
   (`message/send`) → -32601, `GetTask` id tak dikenal → -32001, body bukan
   JSON → -32700, `CancelTask` pada task terminal → -32002, GET `/health`
   tetap 200, WS `hello` tetap dijawab. (Smoke test TIDAK memanggil otak —
   `SendMessage` penuh belum teruji di tahap ini; dicatat jujur.)
4. `node relay/smoke-test.js` yang lama tetap jalan (WS tidak rusak) — butuh
   otak; bila tidak ada key, catat sebagai "belum teruji" bukan "lolos".
5. `node --check` tidak bisa memeriksa Kotlin — untuk Android: andalkan CI
   GitHub Actions (build APK tiap push ke `main`) SETELAH push/merge disetujui.
6. Full `SendMessage` end-to-end (otak Dahono) HANYA diuji setelah deploy ke
   VPS + restart relay (butuh izin Dirut) — dicatat sebagai langkah tersisa.
7. Bila tersedia: validasi tambahan dengan `a2a-inspector` / `a2a-tck` terhadap
   server A2A sebelum diklaim "A2A-compliant".

## 11. Rencana eksekusi dengan agy (setelah izin user)

Sudah berjalan SEBELUM izin (diizinkan karena tidak menyentuh repo):
prototipe standalone `a2a-core.js` + `test-a2a-core.js` ditulis agy di
`/root/a2a-prototype` (VPS, direktori baru — BUKAN `/opt/suki-relay`),
disalin kembali ke `a2a-research/prototype/`, dicek `node --check` + test di VM ini.

Setelah izin user, lanjutkan dengan agy (satu tugas fokus per panggilan
`agy -p`, jaga kuota mingguan — 100% per 2026-12-12, reset 2026-12-19):
1. Salin repo ke VPS: `scp` clone ke `/root/suki-chat-a2a` (bukan
   `/opt/suki-relay` — JANGAN sentuh live).
2. (a) `relay/a2a.js`: adaptasi prototipe → wiring `askBrain` + `db.js` +
   card dari `agents.json`/`rules.json`. (b) wiring `server.js` + `db.js`.
   (c) `smoke-test-a2a.js`. (d) Client Android (§8) + wiring
   `ChatRepository`/`RelaySettings`/`AgentStore`. (e) perbaikan dari hasil
   `node --check` bila ada.
3. Salin hasil kembali ke clone lokal `~/workspace/suki-chat-sync`,
   branch `a2a-protocol`, commit. Verifikasi §10 di VM ini. Laporkan.
4. Estimasi kuota: ±5 panggilan `agy -p` (Hydrogen) untuk integrasi.

## 12. Langkah tersisa (butuh persetujuan user / Dirut)

1. **User (BLOKIR SAAT INI)**: repo `~/workspace/suki-chat-sync` gagal
   pemeriksaan risiko eksekusi saat `exec` (git status/log/ls) 2026-12-12.
   Isi repo TIDAK boleh diproses (git, edit, build, test, salin ke VPS,
   `node --check`, agy di atasnya) sampai user ditanya dengan kata-kata
   sederhana apakah tetap lanjut meski ada risiko itu, dan user menyetujui.
   Sampai saat itu, yang sudah selesai: riset (19 referensi), desain ini,
   prototipe standalone agy (di luar repo). Yang BELUM: branch `a2a-protocol`,
   implementasi di repo, verifikasi di repo.
2. **User**: push branch `a2a-protocol` → PR/merge ke `main` (CI build APK +
   auto-release `debug-<run_number>`).
3. **User**: unduh APK, uji di HP: toggle A2A, kirim via A2A, cek card 20 agen.
4. **Dirut**: deploy file relay (`server.js`, `a2a.js`, `db.js`, `package.json`)
   ke `/opt/suki-relay` + `systemctl restart suki-relay` (restart butuh izin
   Dirut sesuai lamaran). `.env` live TIDAK berubah (Dahono sudah benar).
5. **Setelah deploy**: uji `SendMessage` end-to-end + `GetTask` terhadap
   relay live; verifikasi obrolan otomatis tetap jalan (ronde 90 menit).
   Opsional: uji dengan `a2a-inspector`/`a2a-tck`.

## 13. Risiko & batasan yang dicatat jujur

- `CancelTask` tidak menghentikan panggilan model yang sedang berjalan (v1).
- Tanpa auth di v1 — sama seperti WS hari ini; siapa pun yang bisa mencapai
  port 8787 bisa memanggil A2A. (Follow-up auth butuh izin Dirut.)
- Streaming SSE A2A bergantung pada streaming Dahono; bila Dahono tidak
  streaming, jatuh ke non-stream (pola yang sama dengan `askBrain`).
- `SendMessage` memakan kuota Dahono seperti chat biasa (±1 panggilan per
  pesan; `chat_all` via A2A = 20 panggilan — sarankan tetap pakai WS untuk itu).
- Spec A2A masih berkembang — desain ini mengunci pada v1.0.1 (dicatat di
  `spec-notes.md`); bila spec berubah, sesuaikan `a2a.js` saja.
- Catatan kepatuhan riset: subagen riset sempat membuat folder KOSONG
  `~/workspace/suki-chat-sync/docs-a2a` (mkdir + ls) SEBELUM instruksi
  pengalihan lokasi tiba; folder kosong itu masih ada di repo dan tidak dihapus
  (instruksi melarang menyentuh repo sama sekali). Hapus folder kosong itu
  hanya bila user menyetujui (atau biarkan — kosong, tidak berpengaruh).
