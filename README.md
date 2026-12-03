# Suki Chat — Aplikasi Chat Mengambang 19 Agen Suki Office

Aplikasi Android penuh (Kotlin + Jetpack Compose) untuk HP OPPO A76:
chat mengambang ala Messenger, grup agen, switch 19 agen, layar benchmark,
dan status papan Suki Office. Kode ditulis oleh **DeepSeek Unrestricted**
lewat router Jerouter (Qwen Unrestricted sedang 503 saat build dimulai,
lalu Wisa menyetujui DeepSeek sebagai pengganti).

## Yang penting — baca dulu (kejujuran arsitektur)

1. **19 agen TIDAK bisa dichat live.** Papan Suki Office
   (`https://mcp-kantor-suki.vercel.app/mcp`) bersifat **asinkron**:
   tugas, pengumuman, check-in. Aplikasi menampilkan status papan
   (layar **Papan**, hanya-baca, dari feed publik) dan meneruskan
   perintah lewat chat ke model yang kamu pilih. Switch per agen dan
   switch master hanya mengatur **status aktif lokal di aplikasi** —
   switch itu tidak menghidupkan server agen lain. Tulisan ini juga
   tampil di dalam aplikasi (banner di layar Chat & Agen).
2. **Otak chat di aplikasi ini adalah model Jerouter yang kamu pilih
   (default `deepseek-unrestricted`), BUKAN Muse Spark.** Tertulis di
   layar Tentang aplikasi.
3. **API key tidak pernah di-hardcode.** Saat pertama jalan, aplikasi
   meminta Wisa menempel base URL + API key Jerouter di layar
   Pengaturan. Key disimpan di `EncryptedSharedPreferences`, sisanya
   (base URL, switch, model) di DataStore.
4. **Tidak ada model GPT di router ini.** Jerouter saat ini menyediakan
   40 model dan **nol** model OpenAI/GPT — GPT tidak bisa dipakai lewat
   router ini. (DeepSeek mencatat Claude paling baik untuk menulis kode
   Android, tetapi Claude juga tidak ada di router ini; DeepSeek
   Unrestricted adalah model kode terbaik yang tersedia di sini.)

## Fitur

- **Bubble mengambang** seperti Messenger: bisa digeser, ketuk untuk
  membuka chat, ditutup dari notifikasi. Butuh izin "Tampil di atas
  aplikasi lain". Di OPPO (ColorOS): izinkan autostart + matikan
  optimasi baterai untuk Suki Chat supaya bubble tidak dimatikan sistem.
- **Chat**: kirim perintah ke model via endpoint OpenAI-compatible
  yang dikonfigurasi; persona agen yang aktif disuntikkan ke system
  prompt; riwayat tersimpan lokal (maks. 100 pesan).
- **Agen**: switch master "Hidupkan semua 19 agen" + switch per agen,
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

1. Buat repo baru (mis. `saripkdi01-boop/suki-chat`) dan push isi folder
   ini ke branch `main`.
2. Workflow `.github/workflows/android.yml` otomatis membangun APK
   debug dan mengunggahnya sebagai artifact `suki-chat-debug`.
3. Unduh artifact, install APK di OPPO A76, buka Pengaturan di
   aplikasi dan tempel base URL + API key Jerouter.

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
│   ├── Agent.kt               # registry 19 agen + grup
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

- v1.0.0 (2026-12-03) — rilis pertama, kode lengkap, belum pernah
  di-compile (tidak ada SDK di VM). Verifikasi yang dilakukan:
  pemeriksaan statis (struktur file, konsistensi simbol antar-file,
  tidak ada secret hardcode). Build pertama harus lewat
  GitHub Actions atau Android Studio; laporkan error compile apa pun.
