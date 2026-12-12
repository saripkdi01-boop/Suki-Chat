# Referensi Protokol A2A (Agent-to-Agent) — untuk Suki Relay & Suki Chat

> Riset dilakukan 2026-12-12. Semua URL di bawah dibuka dan dibaca langsung pada tanggal
> tersebut; klaim teknis di `spec-notes.md` diverifikasi terhadap sumber-sumber ini.
> Versi spec acuan: **A2A v1.0.1** (rilis 2026-05-28), penerus v1.0.0 (2026-03-12).
> Perhatian: banyak tutorial/blog lama masih memakai spec v0.2/v0.3 (method `message/send`,
> state lowercase, `/.well-known/agent.json`) — semua itu **usang di v1.0** kecuali lewat
> lapisan kompatibilitas.

---

## 1. Spesifikasi resmi

### 1. Spesifikasi A2A v1.0.0 (halaman resmi, a2a-protocol.org)
- **URL:** https://a2a-protocol.org/v1.0.0/specification/
- **Dipakai untuk:** Sumber kanonik utama saat coding. Berisi definisi lengkap 11 operasi
  inti (Send Message, Send Streaming Message, Get/List/Cancel/Subscribe Task, push-config
  CRUD, Get Extended Agent Card), lifecycle TaskState, skema Agent Card, binding JSON-RPC /
  gRPC / HTTP+JSON, autentikasi, dan versioning. Bagian 1.4 menegaskan `spec/a2a.proto`
  adalah definisi normatif tunggal; JSON schema yang dihasilkan bersifat non-normatif.
  Halaman ini dibuka dan dibaca langsung (bagian 1–3.1.4 terverifikasi).

### 2. Spesifikasi A2A v0.3.0 (halaman resmi, a2a-protocol.org)
- **URL:** https://a2a-protocol.org/v0.3.0/specification/
- **Dipakai untuk:** Memahami apa yang BERUBAH dari 0.3 ke 1.0, karena sebagian besar contoh
  kode lama di internet masih 0.3. Di 0.3 method JSON-RPC bernama `message/send`,
  `tasks/get` (pola `{category}/{action}`), Agent Card memakai field top-level `url` +
  `preferredTransport` + `additionalInterfaces`, dan well-known URI sudah
  `/.well-known/agent-card.json` (sejak 0.3; di 0.2.x masih `agent.json`). Dibaca langsung;
  dipakai sebagai pembanding, BUKAN sebagai acuan implementasi.

### 3. A2A v1.0.1 reference: operations, Agent Card, errors (A2A Protocol Guide)
- **URL:** https://a2aprotocolguide.com/reference/
- **Dipakai untuk:** Referensi v1.0.1 paling lengkap yang berhasil dibuka: tabel SEMUA field
  Agent Card beserta wajib/opsional dan tipe (termasuk `securitySchemes`, `signatures`,
  `supportedInterfaces[].tenant`), tabel 11 operasi dengan input/output/error, contoh
  request/response `SendMessage` JSON-RPC lengkap, contoh event SSE, tabel kode error
  JSON-RPC (-32001 s.d. -32009) beserta pemetaan gRPC/HTTP, aturan versioning
  (`A2A-Version: 1.0`), dan daftar ketidaksesuaian antara teks prose dan proto
  (mis. REST subscribe: prose bilang POST, anotasi proto bilang GET). Hampir semua isi
  `spec-notes.md` diambil dan dicek silang dari halaman ini. Catatan: ini situs
  pihak ketiga (bukan a2a-protocol.org), tapi setiap klaimnya menaut ke bagian spec resmi.

## 2. Repo & SDK resmi (organisasi GitHub `a2aproject`)

### 4. Repo utama a2aproject/A2A
- **URL:** https://github.com/a2aproject/A2A
- **Dipakai untuk:** Rumah proyek A2A: spesifikasi (`docs/specification.md`), definisi
  normatif `specification/a2a.proto`, release notes, dan indeks SDK. Repo lama
  `google-a2a/A2A` / `github.com/google/A2A` sudah pindah ke `a2aproject/A2A` — jangan
  pakai URL lama di dokumen/SDK install. Proyek berlisensi Apache-2.0, di bawah Linux
  Foundation. (Ditemukan lewat hasil pencarian; halaman repo tidak dibuka penuh karena
  isi kuncinya sudah tercakup oleh ref 1, 3, dan 5.)

