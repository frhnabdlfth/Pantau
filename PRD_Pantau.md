# PRD - PANTAU
**Product Requirements Document**
Versi: 1.1.5 - Revisi Terakhir
Tanggal: 13 Des 2026
Status: Fase 1-3 Selesai, Fase 3 Fix Selesai, Fase 4 Belum Mulai

## 1. Gambaran Produk
**Pantau** adalah aplikasi Android monitoring lokal, local-first, sideload. Buat mantau website, server, dan IP lokal. Kalo DOWN, kirim notif ke Telegram.

Bukan SaaS, bukan server 24/7. Monitoring jalan selama app / service Android jalan.

**Target User:** Buat mantau `tuapp.my.id`, server, dll dari HP.

## 2. Prinsip Produk
- **Local-first:** Semua data di HP, di SQLite lokal. Gak ada server luar.
- **Sideload:** Install via APK, bukan Play Store.
- **Jujur soal batasan:** Android bisa kill service kalo Force Stop, HP mati, Battery Optimization. Pantau TIDAK janji 24/7.
- **Privasi:** Bot Token Telegram TIDAK pernah ditampilkan kembali & TIDAK ikut ke-backup. Setelah restore di HP lain, input ulang Token.

## 3. Tech Stack
- **Platform:** Android Native (Kotlin/Java)
- **UI:** WebView + `pantau.html` (single file)
- **Bridge:** `PantauBridge` - `getMonitors`, `addMonitor`, `updateMonitor`, `deleteMonitor`, `startService`, `stopService`, `getHistoryFiltered`, `getStorageStats`, `backupDatabase`, `saveTelegramConfig`, `testTelegram`, dll.
- **DB:** SQLite lokal, Database v1
- **Notifikasi:** Telegram Bot API

## 4. Fitur Per Halaman

### 4.1 Dashboard
- Header: Logo Pantau (icon, bukan `.webp`), Service Dot ON/OFF, Toggle Tema
- Banner: SERVICE OFF / NO INTERNET
- Hero: Uptime Hari Ini, Badge (Belum ada data / X DOWN / Semua UP), Avg Response, Incidents
- Mini Bars: Grafik response time per monitor
- List Today: Nama, Host, Tipe + Port (hanya tampil kalo TCP / port custom), Response Time, Terakhir Diperiksa, Badge Status

**Status yang ada:**
`UP` / `DOWN` / `CHECKING` / `UNKNOWN` / `NO_INTERNET` / `SERVICE_OFF`

### 4.2 Monitors
- List semua monitor, ketuk untuk Detail / Edit / Hapus
- Form Tambah/Edit:
    - Nama * (wajib)
    - Host * (wajib, `example.com` atau IP)
    - Tipe: `HTTPS` / `HTTP` / `TCP`
    - **Port: HANYA muncul kalo pilih HTTP & TCP, wajib 1-65535.**
    - Expected Status: default 200, untuk HTTP/HTTPS
    - Interval (detik) default 60, min 30
    - Timeout (detik) default 10, min 1
    - Retry sebelum DOWN default 2
    - Notifikasi Telegram: Aktif / Nonaktif
- Validasi: Nama kosong, Host invalid, IP lokal diblokir kalo setting belum diizinkan, Port TCP invalid.

### 4.3 History / Health Trends
- Segmented: Week / Month / 6 months (default Month)
- Average Response Time
- Filter: Monitor, Status (`ALL/UP/DOWN/TIMEOUT/DNS_ERROR/CONNECTION_REFUSED/TLS_ERROR/NETWORK_UNAVAILABLE`), Error Type
- Tabel Riwayat: Waktu, Status, Error Type, Response Time

### 4.4 Settings
- **Tampilan:** Tema Terang / Gelap
- **Monitoring:** Interval, Timeout, Retry, Izinkan IP Lokal / Privat + Warning Box (scan range IP dilarang)
- **Telegram:** Bot Token (password, tidak ditampilkan lagi), Chat ID, Tombol Kirim Test Notification
- **Service:** Start / Stop Monitoring
- **Storage:** Total Monitor, Riwayat Tersimpan, Insiden Terbuka, Ukuran DB, Retensi 30 hari, Refresh, Bersihkan Riwayat Lama, Backup Database ke `Download/Pantau/`
- **Incidents:** List incident OPEN / RESOLVED
- **Info:** Versi 1.1.5 (Fase 3), Database v1

## 5. Logika Monitoring - REVISI PENTING

1. **Polling 5 detik:** `setInterval(loadMonitors, 5000)` di `DOMContentLoaded`. Jadi HTML nanya ke Java tiap 5 detik, status `CHECKING` otomatis berubah jadi `UP/DOWN` tanpa refresh manual.
2. **Refresh beruntun setelah Start/Stop:** `loadMonitors` dipanggil di detik 1, 3, 6 setelah `toggleService`.
3. **Refresh setelah Start di Java callback:** Kalo `onServiceStatus(true)`, panggil `loadMonitors` setelah 800ms.
4. **NO INTERNET:** Kalo HP gak ada internet, monitor TIDAK ditandai DOWN, tapi `NO_INTERNET`. Banner muncul.

