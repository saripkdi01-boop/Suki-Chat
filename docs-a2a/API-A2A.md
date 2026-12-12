# API A2A Suki Relay — Referensi (v1.0.1)

> Dokumen ini ditulis 2026-12-12 dari `docs-a2a/spec-notes.md` (A2A v1.0.1).
> Ini dokumentasi API untuk implementasi di `relay/a2a.js` — endpointnya BELUM
> hidup di relay sampai deploy disetujui. Base URL contoh: `http://<vps>:8787`.

## Aturan umum

- Transport: HTTP JSON-RPC 2.0 (`Content-Type: application/json`) + SSE.
- Header wajib tiap request: `A2A-Version: 1.0`. Kosong atau ≠ `1.0` →
  `VersionNotSupportedError` (-32009).
- Serialisasi: field camelCase, enum nama proto (`TASK_STATE_COMPLETED`,
  `ROLE_USER`), timestamp ISO 8601 UTC akhiran `Z`.
- `result` `SendMessage` berisi TEPAT SATU dari `task` ATAU `message`.
- ID task selalu dibuat server (`crypto.randomUUID`).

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

## Operasi JSON-RPC — `POST /a2a/<slug>`

| Method | Params utama | Hasil |
|---|---|---|
| `SendMessage` | `message` (`messageId`, `role: ROLE_USER`, `parts: [{text}]`), `configuration?` (`returnImmediately`, `historyLength`, `acceptedOutputModes`) | `result.task` (blocking sampai terminal/interrupted) atau `result.message`. `returnImmediately: true` → kembalikan task `WORKING` segera. |
| `SendStreamingMessage` | sama | SSE `text/event-stream`: snapshot Task → `TaskArtifactUpdateEvent` (append/lastChunk) → `TaskStatusUpdateEvent` terminal → tutup. |
| `GetTask` | `id`, `historyLength?` | Task lengkap. Tak dikenal → -32001. |
| `ListTasks` | `contextId?`, `status?`, `pageSize?` (≤100, default 50), `pageToken?`, `historyLength?`, `statusTimestampAfter?`, `includeArtifacts?` | `{tasks, nextPageToken, pageSize, totalSize}`. Artifact dihilangkan kecuali `includeArtifacts: true`. |
| `CancelTask` | `id` | Task `TASK_STATE_CANCELED`. Task terminal lain → -32002. |
| `SubscribeToTask` | `id` | SSE; event pertama WAJIB snapshot Task. Task terminal → -32004. |
| Push-config CRUD | — | TIDAK di v1 → -32003. |
| `GetExtendedAgentCard` | — | TIDAK di v1 → -32007. |

## Task lifecycle (8 state)

`TASK_STATE_SUBMITTED` → `TASK_STATE_WORKING` → terminal
(`TASK_STATE_COMPLETED` / `TASK_STATE_FAILED` / `TASK_STATE_CANCELED` /
`TASK_STATE_REJECTED`), dengan loop interrupted `TASK_STATE_INPUT_REQUIRED` /
`TASK_STATE_AUTH_REQUIRED` (lanjut via `SendMessage` dengan `taskId` sama).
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

## Contoh curl

```bash
BASE=http://<vps>:8787
# Card agen
curl -s $BASE/a2a/yoga/agent-card.json
# Kirim pesan (blocking)
curl -s -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' \
  -d '{"jsonrpc":"2.0","id":"req-1","method":"SendMessage","params":{"message":{"messageId":"m-1","role":"ROLE_USER","parts":[{"text":"Yoga, status klip adegan 5?"}]}}}'
# Cek task
curl -s -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' \
  -d '{"jsonrpc":"2.0","id":"req-2","method":"GetTask","params":{"id":"<task-id>"}}'
# Streaming
curl -s -N -X POST $BASE/a2a/yoga \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' \
  -d '{"jsonrpc":"2.0","id":"req-3","method":"SendStreamingMessage","params":{"message":{"messageId":"m-2","role":"ROLE_USER","parts":[{"text":"Yoga, ringkas progres hari ini."}]}}}'
```

## Batasan v1 (jujur)

- Tanpa auth (batas kepercayaan sama dengan WebSocket hari ini). Follow-up:
  `apiKeySecurityScheme` header `X-A2A-Key` (butuh izin Dirut).
- `CancelTask` tidak menghentikan panggilan model yang sedang berjalan.
- Push notification tidak didukung; klien polling `GetTask`/SSE saat aplikasi terbuka.
- `SendMessage` memakan kuota Dahono seperti chat biasa.