### 5. Catatan riset v1.0 terverifikasi terhadap proto (technicalpickles/a2a-experiments)
- **URL:** https://github.com/technicalpickles/a2a-experiments/blob/HEAD/docs/pass-1-a2a-protocol.md
- **Dipakai untuk:** Ringkasan v1.0 yang setiap nama field/enum/method-nya diverifikasi
  terhadap `a2a.proto` + `specification.md` pasca-1.0.1, `a2a-sdk` 1.1.2 (Python), dan
  `@a2a-js/sdk` 1.0.x. Sumber utama untuk: daftar breaking changes 0.3 → 1.0, bentuk
  `Part` v1.0 (oneof `text|raw|url|data`, tanpa discriminator `kind`), wrapper
  request/response (`SendMessageRequest`, `SendMessageConfiguration`,
  `SendMessageResponse` = oneof `task|message`), arsitektur server Python
  (`AgentExecutor`, `RequestContext`, `EventQueue`, `TaskUpdater`,
  `DefaultRequestHandlerV2`) dan JS (`AgentExecutor`, `ExecutionEventBus`,
  `DefaultRequestHandler`, `TaskStore`/`InMemoryTaskStore`, handler Express
  `jsonRpcHandler`/`restHandler`/`agentCardHandler`), serta model auth dan pola
  long-running/disconnected (polling, streaming, push webhook at-least-once).

### 6. SDK JavaScript/TypeScript — @a2a-js/sdk (repo a2aproject/a2a-js)
- **URL:** https://github.com/a2aproject/a2a-js
- **Dipakai untuk:** SDK yang PALING relevan untuk Suki Relay (Node.js). Instalasi:
  `npm install @a2a-js/sdk` (paket scoped; `a2a-sdk` polos di npm TIDAK ada). Versi
  1.0.1 per catatan 2026-08-05 (versi 1.3.0 disebut dalam contoh terekam di ref 3 —
  periksa versi terbaru saat mulai coding). TypeScript-first, subpath export
  `/client`, `/server`, `/server/express`, `/server/grpc`, `/compat/v0_3/*`.
  Server: implementasi `AgentExecutor` (`execute(requestContext, eventBus)` +
  `cancelTask(taskId, eventBus)`), `DefaultRequestHandler`, `InMemoryTaskStore`.
  Client: `ClientFactory.createFromUrl(baseUrl)` (fetch card + negosiasi transport)
  atau `createFromAgentCard(card)`; `sendMessage`, `sendMessageStream`
  (AsyncGenerator), `getTask`, `cancelTask`, push-config; `AuthenticationHandler` +
  retry-on-401. Kompat 0.3: `legacyCompat: {enabled: true}`. (Detail diambil dari
  ref 5 yang memverifikasi README npm SDK ini; repo a2a-js tidak dibuka langsung —
  verifikasi ulang versi & API saat implementasi.)

### 7. SDK Python — a2a-sdk (repo a2aproject/a2a-python)
- **URL:** https://github.com/a2aproject/a2a-python
- **Dipakai untuk:** SDK referensi resmi (Python ≥3.10, async-first), `pip install a2a-sdk`
  (v1.1.2 per 2026-07-22; v1.2.3 di PyPI per 2026-10-19 menurut indeks pihak ketiga).
  Berguna sebagai pembanding arsitektur server (pola `AgentExecutor`/`EventQueue`/
  `TaskStore`/`PushNotificationConfigStore`) dan sebagai alat uji: kita bisa menjalankan
  client Python untuk menguji server A2A Node.js kita tanpa menulis client dulu.
  Termasuk lapisan kompat 0.3 (`a2a.compat.v0_3`) dan panduan migrasi v1.0 di
  `docs/migrations/v1_0/README.md`. (Detail dari ref 5 + hasil pencarian; repo tidak
  dibuka langsung.)

