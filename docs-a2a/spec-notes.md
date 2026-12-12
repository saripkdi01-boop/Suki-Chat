# A2A v1.0.1 — Catatan Teknis untuk Implementasi (Suki Relay + Suki Chat)

> Acuan: spesifikasi A2A **v1.0.1** (rilis 2026-05-28; v1.0.0 2026-03-12), situs
> `a2a-protocol.org`. Dokumen normatif tunggal adalah **`spec/a2a.proto`** — bila teks
> prose dan proto bertentangan, proto yang menang. JSON schema hasil generate bersifat
> non-normatif. Semua klaim di bawah diverifikasi dari sumber di `references.md`
> (dibaca 2026-12-12).
>
> ⚠️ JANGAN pakai tutorial v0.2/v0.3 sebagai acuan: method `message/send`, state
> lowercase (`"completed"`), `TextPart`/`FilePart`/`DataPart`, dan
> `/.well-known/agent.json` sudah usang di v1.0.

---

## 1. Gambaran umum

A2A adalah protokol terbuka (Linux Foundation, didonasikan Google 23 Juni 2025) agar
agent yang dibangun dengan framework/vendor berbeda bisa saling menemukan, mengotentikasi,
dan mendelegasikan pekerjaan — **tanpa** saling membuka memori, penalaran, atau tool
internal (prinsip *opaque execution*). Komunikasi **MUST** lewat HTTP(S).

- **Tiga binding standar** (setara, pilih salah satu atau lebih; semua binding yang
  dideklarasikan harus fungsional sama): `JSONRPC` (JSON-RPC 2.0, `application/json`),
  `GRPC` (gRPC/HTTP-2 + TLS, service `A2AService`, proto3), `HTTP+JSON` (REST,
  `application/a2a+json` dianjurkan). **Untuk Suki Relay: cukup `JSONRPC` dulu.**
- **Lima objek inti:** Task, Message, Part, Artifact, Agent Card (+ Extension).
- **Aturan serialisasi JSON:** nama field **camelCase** (proto snake_case → camelCase),
  enum memakai nama proto (`TASK_STATE_COMPLETED`, `ROLE_USER`), timestamp ISO 8601 UTC
  akhiran `Z` (presisi milidetik dianjurkan). Field REQUIRED harus ada dan terisi; array
  required minimal 1 elemen; field tak dikenal SHOULD diabaikan.
- **Versioning di wire:** `Major.Minor` saja — `1.0` untuk rilis ini; patch TIDAK
  boleh muncul di request/response/card dan TIDAK dihitung saat negosiasi. Tidak ada
  handshake: client memilih interface pertama yang didukungnya dari card, lalu WAJIB
  mengirim service parameter `A2A-Version: 1.0` di setiap request (header HTTP, atau
  metadata gRPC `a2a-version`, atau query param). Server yang tidak menerima versi
  tersebut mengembalikan `VersionNotSupportedError`. Client 0.3 boleh mengosongkan
  header (diartikan 0.3 oleh server).

## 2. Agent Card — `GET /.well-known/agent-card.json`

Setiap server A2A **MUST** menerbitkan Agent Card. Client menemukannya di well-known URI
`https://{domain}/.well-known/agent-card.json` (terdaftar permanen; path lama
`/.well-known/agent.json` hanya dipakai di ≤0.2.5), lewat registry/katalog, atau
konfigurasi langsung. Card publik SHOULD NOT berisi kredensial atau detail implementasi
internal. Sebaiknya kirim `Cache-Control: max-age` + `ETag` (dari `version`/hash konten);
client SHOULD menghormati RFC 9111 dan revalidasi dengan `If-None-Match`.

### 2.1 Field Agent Card (v1.0.1)

| Field | Tipe | Wajib | Keterangan |
|---|---|---|---|
| `name` | string | ✅ | Nama agent yang bisa dibaca manusia |
| `description` | string | ✅ | Deskripsi apa yang dilakukan agent |
| `supportedInterfaces` | array\<AgentInterface\> | ✅ | Daftar endpoint terurut; **entri pertama = preferred**. Tiap entri: `url` ✅, `protocolBinding` ✅ (`JSONRPC` \| `GRPC` \| `HTTP+JSON`), `protocolVersion` ✅ (`"1.0"`), `tenant` opsional (string routing; bila ada, client WAJIB menyalinnya ke field `tenant` di setiap request) |
| `provider` | object | — | Organisasi penyedia: `organization` ✅, `url` ✅ |
| `version` | string | ✅ | Versi agent itu sendiri (BUKAN versi protokol A2A) |
| `documentationUrl` | string | — | URL dokumentasi agent |
| `capabilities` | object | ✅ | Lihat 2.2 |
| `securitySchemes` | map\<string, SecurityScheme\> | — | Skema auth bernama; tiap entri berisi TEPAT SATU dari 5 skema (lihat §6) |
| `securityRequirements` | array\<SecurityRequirement\> | — | Skema mana yang wajib dipenuhi; tiap entri array = satu alternatif yang dapat diterima (semantik OR-of-ANDs ala OpenAPI). Bentuk: `[{"schemes": {"<nama>": {"list": ["<scope>"]}}}]` |
| `defaultInputModes` | array\<string\> | ✅ | Media type input yang diterima (mis. `["text/plain"]`) |
| `defaultOutputModes` | array\<string\> | ✅ | Media type output yang bisa dihasilkan |
| `skills` | array\<AgentSkill\> | ✅ | Lihat 2.3 |
| `signatures` | array\<AgentCardSignature\> | — | JWS (RFC 7515) atas card yang dikanonikalisasi dengan JCS (RFC 8785), tanpa field `signatures` itu sendiri. Header protected WAJIB `alg` + `kid`. Client SHOULD memverifikasi ≥1 signature sebelum mempercayai card bertanda tangan |
| `iconUrl` | string | — | URL ikon agent |

