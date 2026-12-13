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

    public WebBridge(Context ctx, WebView webView) {
        this.ctx = ctx.getApplicationContext();
        this.webView = webView;
        this.db = new DatabaseHelper(this.ctx);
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

        if (host.equals("127.0.0.1")
            || host.equalsIgnoreCase("localhost")) {
            return true;
        }

        if (!IP_PATTERN.matcher(host).matches()) {
            return false;
        }

        String[] p = host.split("\\.");

        int a = Integer.parseInt(p[0]);
        int b = Integer.parseInt(p[1]);

        if (a == 10) return true;

        if (a == 172 && b >= 16 && b <= 31) {
            return true;
        }

        return a == 192 && b == 168;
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
            int retry = j.optInt("retry_count", 0);

            if (interval < 30 || interval > 86400) {
                return false;
            }

            if (timeout < 1 || timeout > 120) {
                return false;
            }

            if (retry < 1 || retry > 10) {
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

    @JavascriptInterface
    public void saveTelegramConfig(String jsonStr) {
        // Token tidak boleh dikirim kembali ke JavaScript atau ditulis ke log.
        new Thread(() -> {
            try {
                JSONObject j = new JSONObject(jsonStr);

                String chatId = j.optString("chat_id", "").trim();
                String token = j.optString("bot_token", "").trim();

                if (token.isEmpty() || chatId.isEmpty()) {
                    eval("showToast('Bot Token dan Chat ID wajib diisi.')");
                    return;
                }

                // TODO:
                // Implementasikan penyimpanan token menggunakan Android Keystore.
                // Jangan menyimpan token secara plaintext.

                eval("showToast('Konfigurasi Telegram diterima.')");

            } catch (Exception e) {
                eval("showToast('Gagal simpan Telegram.')");
            }
        }).start();
    }

    @JavascriptInterface
    public void testTelegram() {
        // TODO:
        // Implementasikan pengiriman test melalui TelegramManager.
        eval("showToast('Test Telegram belum diimplementasikan.')");
    }

    // ===== MONITORING SERVICE =====

    @JavascriptInterface
    public void startService() {
        try {
            Intent intent = new Intent(ctx, MonitoringService.class);

            intent.setAction(MonitoringService.ACTION_START);

            ContextCompat.startForegroundService(ctx, intent);

            eval("onServiceStatus(true)");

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
            try {
                java.io.File downloadDir =
                    android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    );

                java.io.File pantauDir =
                    new java.io.File(downloadDir, "Pantau");

                if (!pantauDir.exists() && !pantauDir.mkdirs()) {
                    eval("showToast('Gagal membuat folder backup.', 'error')");
                    return;
                }

                String name =
                    "pantau-backup-"
                    + new java.text.SimpleDateFormat(
                        "yyyyMMdd-HHmmss",
                        java.util.Locale.US
                    ).format(new java.util.Date())
                    + ".db";

                java.io.File dest = new java.io.File(pantauDir, name);

                boolean ok = db.backupDatabase(dest);

                if (ok) {
                    eval(
                        "showToast('Backup berhasil: "
                        + name
                        + ". Token Telegram tidak ikut ter-backup.', "
                        + "'success', 'Backup Berhasil')"
                    );

                } else {
                    eval("showToast('Backup gagal. Coba lagi.', 'error')");
                }

            } catch (Exception e) {
                eval("showToast('Backup gagal.', 'error')");
            }
        }).start();
    }
}