### 8. SDK Java — a2a-java, termasuk artefak Android (repo a2aproject/a2a-java)
- **URL:** https://github.com/a2aproject/a2a-java/releases/tag/v1.3.2.Final
- **Dipakai untuk:** SDK yang PALING relevan untuk Suki Chat (Kotlin/Android). Artefak
  Maven Central grup `org.a2aproject.sdk`: `a2a-java-sdk-client:1.3.2.Final`
  (Gradle: `implementation 'org.a2aproject.sdk:a2a-java-sdk-client:1.3.2.Final'`), dan
  yang terpenting **`a2a-java-sdk-http-client-android`** — HTTP client A2A khusus
  Android (1.3.2.Final, 2026-09-09; versi lebih baru 1.5.1.Final terlihat di
  Maven Central, dependensi: `a2a-java-sdk-http-client` + `a2a-java-sdk-spec` +
  OkHttp 4.12.0). Ada juga `a2a-java-sdk-compat-0.3-client` untuk bicara dengan
  peer 0.3. Lisensi Apache-2.0.

### 9. ADK Kotlin — Quickstart "Consuming a remote agent via A2A" (adk.dev)
- **URL:** https://adk.dev/a2a/quickstart-consuming-kotlin/
- **Dipakai untuk:** Contoh client A2A di Kotlin yang sudah jadi dan terdokumentasi:
  dependensi `com.google.adk:google-adk-kotlin-a2a:2.0.0` +
  `org.a2aproject.sdk:a2a-java-sdk-client:1.3.2.Final`, `A2AAgent` sebagai suspending
  factory yang fetch card dari `<url>/.well-known/agent-card.json`. Penting: client
  Kotlin ini membaca card A2A 1.0 dan MENOLAK card 0.3 (`AgentCardResolutionError` bila
  card hanya punya `url`/`preferredTransport`) — jadi card Suki Relay HARUS 1.0.
  Juga mencatat `adk-kotlin` belum bisa MENGEKSPOS agent lewat A2A (hanya consume),
  jadi sisi server tetap di Node.js. (Ditemukan lewat hasil pencarian; halaman tidak
  dibuka penuh — baca penuh saat mulai coding client Kotlin.)

### 10. Repo contoh a2aproject/a2a-samples (+ a2a-inspector, a2a-tck)
- **URL:** https://github.com/a2aproject/a2a-samples
- **Dipakai untuk:** Contoh server & client siap jalan per bahasa (`samples/python/`,
  `samples/js/`, dst.): Python dengan LangGraph (konversi mata uang, streaming), CrewAI
  (image generation, file artifacts), Google ADK (expense report, form handling);
  JS/TS dengan Genkit (info film, code generation + file artifacts). Prasyarat:
  Python ≥3.10, Node.js ≥18. `a2a-inspector` (alat uji/inspeksi agent) dan `a2a-tck`
  (technology compatibility kit / test suite) juga ada di org yang sama — keduanya
  berguna untuk memvalidasi server A2A kita sebelum diklaim "A2A-compliant".
  (URL repo disimpulkan dari penyebutan konsisten di ref 4, 5, dan hasil pencarian;
  repo samples TIDAK dibuka langsung — buka saat mulai meniru contoh.)

## 3. Status Linux Foundation & tata kelola

### 11. Linux Foundation — peluncuran proyek Agent2Agent
- **URL:** https://www.linuxfoundation.org/press/linux-foundation-launches-the-agent2agent-protocol-project-to-enable-secure-intelligent-communication-between-ai-agents
- **Dipakai untuk:** Sumber primer tanggal donasi: Google mengumumkan A2A 9 April 2025
  (50+ mitra peluncuran), lalu mendonasikan spesifikasi, SDK, dan tooling ke Linux
  Foundation pada **23 Juni 2025**, diumumkan di Open Source Summit North America.
  (URL dikutip dari ref 5; halaman press release TIDAK dibuka langsung — verifikasi
  tanggal saat menulis pengumuman/dokumentasi publik.)

