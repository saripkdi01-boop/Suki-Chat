# Suki Chat — Aplikasi Chat Mengambang 20 Agen Suki Office

Aplikasi Android penuh (Kotlin + Jetpack Compose) untuk HP OPPO A76:
chat mengambang ala Messenger, grup agen, switch 20 agen, layar benchmark,
dan status papan Suki Office. Kode ditulis oleh **DeepSeek Unrestricted**
lewat router Jerouter (Qwen Unrestricted sedang 503 saat build dimulai,
lalu Wisa menyetujui DeepSeek sebagai pengganti).

## Yang penting — baca dulu (kejujuran arsitektur)

1. **20 agen TIDAK bisa dichat live.** Papan Suki Office
   (`https://mcp-kantor-suki.vercel.app/mcp`) bersifat **asinkron**:
   tugas, pengumuman, check-in. Aplikasi menampilkan status papan
   (layar **Papan**, hanya-baca, dari feed publik) dan meneruskan
   perintah lewat chat ke model yang kamu pilih. Switch per agen dan
   switch master hanya mengatur **status aktif lokal di aplikasi** —
   switch itu tidak menghidupkan server agen lain. Tulisan ini juga
   tampil di dalam aplikasi (banner di layar Chat & Agen).
2. **Otak chat di aplikasi ini adalah model Dahono yang kamu pilih
   (default `dahono/auto`), BUKAN Muse Spark.** Tertulis di
   layar Tentang aplikasi.
3. **API key tidak pernah di-hardcode.** Saat pertama jalan, aplikasi
   meminta Wisa menempel base URL + API key Dahono di layar
   Pengaturan. Key disimpan di `EncryptedSharedPreferences`, sisanya
   (base URL, switch, model) di DataStore.
4. **Otak default kini Dahono.** Gateway Dahono
   (`https://gateway.dahono.com`) menyediakan 27 model; default
   `dahono/auto` (termurah — obrolan hemat 90 menit ≈ Rp36/hari).
   Jerouter tetap tersedia sebagai cadangan (ganti base URL + model di
   Pengaturan). Catatan lama: kode aplikasi ini ditulis DeepSeek
   Unrestricted lewat router Jerouter.

## Fitur

- **Bubble mengambang** seperti Messenger: bisa digeser, ketuk untuk
  membuka chat, ditutup dari notifikasi. Butuh izin "Tampil di atas
  aplikasi lain". Di OPPO (ColorOS): izinkan autostart + matikan
  optimasi baterai untuk Suki Chat supaya bubble tidak dimatikan sistem.
- **Chat**: kirim perintah ke model via endpoint OpenAI-compatible
  yang dikonfigurasi; persona agen yang aktif disuntikkan ke system
  prompt; riwayat tersimpan lokal (maks. 100 pesan).
- **Agen**: switch master "Hidupkan semua 20 agen" + switch per agen,
  filter per grup (Pimpinan, Desain, Operasional, Konten).
- **Grup**: kartu grup yang bisa dibuka, berisi anggota + switch.
- **Ukur (Benchmark)**: menguji endpoint chat yang dikonfigurasi
  (satu prompt singkat per agen, mengukur latensi) — ini mengukur
  endpoint, bukan papan Suki Office.
- **Papan**: feed publik Suki Office, hanya-baca, tarik-untuk-muat-ulang.
- **Pengaturan**: base URL, API key, model, uji koneksi (`/v1/models`),
  bubble, dan layar Tentang.

## Optimasi OPPO A76

- `minSdk 26`, `targetSdk 34`; tanpa Room (riwayat = file JSON),
  tanpa kerja latar berat; bubble memakai foreground service
  `specialUse`; tidak ada analytics/iklan; cache riwayat dibatasi.

## Cara build

### Opsi A — GitHub Actions (direkomendasikan, tanpa SDK lokal)

1. Repo ini (`saripkdi01-boop/Suki-Chat`) — push ke branch `main`.
2. Workflow `.github/workflows/android.yml` otomatis membangun APK
   debug dan mengunggahnya sebagai artifact `suki-chat-debug`.
3. Unduh artifact, install APK di OPPO A76, buka Pengaturan di
   aplikasi dan tempel base URL + API key Dahono.

### Opsi B — Android Studio (PC/laptop)

1. Buka folder ini di Android Studio (Hedgehog ke atas, JDK 17).
2. Biarkan Gradle sync (butuh internet; unduhan pertama ~1 GB).
3. Run ke HP via USB debugging, atau Build > Build APK(s).

### Opsi C — Build lokal di VM (TIDAK memungkinkan saat ini)

VM ini tidak punya Java/Gradle/Android SDK (`java` tidak ditemukan,
`ANDROID_HOME` kosong) dan RAM bebas hanya ~0,5 GB saat build
dimulai — build Gradle akan kehabisan memori. Jangan dipaksakan.
Kalau mau build lokal, pasang dulu: JDK 17 + Android SDK
(commandlinetools) + `ANDROID_HOME`, dengan RAM bebas minimal 4 GB.

> Catatan: file `gradlew`/`gradlew.bat` dan `gradle-wrapper.jar`
> belum ada di repo ini — Android Studio membuatnya otomatis saat
> proyek dibuka, atau jalankan `gradle wrapper` sekali di mesin yang
> sudah punya Gradle. Workflow GitHub Actions memakai
> `gradle/actions/setup-gradle` sehingga tidak butuh wrapper jar.

## Struktur proyek