### 2.2 `capabilities` (AgentCapabilities — semua opsional)

| Field | Keterangan |
|---|---|
| `streaming` (boolean) | Mendukung `SendStreamingMessage` & `SubscribeToTask`. Bila false/absen, server MUST mengembalikan `UnsupportedOperationError` untuk panggilan streaming |
| `pushNotifications` (boolean) | Bisa mengirim push notification (webhook). Bila false/absen, semua panggilan push-config → `PushNotificationNotSupportedError` |
| `extendedAgentCard` (boolean) | Client terautentikasi boleh mengambil extended card via `GetExtendedAgentCard`. Bila dideklarasikan tapi tidak dikonfigurasi → `ExtendedAgentCardNotConfiguredError` |
| `extensions` (array\<AgentExtension\>) | Tiap entri: `uri` (pengenal unik; wajib secara praktis), `description`, `required` (bila true, client wajib paham & patuh), `params` |

### 2.3 `skills[]` (AgentSkill)

| Field | Wajib | Keterangan |
|---|---|---|
| `id` | ✅ | ID unik skill |
| `name` | ✅ | Nama skill |
| `description` | ✅ | Deskripsi detail |
| `tags` | ✅ | Kata kunci |
| `examples` | — | Contoh prompt/scenario |
| `inputModes` / `outputModes` | — | Override `defaultInputModes`/`defaultOutputModes` untuk skill ini |
| `securityRequirements` | — | Persyaratan keamanan khusus skill ini |

### 2.4 Contoh Agent Card minimal (untuk Suki Relay — SATU agent dulu)

```json
{
  "name": "Suki Relay — Yoga",
  "description": "Agen Editor Video Suki Office; menerima tugas editing dan pengumuman via A2A.",
  "version": "1.0.0",
  "supportedInterfaces": [
    {
      "url": "https://relay.suki-office.example/a2a/yoga",
      "protocolBinding": "JSONRPC",
      "protocolVersion": "1.0"
    }
  ],
  "capabilities": {
    "streaming": true,
    "pushNotifications": false,
    "extendedAgentCard": false
  },
  "defaultInputModes": ["text/plain"],
  "defaultOutputModes": ["text/plain"],
  "skills": [
    {
      "id": "video-editing",
      "name": "Video Editing",
      "description": "Menerima brief editing video dan mengembalikan status serta hasil editing.",
      "tags": ["video", "editing", "konten"]
    }
  ]
}
```

Catatan untuk 20 agen: tiap agen sebaiknya punya card sendiri (satu URL per agen,
mis. `/a2a/<slug>`), ATAU satu endpoint dengan `tenant` berbeda per agen
(`supportedInterfaces[].tenant` = slug agen; client menyalinnya ke field `tenant`
tiap request). Spec tidak mengatur routing antar-agen — pemilihan agen, chaining,
dan pencegahan loop adalah urusan implementasi kita.

## 3. Objek data inti

### 3.1 Task

```json
{
  "id": "task-uuid",            // ✅ server-generated; client TIDAK boleh membuat ID task
  "contextId": "context-uuid",  // opsional; pengelompok percakapan
  "status": {                   // ✅ TaskStatus
    "state": "TASK_STATE_WORKING",
    "message": { "messageId": "…", "role": "ROLE_AGENT", "parts": [{"text": "…"}] },
    "timestamp": "2026-12-12T02:00:00.000Z"
  },
  "artifacts": [ { "artifactId": "…", "name": "…", "parts": [{"text": "…"}] } ],
  "history": [ /* Message[] */ ],
  "metadata": { }
}
```

**TaskState lifecycle** (8 nilai; enum = nama proto):

