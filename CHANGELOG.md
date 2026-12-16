# Changelog Pantau

Format versi: `versionName` (`versionCode`). Tanggal dalam WIB.

## 1.2.4 (6) - 16 Des 2026
- UI: checkbox "Izinkan IP Lokal / Privat" diganti switch berbentuk pill (thumb melebar saat ditekan, baris pill ikut ripple).
- UI: dropdown (`select`) memakai panah sendiri yang ikut tema dan status tekan berbentuk pill.
- UI: glow overscroll bawaan Android di ujung scroll dimatikan.
- Filter Error Type di Riwayat ditambah `CONNECTION_REFUSED`, `HTTP_STATUS`, `NO_ROUTE`, `TOO_MANY_REDIRECTS`, `REDIRECT_ERROR`.

## 1.2.3 (5) - 16 Des 2026
- Perbaikan: Backup Database sekarang tersimpan benar di `Download/Pantau/` lewat MediaStore (Android 10+). Android 9 ke bawah menyimpan ke `Android/data/<package>/files/Pantau/`. Sebelumnya menulis langsung ke folder Download tanpa izin sehingga ditolak sistem.
- Dark mode final: warna ikon status, badge, border kartu, dan kontrol form kini punya varian gelap.

## 1.2.2 (4) - 15 Des 2026
- UI: efek ketuk (ripple + status tekan) mengikuti bentuk tombol, kotak highlight bawaan WebView dimatikan.
- Perbaikan: daftar monitor tidak lagi dirender ulang saat data sama atau saat jari menekan, animasi masuk kartu tidak berulang tiap 5 detik.

## 1.2.1 (3) - 15 Des 2026
- Baru: Restore Database dari file `.db` (validasi file, rollback otomatis, monitoring dihentikan sementara).
- Perbaikan: backup menjalankan `PRAGMA wal_checkpoint` dengan benar.
- Perbaikan: setting "Izinkan IP Lokal / Privat" dimuat dari database saat app dibuka.

## 1.2.0 (2) - 15 Des 2026
- Keamanan: WebView hanya memuat halaman lokal, satu nama bridge.
- Monitoring: redirect HTTP -> HTTPS diikuti, retry 0 diizinkan, target IP lokal tidak butuh internet tervalidasi, error `NO_ROUTE`.
- Android: izin notifikasi runtime, permintaan pengecualian battery optimization.
- Internal: `DatabaseHelper` singleton, polling hemat, Kotlin dihapus, Gradle wrapper diperbaiki, signing release via secret CI.
- `applicationId` menjadi `com.frhnabdlfth.pantau`.

## 1.1.5 dan sebelumnya
Fase 1-3: core monitoring, history dan trends, storage, backup, incidents. Detail di `PRD_Pantau.md`.