**Flow Check:**
`CHECKING` -> Cek HTTP/TCP -> `UP` (sesuai Expected Status) / `DOWN` (Timeout, DNS Error, Connection Refused, TLS Error) -> Retry X kali -> Baru tandai DOWN & kirim notif (kalo Telegram aktif) -> Buat Incident.

## 6. Telegram
- Buat bot di `@BotFather` -> dapet Bot Token
- Chat ID didapet dari `@getmyid_bot` atau `https://api.telegram.org/bot<TOKEN>/getUpdates`
- Chat ID grup biasanya minus: `-100xxx`
- Test Notification harus kirim pesan ke Telegram user/grup
- **Bug yang pernah ada:** 404 di `getUpdates` = Token salah / Token ke-revoke / Link ke-potong. Fix: Tes via `getMe`, atau pake `@getmyid_bot` yang gak butuh Token.

## 7. Roadmap Fase

### Fase 1 - Core Monitoring [SELESAI]
Dashboard, Tambah/Edit/Hapus Monitor, HTTPS/HTTP/TCP check, Status UP/DOWN/CHECKING.

### Fase 2 - History & Trends [SELESAI]
Riwayat pemeriksaan, filter, Health Trends, Avg Response.

### Fase 3 - Storage + Backup [SELESAI + FIX]
Storage Stats, Cleanup, Backup DB, Incidents.
**Fix Revisi 13 Des 2026:**
- Hapus `<img src="pantau_logo.webp">` yang rusak (muncul teks `Pantau Logo`)
- Port disembunyikan untuk HTTPS/HTTP, hanya TCP
- Polling 5 detik fix CHECKING stuck

### Fase 4 - Telegram Notifikasi Real + Auto-Recovery [KODE SELESAI, BELUM DITES DI HP]
- Retry + Incident auto-resolve kalo udah UP lagi
- Notifikasi DOWN / UP kembali via Telegram, anti-spam (jangan kirim tiap check)
- Cek Token + Chat ID valid sebelum Start
- Test Notification beneran kepanggil & ada log sukses/gagal

### Fase 5 - Polish & Release [BELUM MULAI]
- Export / Import DB
- Dark mode final, animasi final
- APK release, versioning, changelog

## 8. Batasan & Risiko
- Android bisa kill service: Force Stop, Battery Optimization, HP mati.
- Monitoring berhenti kalo service OFF.
- IP lokal hanya kalo user aktifkan manual.
- Tidak ada scan range IP.
- Tidak ada jaminan 24/7.

## 9. Kriteria Selesai Fase 3 (Acceptance)
- [x] Tambah monitor HTTPS `tuapp.my.id` tanpa isi Port, Port ilang
- [x] Logo rusak di atas hilang
- [ ] Monitor berubah dari CHECKING -> UP dalam 10 detik setelah Start
- [ ] Backup muncul di `Download/Pantau/`

## 10. Catatan Implementasi Monitoring Engine (13 Des 2026)

Perbaikan native dilakukan setelah ditemukan bahwa implementasi sebelumnya hanya mengubah status UI dan membaca SQLite; belum ada pemeriksaan jaringan yang berjalan.

Komponen yang ditambahkan:
- `MonitorEngine.java`: scheduler native, pemeriksaan HTTP/HTTPS/TCP, timeout, retry, klasifikasi error, dan penyimpanan hasil.
- `MonitoringService.java`: Android Foreground Service dengan notifikasi persisten selama monitoring aktif.
- `DatabaseHelper.setMonitorChecking()`: status CHECKING sebelum pemeriksaan.
- `WebBridge`: Start/Stop service sungguhan, status service, dan check manual.

Catatan perilaku:
- HTTP/HTTPS menggunakan GET ke path `/`; HTTPS tetap memvalidasi sertifikat TLS bawaan Android.
- Expected Status mendukung kode tunggal (misalnya `200`), beberapa kode dipisahkan koma (misalnya `200,204`), dan kelas status (misalnya `2xx`).
- `retry_count` berarti jumlah percobaan ulang setelah percobaan pertama.
- `NO_INTERNET` dicatat sebagai status tersendiri dan tidak membuat incident DOWN.
- Telegram dikirim dari outbox oleh `TelegramManager` (lihat IMPLEMENTATION_NOTES.md, Fase 4).
- `usesCleartextTraffic=true` diperlukan agar pemeriksaan HTTP plain-text dapat berfungsi. Gunakan HTTPS bila layanan mendukungnya.
- Monitoring berjalan selama Foreground Service aktif; Force Stop, perangkat mati, pembatasan OEM/baterai, dan batasan sistem Android tetap berlaku.

Status implementasi ini belum dianggap lulus acceptance sebelum APK dibangun melalui GitHub Actions dan diuji pada perangkat Android nyata untuk HTTPS, HTTP, TCP, retry, NO_INTERNET, serta Stop/Start.