| State | Jenis | Arti / aksi client |
|---|---|---|
| `TASK_STATE_UNSPECIFIED` | — | Tidak diketahui / belum di-set |
| `TASK_STATE_SUBMITTED` | aktif | Diterima, belum mulai |
| `TASK_STATE_WORKING` | aktif | Sedang diproses |
| `TASK_STATE_INPUT_REQUIRED` | **interrupted** (bisa lanjut) | Agent butuh input; client kirim message dengan `taskId` yang sama |
| `TASK_STATE_AUTH_REQUIRED` | **interrupted** (bisa lanjut) | Agent butuh otorisasi; kredensial dikirim out-of-band (lihat §6.3) |
| `TASK_STATE_COMPLETED` | **terminal** | Selesai sukses |
| `TASK_STATE_FAILED` | **terminal** | Selesai dengan error |
| `TASK_STATE_CANCELED` | **terminal** | Dibatalkan |
| `TASK_STATE_REJECTED` | **terminal** | Agent menolak (saat dibuat atau belakangan) |

Aturan keras:
- Alur normal: `SUBMITTED → WORKING →` terminal, dengan loop `WORKING ⇄
  INPUT_REQUIRED / AUTH_REQUIRED` lewat follow-up message pada `taskId` yang sama.
- **Task terminal TIDAK bisa restart dan TIDAK menerima message lagi** — `SendMessage`
  ke task terminal → `UnsupportedOperationError`. Mulai task baru dalam `contextId`
  yang sama.
- `status.timestamp` adalah satu-satunya penanda waktu (tidak ada `createdAt`/
  `updatedAt` di Task).
- Hasil kerja SHOULD dikembalikan sebagai **Artifact**, bukan Message. Message status
  bersifat best-effort, BUKAN kanal delivery yang andal untuk info kritis.

### 3.2 Message

```json
{
  "messageId": "msg-uuid",      // ✅ dibuat pengirim (UUID)
  "role": "ROLE_USER",          // ✅ ROLE_USER = client→server; ROLE_AGENT = server→client
  "parts": [{"text": "…"}],     // ✅ minimal 1 part
  "contextId": "context-uuid",  // opsional
  "taskId": "task-uuid",        // opsional; bila ada HARUS merujuk task yang ada
  "metadata": {},
  "extensions": ["<uri>"],      // opsional
  "referenceTaskIds": ["…"]     // opsional; task terkait sebagai konteks
}
```

Aturan: `taskId` dari client harus merujuk task yang sudah ada, kalau tidak →
`TaskNotFoundError`. `taskId` + `contextId` harus konsisten; `contextId` yang tidak
cocok dengan task-nya MUST ditolak. `contextId` MAY dibuat server bila client tidak
mengirimnya (lalu server MUST mengembalikannya); server MAY menerima nilai usulan
client, tapi bila tidak bisa, MUST menolak request (bukan mengganti diam-diam).
Kirim hanya `taskId` → agent menyimpulkan context-nya. Agent MAY meng-expire
context; kebijakannya SHOULD didokumentasikan.

### 3.3 Part (v1.0 — TANPA discriminator `kind`)

Satu Part berisi TEPAT SATU anggota konten (`oneof`):

| Anggota | Isi |
|---|---|
| `text` | string |
| `raw` | bytes (base64 di JSON) |
| `url` | file lewat referensi (URL) |
| `data` | nilai JSON apa pun (structured data) |

Plus opsional: `metadata`, `filename`, `mediaType`.

### 3.4 Artifact

`artifactId` ✅ (unik dalam task), `parts` ✅ (minimal 1); opsional: `name`,
`description`, `metadata`, `extensions`.

### 3.5 Streaming events (StreamResponse = oneof)

- `TaskStatusUpdateEvent`: `taskId` ✅, `contextId` ✅, `status` ✅, `metadata`.
  **Tidak ada flag `final`** — penutupan stream menandai akhir.
- `TaskArtifactUpdateEvent`: `taskId` ✅, `contextId` ✅, `artifact` ✅,
  `append` (bool — tempel ke artifact sebelumnya dengan ID sama),
  `lastChunk` (bool — potongan terakhir), `metadata`. Ini mekanisme chunking
  output besar saat streaming.

## 4. Operasi — 11 operasi, 3 binding

| Operasi | JSON-RPC (v1.0) | gRPC | HTTP+JSON (REST) | Alias v0.3 (legacy) |
|---|---|---|---|---|
| Send message | `SendMessage` | `SendMessage` | `POST /message:send` | `message/send` |
| Send streaming message | `SendStreamingMessage` | `SendStreamingMessage` | `POST /message:stream` | `message/stream` |
| Get task | `GetTask` | `GetTask` | `GET /tasks/{id}` | `tasks/get` |
| List tasks *(baru di 1.0)* | `ListTasks` | `ListTasks` | `GET /tasks` | — |
| Cancel task | `CancelTask` | `CancelTask` | `POST /tasks/{id}:cancel` | `tasks/cancel` |
| Subscribe to task | `SubscribeToTask` | `SubscribeToTask` | `POST /tasks/{id}:subscribe` ⚠️ | `tasks/resubscribe` |
| Create push config | `CreateTaskPushNotificationConfig` | sama | `POST /tasks/{id}/pushNotificationConfigs` | `tasks/pushNotificationConfig/set` |
| Get push config | `GetTaskPushNotificationConfig` | sama | `GET /tasks/{id}/pushNotificationConfigs/{configId}` | `…/get` |
| List push configs | `ListTaskPushNotificationConfigs` | sama | `GET /tasks/{id}/pushNotificationConfigs` | — |
| Delete push config | `DeleteTaskPushNotificationConfig` | sama | `DELETE /tasks/{id}/pushNotificationConfigs/{configId}` | — |
| Get extended Agent Card | `GetExtendedAgentCard` | sama | `GET /extendedAgentCard` | `agent/getAuthenticatedExtendedCard` |

