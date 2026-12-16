package com.app;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.util.regex.Pattern;

public class WebBridge {

    private final Context ctx;
    private final WebView webView;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DatabaseHelper db;

    // Membatasi format host agar aplikasi tidak menjadi alat pemindaian massal.
    private static final Pattern HOST_PATTERN =
        Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9.-]{1,253}$");

    private static final Pattern IP_PATTERN =
        Pattern.compile("^(\\d{1,3}\\.){3}\\d{1,3}$");

    // Pemilih file backup (SAF) disediakan oleh MainActivity.
    public interface RestorePicker {
        void pick();
    }

    private volatile RestorePicker restorePicker;

    private static final long MAX_RESTORE_BYTES = 200L * 1024 * 1024;

    public void setRestorePicker(RestorePicker picker) {
        this.restorePicker = picker;
    }

    public WebBridge(Context ctx, WebView webView) {
        this.ctx = ctx.getApplicationContext();
        this.webView = webView;
        this.db = DatabaseHelper.getInstance(this.ctx);
    }

    private void eval(String js) {
        main.post(() -> webView.evaluateJavascript(js, null));
    }

    private boolean hasValidatedInternet() {
        try {
            ConnectivityManager cm =
                (ConnectivityManager) ctx.getSystemService(
                    Context.CONNECTIVITY_SERVICE
                );

            if (cm == null) return false;

            Network network = cm.getActiveNetwork();

            if (network == null) return false;

            NetworkCapabilities caps =
                cm.getNetworkCapabilities(network);

            return caps != null
                && caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_INTERNET
                )
                && caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED
                );

        } catch (Exception e) {
            return false;
        }
    }

    private String esc(String s) {
        if (s == null) return "";

        return s.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "\\r");
    }

    // ===== VALIDASI HOST =====

    public static boolean isValidHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) {
            return false;
        }

        if (IP_PATTERN.matcher(host).matches()) {
            for (String part : host.split("\\.")) {
                try {
                    int v = Integer.parseInt(part);

                    if (v < 0 || v > 255) {
                        return false;
                    }

                } catch (NumberFormatException e) {
                    return false;
                }
            }

            return true;
        }

        if (!HOST_PATTERN.matcher(host).matches()) {
            return false;
        }

        return host.contains(".")
            && !host.startsWith("-")
            && !host.endsWith("-");
    }

    public static boolean isPrivateIp(String host) {
        if (host == null) return false;

        String h = host.trim().toLowerCase(java.util.Locale.ROOT);

        if (h.equals("localhost")) return true;

        // IPv6: loopback, ULA (fc00::/7), link-local (fe80::/10).
        if (h.contains(":")) {
            return h.equals("::1")
                || h.startsWith("fc")
                || h.startsWith("fd")
                || h.startsWith("fe8")
                || h.startsWith("fe9")
                || h.startsWith("fea")
                || h.startsWith("feb");
        }

        if (!IP_PATTERN.matcher(h).matches()) {
            return false;
        }

        String[] p = h.split("\\.");

        int a;
        int b;

        try {
            a = Integer.parseInt(p[0]);
            b = Integer.parseInt(p[1]);
        } catch (NumberFormatException e) {
            return false;
        }

        if (a == 127) return true;                      // loopback 127.0.0.0/8
        if (a == 10) return true;                       // 10.0.0.0/8
        if (a == 172 && b >= 16 && b <= 31) return true; // 172.16.0.0/12
        if (a == 192 && b == 168) return true;          // 192.168.0.0/16
        if (a == 169 && b == 254) return true;          // link-local 169.254.0.0/16
        if (a == 100 && b >= 64 && b <= 127) return true; // CGNAT / Tailscale 100.64.0.0/10

        return false;
    }

    private boolean validateMonitor(JSONObject j) {
        try {
            String name = j.optString("name", "").trim();
            String host = j.optString("host", "").trim();

            if (name.isEmpty() || name.length() > 100) {
                return false;
            }

            if (!isValidHost(host)) {
                return false;
            }

            // IP lokal hanya diizinkan jika pengaturan mengaktifkannya.
            boolean allowLocal =
                db.getSettingInt("allow_local_ip", 0) == 1;

            if (isPrivateIp(host) && !allowLocal) {
                return false;
            }

            if (!j.isNull("port")) {
                int port = j.optInt("port", 0);

                if (port < 1 || port > 65535) {
                    return false;
                }
            }

            int interval = j.optInt("interval_seconds", 0);
            int timeout = j.optInt("timeout_seconds", 0);
            int retry = j.optInt("retry_count", -1);

            if (interval < 30 || interval > 86400) {
                return false;
            }

            if (timeout < 1 || timeout > 120) {
                return false;
            }

            // 0 = tanpa retry, maksimal 10.
            if (retry < 0 || retry > 10) {
                return false;
            }

            String type = j.optString("type", "");

            if (!type.equals("HTTP")
                && !type.equals("HTTPS")
                && !type.equals("TCP")) {
                return false;
            }

            return true;

        } catch (Exception e) {
            return false;
        }
    }

    // ===== MONITOR =====

    @JavascriptInterface
    public void getMonitors() {
        new Thread(() -> {
            String json = db.getMonitorsJson();

            eval("onMonitorsLoaded('" + esc(json) + "')");

            eval("onNetworkStatus(" + hasValidatedInternet() + ")");
        }).start();
    }

    @JavascriptInterface
    public void addMonitor(String jsonStr) {
        new Thread(() -> {
            try {
                JSONObject j = new JSONObject(jsonStr);

                if (!validateMonitor(j)) {
                    eval("showToast('Data monitor tidak valid (dicek di native).')");
                    return;
                }

                db.insertMonitor(j);

                eval("showToast('Monitor ditambah.')");

            } catch (Exception e) {
                eval("showToast('Gagal tambah monitor.')");
            }
        }).start();
    }

    @JavascriptInterface
    public void updateMonitor(String jsonStr) {
        new Thread(() -> {
            try {
                JSONObject j = new JSONObject(jsonStr);

                if (!validateMonitor(j) || !j.has("id")) {
                    eval("showToast('Data monitor tidak valid.')");
                    return;
                }

                db.updateMonitor(j);

            } catch (Exception e) {
                eval("showToast('Gagal update monitor.')");
            }
        }).start();
    }

    @JavascriptInterface
    public void deleteMonitor(String idStr) {
        new Thread(() -> {
            try {
                db.deleteMonitor(
                    Long.parseLong(idStr.trim())
                );

            } catch (Exception e) {
                eval("showToast('Gagal hapus monitor.')");
            }
        }).start();
    }

    @JavascriptInterface
    public void checkNow(String idStr) {
        try {
            long id = Long.parseLong(idStr.trim());

            if (!MonitoringService.isRunning()) {
                eval("showToast('Mulai Monitoring terlebih dahulu.', 'warning')");
                return;
            }

            MonitoringService.requestCheck(id);

            eval("showToast('Pemeriksaan manual dimulai.', 'info')");

        } catch (Exception e) {
            eval("showToast('ID monitor tidak valid.', 'error')");
        }
    }
    // ===== HISTORY =====

    @JavascriptInterface
    public void getHistory(String monitorId) {
        new Thread(() -> {
            try {
                long id = Long.parseLong(monitorId.trim());

                String json = db.getHistoryJson(id);

                eval("onHistoryLoaded('" + esc(json) + "')");

            } catch (Exception e) {
                eval("onHistoryLoaded('[]')");
            }
        }).start();
    }

    @JavascriptInterface
    public void clearHistory(String monitorId) {
        new Thread(() -> {
            try {
                long id = 0;

                if (monitorId != null
                    && !monitorId.trim().isEmpty()
                    && !monitorId.trim().equals("all")) {

                    id = Long.parseLong(monitorId.trim());
                }

                db.clearHistory(id);

                eval("showToast('Riwayat berhasil dihapus.', 'success')");

            } catch (Exception e) {
                eval("showToast('Gagal hapus riwayat.', 'error')");
            }
        }).start();
    }

    @JavascriptInterface
    public void getDbInfo() {
        new Thread(() -> {
            long size = db.getDatabaseSizeBytes();

            eval("onDbInfo('" + size + "')");
        }).start();
    }

    // ===== TELEGRAM =====

    // Kirim status konfigurasi ke UI. Token TIDAK pernah dikirim balik,
    // hanya flag has_token.
    @JavascriptInterface
    public void getTelegramStatus() {
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject();

                o.put("has_token", TelegramManager.hasToken(ctx));
                o.put("chat_id", TelegramManager.getChatId(db));
                o.put("last_test", db.getSetting("telegram_last_test", ""));
                o.put("last_send", db.getSetting("telegram_last_send", ""));
                o.put("pending", db.countOutbox("PENDING"));
                o.put("failed", db.countOutbox("FAILED"));

                eval("onTelegramStatus('" + esc(o.toString()) + "')");

            } catch (Exception e) {
                eval("onTelegramStatus('{}')");
            }
        }).start();
    }

    @JavascriptInterface
    public void saveTelegramConfig(String jsonStr) {
        new Thread(() -> {
            try {
                JSONObject j = new JSONObject(jsonStr);

                String chatId = j.optString("chat_id", "").trim();
                String token = j.optString("bot_token", "").trim();

                if (chatId.isEmpty()) {
                    eval("showToast('Chat ID wajib diisi.', 'warning', 'Telegram Belum Lengkap')");
                    eval("onTelegramSaved(false)");
                    return;
                }

                if (!TelegramManager.isValidChatId(chatId)) {
                    eval("showToast('Format Chat ID tidak valid. Contoh: -1001234567890', 'warning', 'Chat ID Salah')");
                    eval("onTelegramSaved(false)");
                    return;
                }

                // Token kosong = pakai token yang sudah tersimpan, ganti Chat ID saja.
                if (token.isEmpty()) {

                    if (!TelegramManager.hasToken(ctx)) {
                        eval("showToast('Bot Token wajib diisi.', 'warning', 'Telegram Belum Lengkap')");
                        eval("onTelegramSaved(false)");
                        return;
                    }

                    TelegramManager.setChatId(db, chatId);

                    TelegramManager.requeueRecentFailed(db);
                    eval("showToast('Chat ID disimpan. Token lama tetap dipakai.', 'success', 'Telegram Tersimpan')");
                    eval("onTelegramSaved(true)");
                    return;
                }

                if (!TelegramManager.isValidToken(token)) {
                    eval("showToast('Format Bot Token tidak valid. Contoh: 123456:ABC-DEF...', 'warning', 'Token Salah')");
                    eval("onTelegramSaved(false)");
                    return;
                }

                if (!hasValidatedInternet()) {
                    eval("showToast('Butuh internet buat verifikasi token.', 'warning', 'Tidak Ada Internet')");
                    eval("onTelegramSaved(false)");
                    return;
                }

                // Verifikasi token ke Telegram (getMe) sebelum disimpan.
                TelegramManager.Result me = TelegramManager.getMe(token);

                if (!me.ok) {
                    eval("showToast('" + esc(me.message) + "', 'error', 'Token Ditolak')");
                    eval("onTelegramSaved(false)");
                    return;
                }

                // Token dienkripsi dengan Android Keystore, bukan plaintext.
                TelegramManager.saveToken(ctx, token);
                TelegramManager.setChatId(db, chatId);

                TelegramManager.requeueRecentFailed(db);
                eval("showToast('Token valid (" + esc(me.message) + "). Konfigurasi tersimpan.', 'success', 'Telegram Tersimpan')");
                eval("onTelegramSaved(true)");

            } catch (Exception e) {
                eval("showToast('Gagal simpan Telegram.', 'error')");
                eval("onTelegramSaved(false)");
            }
        }).start();
    }

    @JavascriptInterface
    public void testTelegram() {
        new Thread(() -> {
            try {
                if (!TelegramManager.isConfigured(ctx, db)) {
                    eval("showToast('Simpan Bot Token dan Chat ID dulu.', 'warning', 'Telegram Belum Lengkap')");
                    return;
                }

                if (!hasValidatedInternet()) {
                    eval("showToast('Tidak ada internet, test tidak bisa dikirim.', 'warning', 'Tidak Ada Internet')");
                    return;
                }

                TelegramManager.Result r = TelegramManager.sendTest(ctx, db);

                // Simpan hasil terakhir sebagai log sederhana (tanpa token).
                String stamp = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.US
                ).format(new java.util.Date());

                db.setSetting(
                    "telegram_last_test",
                    stamp + (r.ok ? " - berhasil" : " - gagal: " + r.message)
                );

                if (r.ok) {
                    eval("showToast('Pesan test masuk ke Telegram. Cek chat lu.', 'success', 'Telegram Terkirim')");

                } else {
                    eval("showToast('" + esc(r.message) + "', 'error', 'Telegram Gagal')");
                }

                getTelegramStatus();

            } catch (Exception e) {
                eval("showToast('Test Telegram gagal dijalankan.', 'error')");
            }
        }).start();
    }

    // ===== MONITORING SERVICE =====

    @JavascriptInterface
    public void startService() {
        try {
            Intent intent = new Intent(ctx, MonitoringService.class);

            intent.setAction(MonitoringService.ACTION_START);

            ContextCompat.startForegroundService(ctx, intent);

            eval("onServiceStatus(true)");

            // Minta pengecualian battery optimization (sekali saja) supaya
            // service tidak mudah dibunuh sistem / OEM.
            requestBatteryExemptionOnce();

            // Ingatkan kalau Telegram belum siap, supaya DOWN tidak diam-diam tak terkirim.
            new Thread(() -> {
                if (!TelegramManager.isConfigured(ctx, db)) {
                    eval("showToast('Telegram belum dikonfigurasi, notifikasi DOWN tidak akan terkirim.', 'warning', 'Telegram Belum Siap')");
                }
            }).start();

        } catch (Exception e) {
            eval("onServiceStatus(false)");

            String message = e.getMessage() == null
                ? "unknown"
                : esc(e.getMessage());

            eval(
                "showToast('Gagal menjalankan Monitoring Service: "
                + message
                + "', 'error')"
            );
        }
    }

    // ===== BATTERY OPTIMIZATION =====

    private void requestBatteryExemptionOnce() {
        try {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) {
                return;
            }

            android.os.PowerManager pm =
                (android.os.PowerManager) ctx.getSystemService(
                    Context.POWER_SERVICE
                );

            if (pm == null
                || pm.isIgnoringBatteryOptimizations(ctx.getPackageName())) {
                return;
            }

            // Jangan menganggu user berulang kali.
            if (db.getSettingInt("battery_prompted", 0) == 1) {
                return;
            }

            db.setSetting("battery_prompted", "1");

            Intent i = new Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
            );

            i.setData(android.net.Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            ctx.startActivity(i);

        } catch (Exception ignored) {
            // Beberapa OEM tidak punya layar ini, abaikan.
        }
    }

    @JavascriptInterface
    public void requestBatteryExemption() {
        // Dipanggil manual dari Settings kalau user mau mengulang.
        db.setSetting("battery_prompted", "0");
        requestBatteryExemptionOnce();
    }

    @JavascriptInterface
    public void stopService() {
        try {
            ctx.stopService(
                new Intent(ctx, MonitoringService.class)
            );

        } catch (Exception ignored) {
        }

        eval("onServiceStatus(false)");
    }

    @JavascriptInterface
    public void getServiceStatus() {
        eval(
            "onServiceStatus("
            + MonitoringService.isRunning()
            + ")"
        );
    }

    // ===== SETTINGS =====

    @JavascriptInterface
    public void setAllowLocalIp(String v) {
        boolean allow = "1".equals(v);

        db.setSetting(
            "allow_local_ip",
            allow ? "1" : "0"
        );

        eval("onAllowLocalIpChanged(" + allow + ")");
    }

    // ===== STORAGE =====

    @JavascriptInterface
    public void getStorageStats() {
        new Thread(() -> {
            try {
                String json = db.getStorageStats().toString();

                eval("onStorageStats('" + esc(json) + "')");

            } catch (Exception e) {
                eval("onStorageStats('{}')");
            }
        }).start();
    }

    // ===== INCIDENTS =====

    @JavascriptInterface
    public void getIncidents() {
        new Thread(() -> {
            try {
                String json = db.getIncidentsJson(50).toString();

                eval("onIncidentsLoaded('" + esc(json) + "')");

            } catch (Exception e) {
                eval("onIncidentsLoaded('[]')");
            }
        }).start();
    }

    // ===== FILTERED HISTORY =====

    @JavascriptInterface
    public void getHistoryFiltered(String jsonStr) {
        new Thread(() -> {
            try {
                JSONObject j = new JSONObject(jsonStr);

                long monitorId = j.optLong("monitor_id", 0);
                String status = j.optString("status", "ALL");
                String errorType = j.optString("error_type", "ALL");

                int limit = j.optInt("limit", 100);

                if (limit < 1) {
                    limit = 100;
                }

                if (limit > 500) {
                    limit = 500;
                }

                String json = db.getHistoryFilteredJson(
                    monitorId,
                    status,
                    errorType,
                    limit
                );

                eval("onHistoryLoaded('" + esc(json) + "')");

            } catch (Exception e) {
                eval("onHistoryLoaded('[]')");
            }
        }).start();
    }

    // ===== CLEANUP HISTORY =====

    @JavascriptInterface
    public void cleanupHistory() {
        new Thread(() -> {
            try {
                int deleted = db.cleanupOldHistory();

                eval(
                    "showToast('Pembersihan selesai. "
                    + deleted
                    + " riwayat lama dihapus.', 'success', 'Retensi')"
                );

                String json = db.getStorageStats().toString();

                eval("onStorageStats('" + esc(json) + "')");

            } catch (Exception e) {
                eval("showToast('Gagal membersihkan riwayat.', 'error')");
            }
        }).start();
    }

    // ===== BACKUP DATABASE =====

    @JavascriptInterface
    public void backupDatabase() {
        new Thread(() -> {

            java.io.File tmp = new java.io.File(ctx.getCacheDir(), "backup_tmp.db");

            try {
                String name =
                    "pantau-backup-"
                    + new java.text.SimpleDateFormat(
                        "yyyyMMdd-HHmmss",
                        java.util.Locale.US
                    ).format(new java.util.Date())
                    + ".db";

                // 1. Snapshot database ke cache (checkpoint WAL ikut dijalankan).
                if (!db.backupDatabase(tmp)) {
                    eval("showToast('Backup gagal. Coba lagi.', 'error', 'Backup')");
                    return;
                }

                // 2. Simpan ke penyimpanan publik.
                //    Android 10+ wajib lewat MediaStore, File API ke folder Download ditolak sistem.
                //    Android 9 ke bawah: folder app di penyimpanan eksternal (tanpa izin tambahan).
                String where =
                    android.os.Build.VERSION.SDK_INT >= 29
                        ? saveToDownloads(tmp, name)
                        : saveToAppExternal(tmp, name);

                if (where == null) {
                    eval("showToast('Gagal menyimpan file backup.', 'error', 'Backup')");
                    return;
                }

                eval(
                    "showToast('Tersimpan di "
                    + esc(where)
                    + ". Token Telegram tidak ikut ter-backup.', "
                    + "'success', 'Backup Berhasil')"
                );

            } catch (Exception e) {
                eval("showToast('Backup gagal.', 'error', 'Backup')");

            } finally {
                tmp.delete();
            }
        }).start();
    }

    private static void copyStream(java.io.InputStream in, java.io.OutputStream out)
        throws java.io.IOException {

        byte[] buf = new byte[8192];
        int len;

        while ((len = in.read(buf)) > 0) {
            out.write(buf, 0, len);
        }

        out.flush();
    }

    // Android 10+: tulis ke Download/Pantau/ lewat MediaStore (tanpa izin storage).
    @android.annotation.TargetApi(29)
    private String saveToDownloads(java.io.File src, String name)
        throws java.io.IOException {

        android.content.ContentResolver cr = ctx.getContentResolver();

        android.content.ContentValues v = new android.content.ContentValues();

        v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        v.put(
            android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
            android.os.Environment.DIRECTORY_DOWNLOADS + "/Pantau"
        );

        // File disembunyikan sampai selesai ditulis.
        v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);

        android.net.Uri uri = cr.insert(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            v
        );

        if (uri == null) return null;

        try (java.io.OutputStream out = cr.openOutputStream(uri);
             java.io.FileInputStream in = new java.io.FileInputStream(src)) {

            if (out == null) {
                throw new java.io.IOException("stream null");
            }

            copyStream(in, out);

        } catch (java.io.IOException e) {
            // Buang file setengah jadi.
            cr.delete(uri, null, null);
            throw e;
        }

        android.content.ContentValues done = new android.content.ContentValues();

        done.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, done, null, null);

        return "Download/Pantau/" + name;
    }

    // Android 9 ke bawah: Android/data/<package>/files/Pantau/.
    private String saveToAppExternal(java.io.File src, String name)
        throws java.io.IOException {

        java.io.File base = ctx.getExternalFilesDir(null);

        if (base == null) return null;

        java.io.File dir = new java.io.File(base, "Pantau");

        if (!dir.exists() && !dir.mkdirs()) return null;

        try (java.io.FileInputStream in = new java.io.FileInputStream(src);
             java.io.FileOutputStream out =
                 new java.io.FileOutputStream(new java.io.File(dir, name))) {

            copyStream(in, out);
        }

        return "Android/data/" + ctx.getPackageName() + "/files/Pantau/" + name;
    }

    // ===== RESTORE DATABASE =====

    // Dipanggil dari JS setelah user mengonfirmasi. Membuka pemilih file Android.
    @JavascriptInterface
    public void restoreDatabase() {
        main.post(() -> {
            RestorePicker p = restorePicker;

            if (p == null) {
                eval("showToast('Pemilih file tidak tersedia.', 'error', 'Restore')");
                return;
            }

            p.pick();
        });
    }

    // Dipanggil MainActivity setelah user memilih file backup.
    public void restoreFromUri(android.net.Uri uri) {

        new Thread(() -> {

            java.io.File tmp = new java.io.File(ctx.getCacheDir(), "restore_tmp.db");
            java.io.File safety = new java.io.File(ctx.getFilesDir(), "pre_restore_safety.db");

            try {
                eval("showToast('Memeriksa file backup...', 'info', 'Restore')");

                // 1. Salin file pilihan user ke cache (batas ukuran 200 MB).
                try (java.io.InputStream in =
                         ctx.getContentResolver().openInputStream(uri);
                     java.io.FileOutputStream out =
                         new java.io.FileOutputStream(tmp)) {

                    if (in == null) {
                        throw new java.io.IOException("stream null");
                    }

                    byte[] buf = new byte[8192];
                    long total = 0;
                    int len;

                    while ((len = in.read(buf)) > 0) {
                        total += len;

                        if (total > MAX_RESTORE_BYTES) {
                            throw new java.io.IOException("terlalu besar");
                        }

                        out.write(buf, 0, len);
                    }
                }

                // 2. Validasi dulu sebelum service dihentikan.
                String err = DatabaseHelper.validateBackupFile(tmp);

                if (err != null) {
                    eval("showToast('" + esc(err) + "', 'error', 'Restore Gagal')");
                    return;
                }

                // 3. Hentikan monitoring supaya tidak menulis saat database diganti.
                stopMonitoringAndWait();

                // 4. Timpa database (otomatis rollback kalau gagal).
                err = db.restoreDatabase(tmp, safety);

                if (err != null) {
                    eval("showToast('" + esc(err) + "', 'error', 'Restore Gagal')");
                    eval("onRestoreDone(false)");
                    return;
                }

                eval("onRestoreDone(true)");

            } catch (java.io.IOException e) {
                eval("showToast('File tidak bisa dibaca atau lebih dari 200 MB.', 'error', 'Restore Gagal')");

            } catch (Exception e) {
                eval("showToast('Restore gagal.', 'error', 'Restore Gagal')");

            } finally {
                tmp.delete();
            }

        }).start();
    }

    private void stopMonitoringAndWait() {

        try {
            if (MonitoringService.isRunning()) {

                ctx.stopService(new Intent(ctx, MonitoringService.class));

                // Tunggu service benar-benar berhenti (maks 3 detik).
                for (int i = 0; i < 30 && MonitoringService.isRunning(); i++) {
                    Thread.sleep(100);
                }
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();

        } catch (Exception ignored) {
        }

        eval("onServiceStatus(false)");
    }

    // ===== SETTING IP LOKAL (dimuat ke UI saat app dibuka / setelah restore) =====

    @JavascriptInterface
    public void getAllowLocalIp() {
        new Thread(() -> {
            boolean allow = db.getSettingInt("allow_local_ip", 0) == 1;

            eval("onAllowLocalIpChanged(" + allow + ")");
        }).start();
    }
}