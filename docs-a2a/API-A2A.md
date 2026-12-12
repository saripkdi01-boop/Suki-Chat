# API A2A Suki Relay — Referensi (v1.0.1, rilis 2.7.0)

> Dokumen ini ditulis 2026-12-12 dari `docs-a2a/spec-notes.md` (A2A v1.0.1),
> diperbarui untuk rilis final 2.7.0 (relay 1.3.0).
> Ini dokumentasi API untuk implementasi di `relay/a2a.js` — endpointnya
> hidup bila `A2A_ENABLED=true` (default MATI). Base URL contoh:
> `http://<vps>:8787`.

## Aturan umum

- Transport: HTTP JSON-RPC 2.0 (`Content-Type: application/json`) + SSE.
- Header wajib tiap request: `A2A-Version: 1.0`. Kosong atau ≠ `1.0` →
  `VersionNotSupportedError` (-32009).
- Serialisasi: field camelCase, enum nama proto (`TASK_STATE_COMPLETED`,
  `ROLE_USER`), timestamp ISO 8601 UTC akhiran `Z`.
- `result` `SendMessage` berisi TEPAT SATU dari `task` ATAU `message`.
- ID task selalu dibuat server (`crypto.randomUUID`).
- Bila `A2A_API_KEY` diatur di relay, tiap POST `/a2a/<slug>` wajib membawa
  header `X-A2A-Key` yang cocok (constant-time). Tanpa key atau key salah →
  HTTP 401. Card mendeklarasikan skemanya di `securitySchemes`
  (`apiKeySecurityScheme`, location `header`, name `X-A2A-Key`) — klien
  membaca nama header dari card. Bila key tidak diatur, auth MATI
  (kompatibel v1 / WebSocket hari ini). Key TIDAK PERNAH ditulis ke log.
- Rate limit: 60 request POST A2A per menit per IP (env
  `A2A_RATE_LIMIT_PER_MINUTE`). Lebih → HTTP 429 + header `Retry-After`.
- `Content-Type` request POST wajib `application/json` bila ada; bila tidak →
  HTTP 415 + `ContentTypeNotSupportedError` (-32005).
- Error internal server tidak membocorkan path/stack ke client (pesan
  generik `Internal error`; detail hanya di log server).

## Discovery

| Method | Path | Hasil |
|---|---|---|
| GET | `/.well-known/agent-card.json` | Agent Card relay (hub). |
| GET | `/a2a/<slug>/agent-card.json` | Agent Card satu agen. 404 bila slug tak dikenal. |
| GET | `/a2a/agents` | Daftar ringkas 20 agen + URL card (tambahan non-spec). |
| GET | `/health` | Status relay (sudah ada). |

## Agent Card (v1.0.1) — field wajib

`name`, `description`, `supportedInterfaces` (terurut, pertama = preferred;
tiap entri `url` + `protocolBinding` (`JSONRPC`) + `protocolVersion` (`"1.0"`)
+ `tenant` opsional), `version`, `capabilities` (`streaming`,
`pushNotifications`, `extendedAgentCard`, `extensions`), `defaultInputModes`
(`["text/plain"]`), `defaultOutputModes` (`["text/plain"]`), `skills[]`
(tiap skill wajib `id`, `name`, `description`, `tags`).
Opsional: `provider`, `documentationUrl`, `securitySchemes`,
`securityRequirements`, `signatures`, `iconUrl`.

`capabilities.pushNotifications` = `true` hanya bila `A2A_PUSH_ENABLED=true`;
`capabilities.extendedAgentCard` = `true` hanya bila
`A2A_EXTENDED_CARD_ENABLED=true`.

## Operasi JSON-RPC — `POST /a2a/<slug>`