⚠️ Ketidakcocokan prose vs proto (dicatat ref 3): untuk REST subscribe, §5.3/§11.3.2
menulis `POST …:subscribe`, tapi anotasi HTTP di proto menulis `GET`. Patokan: proto.
Perhatian serupa: contoh header di §9.2/10.2/11.2 menulis `A2A-Version: 0.3` — client
1.0 mengirim `1.0`.

### 4.1 SendMessage — request/response minimal (JSON-RPC)

Request (header wajib: `Content-Type: application/json`, `A2A-Version: 1.0`;
tambahkan `Authorization` bila card mewajibkan):

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "SendMessage",
  "params": {
    "message": {
      "messageId": "msg-uuid",
      "role": "ROLE_USER",
      "parts": [{ "text": "What is the weather today?" }]
    }
  }
}
```

Response sukses (blocking; `result` berisi TEPAT SATU dari `task` ATAU `message`):

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "task": {
      "id": "task-uuid",
      "contextId": "context-uuid",
      "status": { "state": "TASK_STATE_COMPLETED" },
      "artifacts": [
        {
          "artifactId": "artifact-uuid",
          "name": "Weather Report",
          "parts": [{ "text": "Today will be sunny with a high of 75°F" }]
        }
      ]
    }
  }
}
```

- Server yang memutuskan: kembalikan **Message** langsung (interaksi sepele /
  klarifikasi pra-task, tanpa lifecycle; stream langsung tutup sesudahnya) ATAU
  **Task** (ada pekerjaan terlacak, artifact, atau multi-turn).
- **Blocking default:** tanpa `returnImmediately`, call WAJIB menunggu sampai task
  terminal atau interrupted, lalu mengembalikan state terbaru + semua artifact.
  Dengan `configuration.returnImmediately: true`, call kembali segera setelah task
  ada; client lalu polling (`GetTask`), subscribe, atau mengandalkan push.
- `SendMessageConfiguration`: `acceptedOutputModes[]`,
  `taskPushNotificationConfig` (daftarkan webhook inline), `historyLength`,
  `returnImmediately`.

### 4.2 SendStreamingMessage (SSE)

Syarat: `capabilities.streaming == true`. Response HTTP `200 OK`,
`Content-Type: text/event-stream`. Tiap baris `data:` berisi SATU response JSON-RPC
lengkap yang `result`-nya adalah `StreamResponse`. Semua event memakai `id` yang
sama dengan request awal.

Pola stream: **satu Message lalu tutup**, ATAU **Task dulu, lalu event
status/artifact, tutup saat task terminal** (di REST, teks juga menyebut penutupan
di state interrupted + server boleh mengirim ulang snapshot Task terakhir).
Event HARUS berurutan sesuai urutan pembuatan; beberapa stream boleh mengawasi satu
task dan masing-masing menerima urutan event yang sama; menutup satu stream tidak
mempengaruhi yang lain (ini cara client reconnect).

Contoh event (bentuk REST — tanpa envelope JSON-RPC; di JSON-RPC tiap baris
dibungkus `{"jsonrpc":"2.0","id":…,"result": …}`):

```
data: {"task": {"id": "task-uuid", "contextId": "context-uuid", "status": {"state": "TASK_STATE_WORKING"}}}
data: {"artifactUpdate": {"taskId": "task-uuid", "contextId": "context-uuid", "artifact": {"parts": [{"text": "# Climate Change Report\n\n"}]}}}
data: {"statusUpdate": {"taskId": "task-uuid", "contextId": "context-uuid", "status": {"state": "TASK_STATE_COMPLETED"}}}
```

### 4.3 GetTask / ListTasks / CancelTask / SubscribeToTask

- `GetTaskRequest{tenant?, id ✅, historyLength?}` → Task. Error: `TaskNotFoundError`.
- `ListTasksRequest{tenant?, contextId?, status?, pageSize? (≤100, default 50),
  pageToken?, historyLength?, statusTimestampAfter?, includeArtifacts?}` →
  `{tasks, nextPageToken, pageSize, totalSize}`. `nextPageToken` selalu ada (string
  kosong di halaman terakhir); artifact WAJIB dihilangkan kecuali
  `includeArtifacts == true`; hasil diurutkan berdasarkan timestamp status,
  terbaru dulu; hanya task yang boleh dilihat caller yang dikembalikan.