```
app/src/main/java/id/sukioffice/chat/
├── MainActivity.kt            # entry point + izin notifikasi
├── SukiChatApp.kt             # Application + AppContainer + channel notifikasi
├── BootReceiver.kt            # hidupkan lagi bubble setelah reboot
├── data/
│   ├── Agent.kt               # registry 20 agen + grup
│   ├── AgentStore.kt          # DataStore: switch, base URL, model, bubble
│   ├── SecureStore.kt         # EncryptedSharedPreferences: API key
│   ├── JerouterClient.kt      # OkHttp ke /v1/models & /v1/chat/completions
│   ├── McpBoardClient.kt      # GET feed publik (read-only, tanpa auth)
│   └── ChatRepository.kt      # riwayat JSON + pengiriman chat
├── bubble/
│   └── BubbleService.kt       # foreground service + WindowManager overlay
└── ui/
    ├── Nav.kt                 # NavHost + bottom navigation (6 layar)
    ├── theme/Theme.kt         # Material3 (hijau Suki)
    ├── ChatScreen.kt  AgentsScreen.kt  GroupsScreen.kt
    ├── BenchmarkScreen.kt  SettingsScreen.kt  FeedScreen.kt
```

## Versi

- v2.8.0 (2026-12-15) — akun Owner + identitas penyedia per agen +
  Ujian Agen. Login Owner adalah kunci PIN lokal perangkat (hash di
  penyimpanan terenkripsi, sesi bertahan sampai logout), BUKAN akun
  server; relay menerima label pengirim Owner (perubahan relay di
  repo, deploy menunggu persetujuan terpisah, A2A tetap OFF). Tiap
  agen punya identitas penyedia (Muse/Manus/Lainnya) + label akun +
  status terhubung/manual di layar Agen; aplikasi tidak pernah
  meminta/menyimpan kata sandi penyedia, dan untuk Manus membuka
  halaman login resminya. Tab Ujian: 100 soal (50 pilihan ganda A-E
  gaya polling, 50 isian detail; bagian A masih generik lintas
  bidang), sesi per agen/semua agen, kirim batch 10 soal lewat chat,
  jawaban terekam lokal, ekspor teks/JSON untuk dinilai oyen + Iqraa.

- v2.7.1 (2026-12-15) — perbaikan force close saat memilih mode
  "Satu agen": menu pemilih agen tidak lagi membungkus item dengan
  `Column(verticalScroll)` di dalam `DropdownMenu` Material3 (scroll
  bersarang itu diukur dengan tinggi tak hingga dan melempar
  `IllegalStateException`, aplikasi tertutup). Item kini langsung di
  dalam menu, yang menggulir daftar 20 agen sendiri. Sekalian:
  kegagalan kirim pesan ditangkap dan ditampilkan sebagai toast,
  tidak menutup aplikasi.
- v2.7.0 (2026-12-12) — Rilis final A2A (relay v1.3.0): auth antar agen
  (header `X-A2A-Key` dari env `A2A_API_KEY`, constant-time, key tidak
  pernah di-log; card mendeklarasikan `securitySchemes`); dedupe
  `SendMessage` by `messageId` (in-memory + db); `CancelTask` membatalkan
  emisi event (panggilan model yang sedang berjalan tidak bisa di-abort —
  lihat Batasan di `docs-a2a/API-A2A.md`); SSE resume/reconnect dengan
  nomor urut event + `Last-Event-ID` (buffer 50 event); timeout kirim
  120 detik & executor 180 detik; push notification (CRUD + webhook,
  SSRF guard, at-least-once + 1 retry) di belakang `A2A_PUSH_ENABLED`;
  extended agent card di belakang `A2A_EXTENDED_CARD_ENABLED`; rate limit
  60/menit per IP (429 + `Retry-After`); validasi Content-Type; audit log
  tanpa key. Klien `A2aClient.kt`: reconnect SSE backoff + Last-Event-ID,
  retry-on-401 sekali setelah fetch ulang card, hormati `retry:`.
  Tes: smoke 21/21 + E2E final `test-a2a-final.js` 38/38.
- v2.6.0 (2026-12-12) — A2A (Agent2Agent v1.0.1) sebagai jalur HTTP
  JSON-RPC + SSE tambahan di samping WebSocket (relay v1.2.0, port 8787
  yang sama; toggle `A2A_ENABLED` default MATI; klien Kotlin
  `A2aClient.kt` + saklar "Pakai A2A (beta)" di Pengaturan Relay).
  Perubahan v2.5.0 tetap utuh (Dahono/auto, Oyen agen ke-20, anti-/v1).
- v2.5.0 (2026-12-12) — sinkronisasi ke live: otak default Dahono/auto
  (`https://gateway.dahono.com`, tanpa akhiran /v1), Oyen agen ke-20
  (Spesialis Video, Desain & Editing, dept Konten), jeda hemat obrolan
  otomatis 90 menit + Mode Otomatis 30 menit, pelindung anti-/v1-dobel
  di relay dan aplikasi. Rilis otomatis via GitHub Actions
  (tag `debug-<run_number>`, APK debug sebagai artifact + release).
- v2.4.0 (2026-12-03) — versionCode 7; perbaikan kompilasi
  (`@OptIn` ExperimentalComposeUiApi / ExperimentalFoundationApi).
  CI GitHub Actions hijau (run 47115047806).
- v1.0.0 (2026-12-03) — rilis pertama, kode lengkap. Catatan awal
  "belum pernah di-compile" sudah kedaluwarsa: CI membangun APK debug
  tiap push ke `main` sejak 3 Des 2026.