| Method | Params utama | Hasil |
|---|---|---|
| `SendMessage` | `message` (`messageId`, `role: ROLE_USER`, `parts: [{text}]`), `configuration?` (`returnImmediately`, `historyLength`, `acceptedOutputModes`) | `result.task` (blocking sampai terminal/interrupted, atau sampai timeout `A2A_SEND_TIMEOUT_MS` default 120 detik → kembalikan task apa adanya, biasanya `WORKING`) atau `result.message`. `returnImmediately: true` → kembalikan task `WORKING` segera. |
| `SendStreamingMessage` | sama | SSE `text/event-stream`: snapshot Task → `TaskArtifactUpdateEvent` (append/lastChunk) → `TaskStatusUpdateEvent` terminal → tutup. Tiap frame membawa `id: <seq>`; keep-alive `: ping` tiap 30 detik. |
| `GetTask` | `id`, `historyLength?` | Task lengkap. Tak dikenal → -32001. |
| `ListTasks` | `contextId?`, `status?`, `pageSize?` (≤100, default 50), `pageToken?`, `historyLength?`, `statusTimestampAfter?`, `includeArtifacts?` | `{tasks, nextPageToken, pageSize, totalSize}`. Artifact dihilangkan kecuali `includeArtifacts: true`. |
| `CancelTask` | `id` | Task `TASK_STATE_CANCELED`. Task terminal lain → -32002. Membatalkan emisi event; panggilan model yang sedang berjalan TIDAK bisa di-abort (lihat Batasan). |
| `SubscribeToTask` | `id` | SSE; event pertama WAJIB snapshot Task. Task terminal → -32004. Header `Last-Event-ID: <seq>` me-replay event dengan seq lebih besar (buffer 50 event terakhir per task). |
| `CreateTaskPushNotificationConfig` | `taskId`, `config` (`url`, `authentication?`) | Config tersimpan `{id, url, ...}`. Hanya bila `A2A_PUSH_ENABLED=true`; bila tidak → -32003. |
| `GetTaskPushNotificationConfig` | `taskId`, `id?` | Satu config (atau pertama bila `id` kosong). Tidak ada → -32001. |
| `ListTaskPushNotificationConfigs` | `taskId` | `{configs: [...]}`. |
| `DeleteTaskPushNotificationConfig` | `taskId`, `id` | `{deleted: true, id}`. Tidak ada → -32001. |
| `GetExtendedAgentCard` | — | Agent Card + skill tambahan (rate limit, push). Hanya bila `A2A_EXTENDED_CARD_ENABLED=true`; bila tidak → -32007. |

## Dedupe SendMessage

Kirim ulang `messageId` yang sama → kembalikan task yang sama (bukan
duplikat). Berlaku seumur proses relay (in-memory). Lintas restart, bila
`messageId` tercatat di database (`a2a_messages`) tetapi task sudah tidak
ada di memori, server mengembalikan ringkasan tersimpan (id, contextId,
state, hasil) dengan `taskId` yang sama.

## SSE resume / reconnect

- Tiap event SSE punya nomor urut monotonik per task (`id: <seq>`).
- Klien yang putus menyambung ulang via `SubscribeToTask` dengan header
  `Last-Event-ID: <seq-terakhir-diterima>`; server mengirim snapshot task
  lalu me-replay event dengan seq lebih besar (buffer 50 event terakhir).
- Klien Kotlin (`A2aClient.kt`): reconnect otomatis maksimal 3 kali dengan
  backoff eksponensial dari nilai `retry:` server (default 1 detik, maks
  30 detik); 401 → fetch ulang card sekali lalu ulangi request sekali.
  Tetap hand-rolled (tanpa dependensi SDK a2a-java baru) — keputusan sadar
  agar APK tetap ringan.

## Timeout

- `A2A_SEND_TIMEOUT_MS` (default 120000): `SendMessage` blocking kembali
  dengan task apa adanya (`WORKING`) agar klien bisa polling/subscribe.
- `A2A_EXECUTOR_TIMEOUT_MS` (default 180000): executor yang tidak selesai
  → task `FAILED` dengan pesan `Executor timeout (<ms> ms)`.
- SSE keep-alive `: ping` tiap `A2A_SSE_KEEPALIVE_MS` (default 30000 ms).

## Push notification

Aktif hanya bila `A2A_PUSH_ENABLED=true` (default MATI). Webhook POST
mengirim objek Task lengkap (`Content-Type: application/json`, header
`A2A-Notification: task-status-update`) saat task mencapai state terminal
atau interrupted — sekali per (taskId, state), at-least-once dengan satu
retry setelah 2 detik. Header auth diambil dari
`config.authentication`: bentuk spec `{schemes: [{scheme: 'bearer'|'basic'|'api-key', credentials}]}`,
atau bentuk ringkas `{header, value}`.