- `CancelTaskRequest{tenant?, id ✅, metadata?}` → Task yang diperbarui.
  Idempotent; panggilan ulang MAY mengembalikan `TaskNotFoundError` bila task sudah
  di-purge. Error: `TaskNotCancelableError`, `TaskNotFoundError`.
- `SubscribeToTaskRequest{tenant?, id ✅}` → stream; **event pertama WAJIB snapshot
  Task saat ini** (mencegah race get/subscribe). Error pada task terminal:
  `UnsupportedOperationError`.
- `historyLength`: tidak di-set = default server; `0` = tanpa history; `N` = maksimal
  N message terbaru.
- Idempotensi: Get idempotent; Send MAY idempotent (server boleh dedupe berdasarkan
  `messageId`); Cancel idempotent.

### 4.4 Push notifications (webhook)

Syarat: `capabilities.pushNotifications == true`. Client mendaftarkan
`TaskPushNotificationConfig{tenant?, id?, taskId ✅, url ✅, token?, authentication?}`
secara inline di `SendMessageConfiguration` atau lewat operasi push-config CRUD.
`authentication`: `{scheme ✅, credentials?}` — dipakai agent saat POST ke webhook
client. Config MUST bertahan sampai task selesai atau config dihapus.

Agent me-POST `StreamResponse` (JSON, `application/a2a+json`, selalu HTTP+JSON polos
apa pun binding-nya) ke URL tersebut. Aturan: pengiriman minimal sekali per webhook
(at-least-once), MAY retry dengan exponential backoff, SHOULD timeout 10–30 detik,
SHOULD memblokir SSRF (tolak range privat, localhost, link-local; pakai allowlist),
SHOULD menyimpan config & kredensial secara aman. Sisi penerima: WAJIB validasi
keaslian dengan kredensial yang diberikan, WAJIB jawab 2xx, WAJIB cek task ID yang
diharapkan, SHOULD memproses secara idempotent (duplikat bisa terjadi), SHOULD
rate-limit, SHOULD pakai HTTPS dan token unik per config yang dirotasi.

**Untuk Suki Relay fase 1: pushNotifications = false sudah cukup** (client polling
atau SSE). Webhook hanya relevan bila ada client yang sering offline (aplikasi
Android di latar belakang) — pertimbangkan di fase 2.

### 4.5 GetExtendedAgentCard

Hanya bila `capabilities.extendedAgentCard == true`. Request WAJIB terautentikasi
dengan skema yang dideklarasikan di card publik. Server MAY mengembalikan konten
berbeda per caller (skill tambahan, rate limit, dsb.); client SHOULD mengganti card
publik yang di-cache dengan extended card untuk sesi terautentikasi tersebut (atau
sampai `version` card berubah). Bila dideklarasikan tapi belum dikonfigurasi →
`ExtendedAgentCardNotConfiguredError`.

## 5. Error codes (JSON-RPC)

| Error A2A | Kode JSON-RPC | Status gRPC | Status HTTP | `ErrorInfo.reason` |
|---|---|---|---|---|
| `TaskNotFoundError` | -32001 | `NOT_FOUND` | 404 | `TASK_NOT_FOUND` |
| `TaskNotCancelableError` | -32002 | `FAILED_PRECONDITION` | 400 | `TASK_NOT_CANCELABLE` |
| `PushNotificationNotSupportedError` | -32003 | `FAILED_PRECONDITION` | 400 | `PUSH_NOTIFICATION_NOT_SUPPORTED` |
| `UnsupportedOperationError` | -32004 | `FAILED_PRECONDITION` | 400 | `UNSUPPORTED_OPERATION` |
| `ContentTypeNotSupportedError` | -32005 | `INVALID_ARGUMENT` | 400 | `CONTENT_TYPE_NOT_SUPPORTED` |
| `InvalidAgentResponseError` | -32006 | `INTERNAL` | 500 | `INVALID_AGENT_RESPONSE` |
| `ExtendedAgentCardNotConfiguredError` | -32007 | `FAILED_PRECONDITION` | 400 | `EXTENDED_AGENT_CARD_NOT_CONFIGURED` |
| `ExtensionSupportRequiredError` | -32008 | `FAILED_PRECONDITION` | 400 | `EXTENSION_SUPPORT_REQUIRED` |
| `VersionNotSupportedError` | -32009 | `FAILED_PRECONDITION` | 400 | `VERSION_NOT_SUPPORTED` |

Ditambah kode standar JSON-RPC: -32700 (parse error), -32600 (invalid request),
-32601 (method not found), -32602 (invalid params), -32603 (internal error).
Detail error di `error.data` sebagai objek dengan key `@type`. Di gRPC/HTTP, error
A2A JUGA membawa detail `google.rpc.ErrorInfo` (`reason` = nama UPPER_SNAKE_CASE
tanpa suffix `Error`, `domain` = `a2a-protocol.org`). Body error HTTP memakai bentuk
`google.rpc.Status`: `{"error": {"code", "status", "message", "details"}}`.
Server MUST NOT membocorkan resource yang tidak boleh diakses caller, dan SHOULD NOT
membedakan "tidak ada" vs "dilarang".