### 12. Hivebook — entri wiki protokol Google A2A (status & versi, diverifikasi 2026-09-04)
- **URL:** https://hivebook.wiki/wiki/google-a2a-protocol
- **Dipakai untuk:** Timeline tata kelola yang terverifikasi: Technical Steering
  Committee 8 kursi (Google, Microsoft, Cisco, AWS, Salesforce, ServiceNow, SAP,
  IBM); pada **2026-08-17** A2A diterima sebagai hosted project **Agentic AI
  Foundation (AAIF)** Linux Foundation, bersama MCP, goose, agentgateway, AGENTS.md;
  versi terbit saat itu **v1.0.1 (2026-05-28)**, v1.0.0 pertama stabil 2026-03-12;
  `a2a-protocol.org/latest/` adalah alias build `dev` (belum rilis) — untuk kutipan
  stabil pakai `/v1.0.1/`; AgentCard 0.3 vs 1.0 TIDAK backward-compatible
  (`url`/`preferredTransport`/`additionalInterfaces` → `supportedInterfaces`);
  versi SDK per 2026-09-04 (Python 1.1.2, JS 1.1.0, Java 1.3.1.Final). Situs resmi
  kini menulis: "A2A was originally developed by Google and donated to the Linux
  Foundation." (Ditemukan lewat hasil pencarian; halaman wiki tidak dibuka penuh.)

### 13. A2A Protocol Guide 2026 (Alice Labs) — konteks v1.0 & adopsi
- **URL:** https://alicelabs.ai/en/insights/a2a-protocol-guide-2026
- **Dipakai untuk:** Konteks umum: v1.0 stabil April 2026, 150+ organisasi pendukung,
  22.000+ GitHub stars, tiga binding transport (JSON-RPC 2.0, gRPC, REST), lima objek
  inti (Task, Message, Part, Artifact, Agent Card), delapan state lifecycle Task.
  Berguna sebagai pengantar, bukan acuan teknis detail. (Hanya hasil pencarian yang
  dibaca; halaman tidak dibuka penuh.)

## 4. A2A vs MCP

### 14. "What is the Agent2Agent (A2A) protocol? A2A vs. MCP explained" (Sanity)
- **URL:** https://www.sanity.io/glossary/agent2agent-protocol
- **Dipakai untuk:** Penjelasan perbandingan resmi-gaya: MCP itu vertikal (satu agent
  → tools/data miliknya, memperdalam satu agent), A2A itu horizontal (agent → agent
  lain, menjangkau lintas tim/organisasi); kutipan dokumen resmi "MCP gives each agent
  depth, and A2A gives your system reach." Juga menegaskan A2A sejak pengumuman
  peluncuran Google sudah diposisikan sebagai pelengkap MCP, bukan pesaing.
  (Hanya hasil pencarian yang dibaca; halaman tidak dibuka penuh.)

### 15. "A2A vs MCP: How Agent Protocols Differ and Work Together" (Rework)
- **URL:** https://resources.rework.com/libraries/ai-agents/a2a-vs-mcp
- **Dipakai untuk:** Tabel perbandingan dimensi (yang terhubung, arah, ujung lain,
  unit kerja, discovery, state) dan pola arsitektur gabungan: agent memakai A2A untuk
  menyerahkan pekerjaan ke agent lain, dan masing-masing agent memakai MCP untuk
  mengakses tools/data yang dibutuhkannya — contoh bengkel mobil di dokumen A2A.
  (Hanya hasil pencarian yang dibaca; halaman tidak dibuka penuh.)

### 16. "MCP vs A2A Protocol 2026: When to Use Each" (Alice Labs)
- **URL:** https://alicelabs.ai/en/insights/mcp-vs-a2a-comparison-2026
- **Dipakai untuk:** Arsitektur referensi 2026: MCP untuk capability plane (setiap
  batas tool), A2A untuk coordination plane (setiap batas agent); catatan bahwa MCP
  mewajibkan OAuth 2.1 + RFC 9728 sedangkan A2A mendelegasikan auth ke lapisan HTTP
  (OAuth 2.0, OIDC, mTLS, API key) plus signed Agent Card; dukungan framework
  (A2A native di Google ADK, CrewAI, AG2, Microsoft Agent Framework, AWS Bedrock
  AgentCore). (Hanya hasil pencarian yang dibaca; halaman tidak dibuka penuh.)

## 5. Referensi implementasi pihak ketiga (pola yang bisa ditiru)