SSRF guard: URL webhook wajib http/https dan TIDAK boleh menunjuk alamat
privat/loopback/link-local (dicek lewat literal IP + DNS resolve). Env
`A2A_ALLOW_PRIVATE_WEBHOOKS=true` HANYA untuk pengujian lokal.

## Task lifecycle (9 state)

`TASK_STATE_SUBMITTED` → `TASK_STATE_WORKING` → terminal
(`TASK_STATE_COMPLETED` / `TASK_STATE_FAILED` / `TASK_STATE_CANCELED` /
`TASK_STATE_REJECTED`), dengan loop interrupted `TASK_STATE_INPUT_REQUIRED` /
`TASK_STATE_AUTH_REQUIRED` (lanjut via `SendMessage` dengan `taskId` sama).
State kesembilan: `TASK_STATE_UNSPECIFIED` (awal sebelum submit).
Task terminal TIDAK bisa restart dan TIDAK menerima message lagi
(`SendMessage` ke task terminal → -32004).

## Error

Standar JSON-RPC: -32700, -32600, -32601, -32602, -32603.
A2A: -32001 `TaskNotFoundError`, -32002 `TaskNotCancelableError`, -32003
`PushNotificationNotSupportedError`, -32004 `UnsupportedOperationError`,
-32005 `ContentTypeNotSupportedError`, -32006 `InvalidAgentResponseError`,
-32007 `ExtendedAgentCardNotConfiguredError`, -32008
`ExtensionSupportRequiredError`, -32009 `VersionNotSupportedError`.
Detail di `error.data` (`@type`).
HTTP: 401 (auth), 415 (content-type), 429 + `Retry-After` (rate limit).

## Contoh curl

```bash
BASE=http://<vps>:8787
# Card agen
curl -s $BASE/a2a/yoga/agent-card.json
# Kirim pesan (blocking, dengan auth)
curl -s -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' -H 'X-A2A-Key: <key>' \
  -d '{"jsonrpc":"2.0","id":"req-1","method":"SendMessage","params":{"message":{"messageId":"m-1","role":"ROLE_USER","parts":[{"text":"Yoga, status klip adegan 5?"}]}}}'
# Cek task
curl -s -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' -H 'X-A2A-Key: <key>' \
  -d '{"jsonrpc":"2.0","id":"req-2","method":"GetTask","params":{"id":"<task-id>"}}'
# Streaming
curl -s -N -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' -H 'X-A2A-Key: <key>' \
  -d '{"jsonrpc":"2.0","id":"req-3","method":"SendStreamingMessage","params":{"message":{"messageId":"m-2","role":"ROLE_USER","parts":[{"text":"Yoga, ringkas progres hari ini."}]}}}'
# Push config
curl -s -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' -H 'X-A2A-Key: <key>' \
  -d '{"jsonrpc":"2.0","id":"req-4","method":"CreateTaskPushNotificationConfig","params":{"taskId":"<task-id>","config":{"url":"https://contoh.id/hook","authentication":{"schemes":[{"scheme":"bearer","credentials":"<token>"}]}}}}'
# Extended card
curl -s -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' -H 'X-A2A-Key: <key>' \
  -d '{"jsonrpc":"2.0","id":"req-5","method":"GetExtendedAgentCard","params":{}}'
```

## Batasan 2.7.0 (jujur)

- `CancelTask` menghentikan emisi event dan menandai task `CANCELED`,
  tetapi panggilan model (`askBrain`) yang sedang berjalan TIDAK bisa
  di-abort — `askBrain` di `server.js` tidak mendukung sinyal abort.
  Chunk yang datang telat dibuang.
- Dedupe lintas restart mengembalikan ringkasan tersimpan (bukan task live
  penuh); dedupe penuh dijamin seumur proses relay.
- Push notification at-least-once dengan satu retry; bila webhook tetap
  gagal, tidak ada antrean ulang setelah itu.
- `SendMessage` memakan kuota Dahono seperti chat biasa.
- `A2A_ENABLED` default MATI; menyalakannya di relay live adalah keputusan
  terpisah (butuh izin Dirut saat deploy).