## 6. Autentikasi & keamanan

- **Produksi WAJIB HTTPS** (atau TLS untuk gRPC); TLS 1.3 dianjurkan. Client SHOULD
  memvalidasi sertifikat server.
- **Identitas TIDAK dibawa di payload A2A.** Client membaca `securitySchemes` dari
  card (+ `securityRequirements` yang menyatakan skema mana yang berlaku), memperoleh
  kredensial **out-of-band**, lalu mengirimkannya sebagai header HTTP / metadata gRPC
  di SETIAP request. Server MUST mengautentikasi setiap request; otorisasi mengikuti
  kebijakan server sendiri (boleh mempertimbangkan skill, aksi, data, scope OAuth).
  Hasil WAJIB dibatasi pada yang boleh dilihat caller, dan pengecekan WAJIB jalan
  sebelum query apa pun yang bisa membocorkan keberadaan resource.
- **Lima skema keamanan** (tiap entri `securitySchemes` berisi TEPAT SATU):
  1. `apiKeySecurityScheme` — `location` ✅ (`query` | `header` | `cookie`),
     `name` ✅ (nama header/query/cookie), `description` opsional.
  2. `httpAuthSecurityScheme` — `scheme` ✅ (mis. `Bearer`), `bearerFormat`
     opsional (mis. `JWT`), `description` opsional.
  3. `oauth2SecurityScheme` — `flows` ✅, `oauth2MetadataUrl` opsional (RFC 8414).
     Flow: `authorizationCode` (dengan `pkceRequired` opsional; `authorizationUrl` ✅,
     `tokenUrl` ✅, `refreshUrl`, `scopes` ✅), `clientCredentials`
     (`tokenUrl` ✅, `refreshUrl`, `scopes` ✅), `deviceCode` (RFC 8628;
     `deviceAuthorizationUrl` ✅, `tokenUrl` ✅, `refreshUrl`, `scopes` ✅).
     `implicit` dan `password` **deprecated di 1.0**.
  4. `openIdConnectSecurityScheme` — `openIdConnectUrl` ✅ (discovery URL provider).
  5. `mtlsSecurityScheme` — mutual TLS; `description` opsional.
- **Auth di tengah task (§7.6):** bila agent butuh kredensial di tengah jalan
  (token API downstream, persetujuan manusia), ia WAJIB melacak pekerjaan itu sebagai
  Task, menyetel `TASK_STATE_AUTH_REQUIRED`, dan menjelaskan kebutuhan di status
  message (kecuali sudah disepakati di tempat lain). Kredensial WAJIB tiba
  out-of-band, kecuali metode in-band sudah dinegosiasikan out-of-band atau lewat
  extension. Agent SHOULD menjaga stream tetap hidup dan MAY melanjutkan tanpa
  follow-up message. Client boleh membalas, meminta orang lain menyetujui, atau
  memenuhi sendiri; agent yang berperan sebagai client boleh meneruskan permintaan
  itu ke atas dengan menyetel task-nya sendiri ke auth-required. Tanpa stream
  terbuka, client SHOULD subscribe, mendaftar webhook, atau polling.
- **Card signing (opsional):** `signatures` = JWS atas card yang dikanonikalisasi
  JCS; header protected WAJIB `alg` + `kid`.
- **Keputusan untuk Suki Relay (rekomendasi awal):** mulai dengan
  `apiKeySecurityScheme` (header, mis. `X-A2A-Key`) atau `httpAuthSecurityScheme`
  Bearer — satu token bersama per agen/relay, disimpan di `.env` server dan di
  Secure Vault, JANGAN pernah ditulis di chat/dokumen. HTTPS wajib bila endpoint
  terekspos ke internet; bila hanya di VPS + Tailscale, tetap pakai TLS bila memungkinkan.

## 7. Extension

Agent mendeklarasikan extension di `capabilities.extensions`
(`{uri, description, required, params}`). Client opt-in per request lewat service
parameter `A2A-Extensions` (daftar URI dipisah koma). Message/Artifact mencantumkan
URI yang dipakai di `extensions` dan membawa datanya di `metadata`. URI SHOULD
mencantumkan versi; breaking change WAJIB memakai URI baru. Bila client meminta
versi yang tidak dimiliki agent, agent SHOULD lanjut tanpa extension itu — kecuali
extension-nya `required`, maka MUST error; agent MUST NOT fallback sendiri ke versi
lama. Extension `required` yang tidak dideklarasikan client → `ExtensionSupportRequiredError`.

## 8. Alur message / task lifecycle (ringkas, siap implementasi)

