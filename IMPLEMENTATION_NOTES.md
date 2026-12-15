# Pantau - Monitoring Engine update

## Perubahan
- Added `MonitorEngine.java` for native HTTP, HTTPS and TCP checks.
- Added `MonitoringService.java` as a foreground service with an ongoing notification.
- Start/Stop controls now start and stop the actual Android service.
- Manual check now requests an immediate native check.
- Monitor status transitions through CHECKING, UP, DOWN and NO_INTERNET.
- Results are stored in the existing SQLite `check_history` table; existing schema version remains v1.
- DOWN results open/reuse an incident; recovery closes an open incident.
- Network connectivity is reported to the existing NO INTERNET banner.

## Check semantics
- HTTP/HTTPS: GET `/`, redirects are followed manually (max 5 hops, including HTTP -> HTTPS). At each hop a code matching Expected Status is UP; a redirect is followed; anything else is DOWN.
- Expected Status accepts a single code (`200`), comma-separated codes (`200,204`) or a class (`2xx`).
- TCP: attempts a socket connection to the configured host and port.
- `retry_count` is the number of retries after the first attempt (0-10). 0 means a single attempt; 2 means up to 3 attempts.
- `timeout_seconds` applies to connect and read operations.
- DNS, timeout, TLS, refused connection and unexpected HTTP status are recorded as DOWN after retries.
- No validated internet is recorded as NO_INTERNET and does not open an incident. Exception: private/local IP targets only need an active network, so a LAN without internet is still checked.

## Important Android / security notes
- `usesCleartextTraffic=true` is enabled so user-configured HTTP monitors can work. HTTP is unencrypted; HTTPS should be preferred.
- HTTPS uses Android's default TLS certificate validation. Invalid/expired certificates are reported as TLS_ERROR, not silently accepted.
- Monitoring runs only while the foreground service is alive. Android force-stop, device shutdown, battery restrictions and OEM process management can stop it.
- Telegram delivery sudah diimplementasikan (Fase 4), lihat bagian di bawah.

## Build and device verification
The provided workflow builds with Gradle 8.2 and JDK 17. Push this project to `main` or run the workflow manually, then install the `Pantau-debug` artifact.

Test at minimum:
1. HTTPS `tuapp.my.id`, Expected Status `200` (or the site's actual expected final status).
2. HTTP host with cleartext enabled.
3. TCP host and open/closed port.
4. Invalid DNS name and a closed port (DOWN with classified error).
5. Disable internet (NO_INTERNET, not DOWN), then restore internet (check resumes).
6. Stop Monitoring (checks stop), then Start Monitoring (checks resume).
7. Confirm history rows and incidents are created and a recovered monitor closes its incident.

The archive was statically inspected and source/XML edits were applied. An Android APK build and runtime test were not possible in this environment because Android SDK / Gradle are not installed here. Use the included GitHub Actions workflow for the actual compile test.

## Fase 4 - Telegram
- Baru: `TelegramManager.java`. Bot Token dienkripsi Android Keystore (AES-GCM) dan disimpan di SharedPreferences `pantau_secure`, bukan di SQLite, jadi tidak ikut backup DB. Chat ID disimpan di `app_settings` (`telegram_chat_id`).
- `saveTelegramConfig` memverifikasi token via `getMe` sebelum disimpan. Token kosong = pakai token lama, hanya ganti Chat ID.
- `testTelegram` benar-benar memanggil `sendMessage`. Toast sukses/gagal datang dari native, hasil terakhir disimpan di `telegram_last_test`.
- Outbox: DOWN dan RECOVERY dikirim dari `notification_outbox`. Satu DOWN per incident (anti-spam), RECOVERY hanya kalau ada incident OPEN.
- Retry: backoff 30s, 1m, 2m, 5m, 10m, lalu FAILED setelah 5x. HTTP 429 mengikuti `retry_after`. Pesan PENDING lebih tua dari 3 jam ditandai FAILED (basi). Tanpa internet, pesan tetap PENDING tanpa menambah retry.
- Flush outbox: langsung setelah DOWN/pulih, plus periodik tiap ~15 detik dari scheduler engine.
- Start Monitoring menampilkan peringatan kalau Telegram belum dikonfigurasi.
- Belum dites di perangkat. Build lewat GitHub Actions lalu tes: test notif, token salah, Chat ID salah, matikan target (DOWN), nyalakan lagi (RECOVERY), mode pesawat (tetap PENDING).

## Perbaikan setelah tes di HP
- Tombol Hapus di dialog konfirmasi memanggil fungsi `deleteMonitor()` yang tidak ada di JS, sekarang memanggil `doDelete()`.
- Toggle Notifikasi Telegram di form monitor sekarang mengikuti nilai monitor yang dibuka (sebelumnya tidak sinkron dan menimpa nilai saat Save).
- Settings menampilkan "Notif terakhir" (hasil kirim outbox) dan jumlah antrean tertunda / gagal.
- Saat konfigurasi Telegram berhasil disimpan, pesan FAILED yang umurnya < 3 jam dikirim ulang.

## v1.2.0 - Perbaikan dari review kode
- WebView: navigasi non-asset diblokir, bridge cuma `PantauBridge`, `allowFileAccess` dimatikan.
- Redirect manual (HTTP -> HTTPS ikut terbaca), retry 0 diizinkan, error `NO_ROUTE` / `TOO_MANY_REDIRECTS` / `REDIRECT_ERROR`.
- Target IP lokal tidak lagi diblok oleh syarat "internet tervalidasi".
- `isPrivateIp` diperluas (127/8, 169.254/16, 100.64/10, IPv6) di native dan JS.
- Izin notifikasi runtime dan permintaan pengecualian battery optimization.
- `DatabaseHelper` singleton. Polling UI hemat. Kotlin dihapus. Gradle wrapper diperbaiki. Signing release via secret CI.
- `applicationId` jadi `com.frhnabdlfth.pantau`: terpasang sebagai app baru, backup DB dulu kalau perlu data lama (token Telegram tetap harus diinput ulang).
- Verifikasi: kode dicompile-check terhadap `android.jar` API 23, tidak ada error di `MonitorEngine`, `DatabaseHelper`, `TelegramManager`. Build APK penuh dan tes di HP tetap harus lewat GitHub Actions.