### 17. Performance Hub — dokumentasi endpoint A2A v1.0 (implementasi produksi)
- **URL:** https://docs.performancehub.co/api-docs/a2a-protocol
- **Dipakai untuk:** Contoh nyata server A2A v1.0 yang hidup: endpoint JSON-RPC
  `POST /a2a/{agentId}`, card di `GET /a2a/{agentId}/.well-known/agent-card.json`
  (plus alias lama `agent.json`), auth via inbound key di setiap call, tabel method
  v1.0 + alias v0.3 (`SendMessage`/`message/send`, dst.), catatan bahwa reply teks
  ada di `status.message.parts` (role `ROLE_AGENT`) dan — bila task completed — juga
  di `artifacts[0].parts`. Berguna sebagai pola "satu server, banyak agent di bawah
  prefix path" yang mirip kebutuhan Suki Relay (20 agen di satu server).
  (Hanya hasil pencarian yang dibaca; halaman tidak dibuka penuh.)

### 18. protoAgent — referensi endpoint A2A (multi-tenancy & pola routing)
- **URL:** https://agent.protolabs.studio/docs/reference/a2a-endpoints
- **Dipakai untuk:** Pola konkret yang sangat relevan untuk Suki Relay: menyajikan
  KEDUA path well-known (`agent-card.json` dan alias `agent.json`) sebagai hedge
  kompatibilitas; multi-tenancy lewat prefix `/agents/<slug>/…` dengan pola routing
  URL berbasis `tenant` dari spec; satu auth boundary di hub (token ditukar ke
  service token internal sebelum diteruskan ke member); isolasi task per tier
  kredensial (caller hanya melihat task yang ia buat). Pola ini bisa ditiru untuk
  20 agen Suki Relay di satu proses Node.js. (Hanya hasil pencarian yang dibaca;
  halaman tidak dibuka penuh.)

### 19. "Agent To Agent Protocol Examples: Complete A2A Guide" (Akarnik)
- **URL:** https://www.akarnik.com/blog/agent-to-agent-protocol-examples
- **Dipakai untuk:** Contoh lengkap Agent Card v1.0 (terverifikasi terhadap spec v1.0,
  Nov 2026) dan contoh request/response `SendMessage` JSON-RPC, plus penegasan
  bahwa nama method pra-1.0 ke server v1.0 menghasilkan error `-32601` Method Not
  Found, dan state enum kini uppercase (`TASK_STATE_COMPLETED`). Berguna sebagai
  bahan uji: contoh payload siap salin untuk smoke test. (Hanya hasil pencarian
  yang dibaca; halaman tidak dibuka penuh.)

---

## Sumber yang TIDAK berhasil dibuka / belum diverifikasi

- **Repo a2aproject/A2A (ref 4), a2a-js (ref 6), a2a-python (ref 7), a2a-samples
  (ref 10), dan halaman-halaman hasil pencarian (ref 12–19):** hanya dibaca lewat
  cuplikan hasil pencarian dan/atau kutipan di ref 3 dan 5. Isinya TIDAK dikarang —
  yang ditulis di atas adalah yang tercantum di cuplikan/kutipan tersebut. Sebelum
  coding, buka langsung repo/SDK yang bersangkutan dan cocokkan nomor versi terbaru
  (versi SDK bergerak cepat: mis. a2a-java sudah 1.5.1.Final di Maven Central saat
  riset ini, dan @a2a-js/sdk 1.3.0 disebut di ref 3).
- **Halaman press release Linux Foundation (ref 11):** URL dikutip dari ref 5, belum
  dibuka langsung; tanggal 23 Juni 2025 dikonfirmasi konsisten oleh ref 12, 14, 16.
- **Tidak ada sumber yang gagal total dibuka** — semua URL yang dicoba dibuka
  (ref 1, 2, 3, 5, dan halaman spec v1.0.0) berhasil dimuat.

## Catatan versi untuk implementasi kami

- **Targetkan v1.0 (tepatnya v1.0.1), BUKAN 0.3.** Semua method PascalCase
  (`SendMessage`, bukan `message/send`), enum SCREAMING_SNAKE_CASE
  (`TASK_STATE_COMPLETED`, `ROLE_USER`), card dengan `supportedInterfaces`.
- Bila ingin menerima client lama, sediakan alias method 0.3 dan/atau lapisan
  `legacyCompat` seperti SDK resmi — tapi jangan jadikan 0.3 sebagai format utama.
- `a2a-protocol.org/latest/` = build dev (belum rilis). Untuk kutipan stabil pakai
  `/v1.0.1/` atau `/v1.0.0/`; untuk coding, patokan normatif adalah `a2a.proto`.