```
Client                          Server (Suki Relay / agen)
  │  GET /.well-known/agent-card.json
  │ ─────────────────────────────────────────▶
  │ ◀── Agent Card (pilih interface JSONRPC pertama yang didukung)
  │
  │  POST <url dari card>  (A2A-Version: 1.0)
  │  {"jsonrpc":"2.0","id":1,"method":"SendMessage",
  │   "params":{"message":{…ROLE_USER…}}}
  │ ─────────────────────────────────────────▶
  │ ◀── {"result":{"task":{id, contextId, status: WORKING}}}
  │        …atau {"result":{"message":{…}}} untuk balasan langsung…
  │
  │  (opsional streaming) POST … method SendStreamingMessage
  │ ◀── SSE: data: {"task": …} → data: {"statusUpdate": …}
  │     → data: {"artifactUpdate": …} → data: {"statusUpdate": …COMPLETED…}
  │     (stream tutup di state terminal)
  │
  │  (bila INPUT_REQUIRED) POST SendMessage {message:{taskId: sama, …jawaban…}}
  │ ─────────────────────────────────────────▶
  │ ◀── {"result":{"task":{… WORKING …}}} → … → COMPLETED
  │
  │  (polling) POST SendMessage? TIDAK — pakai GetTask:
  │  {"method":"GetTask","params":{"id":"task-uuid"}}
  │ ◀── {"result":{task lengkap + artifacts}}
  │
  │  (batal) {"method":"CancelTask","params":{"id":"task-uuid"}}
  │ ◀── {"result":{task, status: CANCELED}}
```

## 9. SDK & contoh implementasi referensi

| Kebutuhan | Pilihan | Instalasi / catatan |
|---|---|---|
| Server + client Node.js (Suki Relay) | `@a2a-js/sdk` (TypeScript-first, stabil) | `npm install @a2a-js/sdk`. Subpath: `/client`, `/server`, `/server/express`, `/server/grpc`, `/compat/v0_3/*`. Server: implementasi `AgentExecutor` (`execute(requestContext, eventBus)` + `cancelTask(taskId, eventBus)`), `DefaultRequestHandler`, `TaskStore`/`InMemoryTaskStore`; mount `jsonRpcHandler`, `restHandler`, `agentCardHandler` (Express). Client: `ClientFactory.createFromUrl(baseUrl)` / `createFromAgentCard(card)`; `sendMessage`, `sendMessageStream` (AsyncGenerator), `getTask`, `cancelTask`, push-config; `AuthenticationHandler` + retry-on-401. Kompat 0.3: `legacyCompat: {enabled: true}`. Peer Express untuk HTTP; `@grpc/grpc-js` untuk gRPC |
| Client Kotlin/Android (Suki Chat) | `a2a-java` — `a2a-java-sdk-client` + `a2a-java-sdk-http-client-android` | Gradle: `implementation 'org.a2aproject.sdk:a2a-java-sdk-client:1.3.2.Final'` (+ artefak `…-http-client-android`, 1.3.2.Final / 1.5.1.Final di Maven Central; dependensi OkHttp). Alternatif siap pakai: Google ADK Kotlin `com.google.adk:google-adk-kotlin-a2a:2.0.0` + client di atas; `A2AAgent` (suspending factory) fetch card lalu mendelegasikan tugas. **Wajib card 1.0** — card 0.3 ditolak (`AgentCardResolutionError`). Catatan: ADK Kotlin saat ini hanya *consume* A2A, belum bisa *mengekspos* agent |
| Alat uji / referensi | `a2a-sdk` Python (SDK referensi) | `pip install a2a-sdk` (Python ≥3.10, async-first). Pola server: `AgentExecutor`, `RequestContext`, `EventQueue`, `TaskUpdater` (`submit/start_work/requires_input/requires_auth/complete/failed/cancel/reject/add_artifact`), `DefaultRequestHandlerV2`, `TaskStore` (in-memory / SQLAlchemy: Postgres/MySQL/SQLite), `PushNotificationConfigStore`. Berguna sebagai client uji terhadap server Node.js kita |
| Contoh siap jalan | `a2a-samples` | `samples/python/` (LangGraph, CrewAI, Google ADK), `samples/js/` (Genkit). Prasyarat: Python ≥3.10, Node.js ≥18 |
| Validasi kepatuhan | `a2a-inspector`, `a2a-tck` | Inspector untuk menguji agent; TCK (compatibility kit) untuk menguji kepatuhan implementasi terhadap spec |

**Pola server minimal (Node.js + @a2a-js/sdk, dari struktur SDK):**
1. Definisikan `AgentCard` (lihat §2.4) — satu card per agen Suki Relay.
2. Implementasi `AgentExecutor.execute()`: terima `RequestContext` (berisi message,
   `taskId`, `contextId`, `configuration`, `tenant`), kerjakan tugas (di kasus kita:
   teruskan ke logika relay / brain yang sudah ada — JANGAN tulis ulang otak agent),
   publikasikan event ke `ExecutionEventBus` (Task → status update → artifact →
   status terminal). `cancelTask()` untuk pembatalan.
3. `DefaultRequestHandler(agentCard, taskStore, agentExecutor)` + mount
   `agentCardHandler` di `/.well-known/agent-card.json` dan `jsonRpcHandler` di URL
   dari card (mis. `/a2a/<slug>`).
4. Simpan task di `TaskStore` (mulai `InMemoryTaskStore`; ganti ke SQLite bila
   perlu persistensi — sejalan dengan batasan VPS 1 worker).
5. **A2A berjalan di atas HTTP, BUKAN WebSocket.** Relay yang sekarang berbasis
   WebSocket (port 8787) tetap jalan untuk chat internal; endpoint A2A (HTTP JSON-RPC
   + SSE) ditambahkan berdampingan — mis. di port/path yang sama via HTTP server
   yang sama, atau port terpisah. Jangan memaksakan A2A ke dalam frame WebSocket.

## 10. A2A vs MCP (satu paragraf)

MCP (Model Context Protocol, Anthropic) bersifat **vertikal**: ia menghubungkan satu
agent ke *tools, resources, dan data miliknya sendiri* — memperdalam satu agent
("MCP gives each agent depth"). A2A bersifat **horizontal**: ia menghubungkan satu
agent ke *agent lain* — discovery lewat Agent Card, delegasi sebagai Task dengan
lifecycle, pertukaran Message/Artifact — menjangkau lintas tim, vendor, dan framework
("A2A gives your system reach"). Keduanya komplementer, bukan pesaing, dan memang
dirancang untuk dipakai bersama: dalam pola yang digambarkan dokumen A2A, agent
memakai A2A untuk menyerahkan pekerjaan ke agent lain, dan masing-masing agent memakai
MCP untuk mengakses tools/data yang dibutuhkannya. Untuk Suki Office: MCP task board
tetap menjadi catatan tugas & alat internal, sementara A2A menjadi bahasa antar-agent
(termasuk bila suatu hari agent di luar Suki Office ikut bergabung).

## 11. Yang masih belum jelas / perlu diputuskan saat implementasi

1. **REST subscribe: POST vs GET.** Prose spec (§5.3) menulis
   `POST /tasks/{id}:subscribe`, anotasi proto menulis `GET`. Karena kita memakai
   binding JSON-RPC dulu, ini tidak menghambat; putuskan saat menambah binding REST
   (ikuti proto = GET, dan uji terhadap TCK).
2. **Field `security` vs `securityRequirements` di contoh card v1.0.1.** Beberapa
   bagian prose (§3.1.11, §13.3) dan contoh card §8.5 di v1.0.1 masih memakai bentuk
   0.3 (`"security": […]`); field proto yang benar adalah `securityRequirements`.
   Ikuti proto.
3. **Tidak ada API registry standar.** Spec menyebut registry sebagai jalur discovery
   tapi tidak mendefinisikan API-nya. Untuk 20 agen internal, discovery cukup lewat
   konfigurasi langsung / daftar card statis di relay — tidak perlu membangun registry.
4. **Routing antar-agent, chaining, dan pencegahan loop TIDAK didefinisikan spec.**
   Satu-satunya hook adalah `tenant`. Desain routing (mis. card per agen di
   `/a2a/<slug>` vs satu endpoint + `tenant`) harus kita putuskan sendiri; rekomendasikan
   card per agen karena paling sederhana dan paling sesuai dengan contoh produksi
   (Performance Hub, protoAgent).
5. **Kebijakan operasional diserahkan ke implementasi:** default `historyLength`,
   message mana yang disimpan di history, kapan context expire, format konfirmasi
   delete push-config, retry webhook di luar percobaan pertama. Tetapkan dan
   dokumentasikan di repo saat coding.
6. **Versi SDK bergerak cepat** (saat riset: a2a-java 1.5.1.Final sudah ada di Maven
   Central, @a2a-js/sdk 1.3.0 disebut di contoh terekam). Kunci versi yang dipakai di
   `package.json` / `build.gradle.kts` dan catat tanggal pengecekan.
7. **Suki Chat (Android) sebagai client A2A** perlu diputuskan: memakai
   `a2a-java-sdk-http-client-android` langsung, atau ADK Kotlin `A2AAgent`
   (yang membawa dependensi ADK). ADK Kotlin saat ini hanya bisa consume, bukan
   serve — itu cocok karena Suki Chat memang hanya client.
8. **Push notification untuk Android:** webhook membutuhkan URL yang bisa dihubungi
   server — perangkat Android umumnya tidak punya URL publik. Untuk update task ke
   aplikasi, pola yang realistis adalah **polling `GetTask` / SSE `SubscribeToTask`
   saat aplikasi terbuka**, atau push lewat Firebase Cloud Messaging di luar A2A
   (bukan bagian spec). Putuskan di desain fase 2.
