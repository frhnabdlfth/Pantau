package com.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import org.json.JSONArray;
import org.json.JSONObject;

import javax.net.ssl.SSLException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Native monitoring engine.
 * Menangani penjadwalan dan pemeriksaan jaringan.
 * WebView hanya digunakan sebagai antarmuka pengguna.
 */
public final class MonitorEngine {

    // Batas redirect manual (HttpURLConnection tidak mengikuti HTTP -> HTTPS).
    private static final int MAX_REDIRECTS = 5;

    private final Context context;
    private final DatabaseHelper db;

    private final ScheduledExecutorService ticker =
        Executors.newSingleThreadScheduledExecutor();

    private final ExecutorService workers =
        Executors.newFixedThreadPool(4);

    private final Map<Long, Long> nextRun =
        new ConcurrentHashMap<>();

    private final Map<Long, Boolean> inFlight =
        new ConcurrentHashMap<>();

    private volatile boolean running = false;

    // Hanya diakses dari thread ticker.
    private int flushTick = 0;

    public MonitorEngine(Context context) {
        this.context = context.getApplicationContext();
        this.db = DatabaseHelper.getInstance(this.context);
    }

    // ===== START ENGINE =====

    public synchronized void start() {
        if (running) return;

        running = true;

        ticker.scheduleWithFixedDelay(
            this::scheduleDueMonitors,
            0,
            1,
            TimeUnit.SECONDS
        );
    }

    // ===== STOP ENGINE =====

    public synchronized void stop() {
        running = false;

        ticker.shutdownNow();
        workers.shutdownNow();

        nextRun.clear();
        inFlight.clear();
    }

    // ===== MANUAL CHECK =====

    public void checkNow(long id) {
        if (!running) return;

        if (inFlight.putIfAbsent(id, true) != null) {
            return;
        }

        workers.execute(() -> {
            try {
                performCheck(id);

            } finally {
                inFlight.remove(id);

                nextRun.put(
                    id,
                    System.currentTimeMillis() + 1000L
                );
            }
        });
    }

    // ===== MONITOR SCHEDULER =====

    private void scheduleDueMonitors() {
        if (!running) return;

        // Tiap ~15 detik coba kirim ulang pesan yang tertunda / gagal.
        if (++flushTick % 15 == 0) {
            flushOutboxAsync();
        }

        try {
            JSONArray monitors = db.getEnabledMonitors();

            long now = System.currentTimeMillis();

            java.util.HashSet<Long> active =
                new java.util.HashSet<>();

            for (int i = 0; i < monitors.length(); i++) {

                JSONObject m = monitors.getJSONObject(i);

                long id = m.optLong("id");

                active.add(id);

                Long due = nextRun.get(id);

                if (due == null || now >= due) {

                    if (inFlight.putIfAbsent(id, true) == null) {

                        workers.execute(() -> {
                            try {
                                performCheck(m);

                            } catch (Exception ignored) {
                            } finally {

                                inFlight.remove(id);

                                int interval = Math.max(
                                    30,
                                    m.optInt("interval_seconds", 60)
                                );

                                nextRun.put(
                                    id,
                                    System.currentTimeMillis()
                                        + interval * 1000L
                                );
                            }
                        });
                    }
                }
            }

            // Hapus jadwal monitor yang sudah tidak aktif.
            nextRun.keySet().removeIf(
                id -> !active.contains(id)
            );

        } catch (Exception ignored) {
        }
    }

    // ===== CHECK BY ID =====

    private void performCheck(long id) {
        try {
            JSONArray all = db.getEnabledMonitors();

            for (int i = 0; i < all.length(); i++) {

                JSONObject m = all.getJSONObject(i);

                if (m.optLong("id") == id) {
                    performCheck(m);
                    return;
                }
            }

        } catch (Exception ignored) {
        }
    }

    // ===== MAIN CHECK PROCESS =====

    private void performCheck(JSONObject monitor) {

        long id = monitor.optLong("id");

        // Target IP lokal/privat cukup butuh jaringan aktif (WiFi LAN tanpa
        // internet pun valid). Target publik wajib internet tervalidasi.
        boolean localTarget =
            WebBridge.isPrivateIp(monitor.optString("host", "").trim());

        if (!hasConnectivityFor(localTarget)) {

            db.insertCheckResult(
                id,
                "NO_INTERNET",
                null,
                null,
                "NETWORK_UNAVAILABLE",
                localTarget
                    ? "Perangkat tidak terhubung ke jaringan apa pun."
                    : "Perangkat tidak memiliki koneksi internet tervalidasi."
            );

            return;
        }

        // Status CHECKING hanya ditulis setelah jaringan tersedia.
        db.setMonitorChecking(id);

        // retry_count = jumlah percobaan ulang setelah percobaan pertama (0-10).
        int retries = Math.max(
            0,
            Math.min(10, monitor.optInt("retry_count", 2))
        );

        int timeoutMs = Math.max(
            1000,
            Math.min(
                120,
                monitor.optInt("timeout_seconds", 10)
            ) * 1000
        );

        CheckResult last = null;

        for (int attempt = 0; attempt <= retries; attempt++) {

            last = checkOnce(monitor, timeoutMs);

            if (last.status.equals("UP")
                || last.status.equals("NO_INTERNET")) {
                break;
            }

            if (attempt < retries) {

                try {
                    Thread.sleep(
                        Math.min(1000L, timeoutMs / 4L)
                    );

                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }

                // Periksa ulang koneksi sebelum mencoba kembali.
                if (!hasConnectivityFor(localTarget)) {

                    last = new CheckResult(
                        "NO_INTERNET",
                        null,
                        null,
                        "NETWORK_UNAVAILABLE",
                        "Koneksi internet terputus saat pemeriksaan."
                    );

                    break;
                }
            }
        }

        if (last == null) return;

        // Simpan hasil pemeriksaan.
        db.insertCheckResult(
            id,
            last.status,
            last.responseMs,
            last.httpCode,
            last.errorType,
            last.message
        );

        // ===== DOWN =====

        if ("DOWN".equals(last.status)) {

            db.incrementFailures(id);

            boolean notify =
                monitor.optInt("telegram_enabled", 1) == 1;

            String msg =
                "🔴 DOWN: " + monitor.optString("name") + "\n"
                + "Host: " + monitor.optString("host") + "\n"
                + "Penyebab: " + last.errorType + " - " + last.message + "\n"
                + "Waktu: " + timeNow();

            db.openIncident(
                id,
                last.errorType + ": " + last.message,
                notify ? msg : null
            );

            // Antrean DOWN hanya dibuat sekali per incident (anti-spam),
            // jadi aman langsung di-flush tiap kali DOWN terdeteksi.
            if (notify) flushOutboxAsync();
        }

        // ===== UP =====

        else if ("UP".equals(last.status)) {

            boolean notify =
                monitor.optInt("telegram_enabled", 1) == 1;

            String msg =
                "🟢 PULIH: " + monitor.optString("name") + "\n"
                + "Host: " + monitor.optString("host") + "\n"
                + "Status: UP kembali"
                + (last.responseMs != null
                    ? " (" + last.responseMs + " ms)"
                    : "") + "\n"
                + "Waktu: " + timeNow();

            // Pesan RECOVERY hanya dibuat kalau sebelumnya ada incident OPEN.
            db.closeIncident(id, notify ? msg : null);

            db.resetFailures(id);

            // Flush langsung hanya kalau monitor ini baru pulih dari DOWN.
            // Selain itu cukup flush periodik di scheduler.
            boolean wasDown =
                monitor.optInt("consecutive_failures", 0) > 0
                || "DOWN".equals(monitor.optString("current_status"));

            if (notify && wasDown) flushOutboxAsync();
        }
    }

    private static String timeNow() {
        return new java.text.SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss",
            Locale.US
        ).format(new java.util.Date());
    }

    // ===== KIRIM OUTBOX TELEGRAM =====

    private void flushOutboxAsync() {
        if (!running) return;

        try {
            workers.execute(() -> {
                // Tanpa internet pesan dibiarkan PENDING, tidak dihitung retry.
                if (hasValidatedInternet()) {
                    TelegramManager.flushOutbox(context, db);
                }
            });

        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Engine sedang berhenti.
        }
    }

    // ===== NETWORK CHECK =====

    private CheckResult checkOnce(JSONObject m, int timeoutMs) {

        String type = m.optString(
            "type",
            "HTTPS"
        ).toUpperCase(Locale.ROOT);

        String host = m.optString(
            "host",
            ""
        ).trim();

        long start = System.nanoTime();

        if (host.isEmpty()) {
            return CheckResult.down(
                "INVALID_HOST",
                "Host kosong.",
                elapsed(start)
            );
        }

        try {

            // ===== TCP =====

            if ("TCP".equals(type)) {

                int port = m.optInt("port", -1);

                if (port < 1 || port > 65535) {
                    return CheckResult.down(
                        "INVALID_PORT",
                        "Port TCP tidak valid.",
                        elapsed(start)
                    );
                }

                try (Socket socket = new Socket()) {

                    socket.connect(
                        new java.net.InetSocketAddress(host, port),
                        timeoutMs
                    );
                }

                return CheckResult.up(
                    elapsed(start),
                    null
                );
            }

            // ===== HTTP / HTTPS =====

            int defaultPort =
                "HTTPS".equals(type) ? 443 : 80;

            int port = m.isNull("port")
                ? defaultPort
                : m.optInt("port", defaultPort);

            String scheme =
                "HTTPS".equals(type) ? "https" : "http";

            String expected =
                m.optString("expected_http_status", "200");

            URI current = new URI(
                scheme,
                null,
                host,
                port,
                "/",
                null,
                null
            );

            // Redirect diikuti manual supaya HTTP -> HTTPS (lintas protokol) ikut terbaca.
            // Di setiap hop: kalau kode sudah cocok Expected Status -> UP,
            // kalau redirect -> ikuti, selain itu -> DOWN.
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {

                HttpProbe probe = probeOnce(current, timeoutMs);

                if (expectedStatus(expected, probe.code)) {

                    return CheckResult.up(
                        elapsed(start),
                        probe.code
                    );
                }

                boolean redirect =
                    probe.code == 301
                    || probe.code == 302
                    || probe.code == 303
                    || probe.code == 307
                    || probe.code == 308;

                if (!redirect) {

                    return new CheckResult(
                        "DOWN",
                        elapsed(start),
                        probe.code,
                        "HTTP_STATUS",
                        "HTTP "
                            + probe.code
                            + " tidak sesuai Expected Status "
                            + expected
                            + "."
                    );
                }

                if (probe.location == null || probe.location.isEmpty()) {

                    return new CheckResult(
                        "DOWN",
                        elapsed(start),
                        probe.code,
                        "REDIRECT_ERROR",
                        "HTTP " + probe.code + " tanpa header Location."
                    );
                }

                if (hop == MAX_REDIRECTS) {

                    return new CheckResult(
                        "DOWN",
                        elapsed(start),
                        probe.code,
                        "TOO_MANY_REDIRECTS",
                        "Redirect melebihi " + MAX_REDIRECTS + " kali."
                    );
                }

                URI next = current.resolve(probe.location.trim());

                String nextScheme = next.getScheme();

                if (nextScheme == null
                    || !(nextScheme.equalsIgnoreCase("http")
                        || nextScheme.equalsIgnoreCase("https"))) {

                    return new CheckResult(
                        "DOWN",
                        elapsed(start),
                        probe.code,
                        "REDIRECT_ERROR",
                        "Redirect ke skema yang tidak didukung."
                    );
                }

                current = next;
            }

            // Tidak akan tercapai, loop selalu return.
            return CheckResult.down(
                "TOO_MANY_REDIRECTS",
                "Redirect melebihi batas.",
                elapsed(start)
            );

        } catch (UnknownHostException e) {

            return CheckResult.down(
                "DNS_ERROR",
                "DNS tidak dapat menemukan host.",
                elapsed(start)
            );

        } catch (SocketTimeoutException e) {

            return CheckResult.down(
                "TIMEOUT",
                "Koneksi melewati batas waktu.",
                elapsed(start)
            );

        } catch (SSLException e) {

            return CheckResult.down(
                "TLS_ERROR",
                safeMessage(e),
                elapsed(start)
            );

        } catch (NoRouteToHostException e) {

            // Biasanya terjadi saat HP ada di jaringan lain dari server lokal.
            return CheckResult.down(
                "NO_ROUTE",
                "Tidak ada rute ke host (HP mungkin di jaringan berbeda).",
                elapsed(start)
            );

        } catch (ConnectException e) {

            String em = String.valueOf(e.getMessage())
                .toLowerCase(Locale.ROOT);

            if (em.contains("unreachable")
                || em.contains("no route")) {

                return CheckResult.down(
                    "NO_ROUTE",
                    "Host tidak terjangkau (HP mungkin di jaringan berbeda).",
                    elapsed(start)
                );
            }

            return CheckResult.down(
                "CONNECTION_REFUSED",
                "Koneksi ditolak oleh host/port.",
                elapsed(start)
            );

        } catch (Exception e) {

            return CheckResult.down(
                "CONNECTION_ERROR",
                safeMessage(e),
                elapsed(start)
            );
        }
    }

    // ===== SATU REQUEST HTTP (tanpa auto-redirect) =====

    private static HttpProbe probeOnce(URI uri, int timeoutMs)
        throws Exception {

        HttpURLConnection connection =
            (HttpURLConnection) uri.toURL().openConnection();

        try {

            connection.setRequestMethod("GET");

            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);

            // Redirect ditangani manual di checkOnce().
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);

            connection.setRequestProperty(
                "User-Agent",
                "Pantau-Android-Monitor/1.2"
            );

            connection.setRequestProperty(
                "Connection",
                "close"
            );

            int code = connection.getResponseCode();

            return new HttpProbe(
                code,
                connection.getHeaderField("Location")
            );

        } finally {
            connection.disconnect();
        }
    }

    private static final class HttpProbe {

        final int code;
        final String location;

        HttpProbe(int code, String location) {
            this.code = code;
            this.location = location;
        }
    }

    // ===== EXPECTED HTTP STATUS =====

    private static boolean expectedStatus(
        String expected,
        int actual
    ) {

        if (expected == null || expected.trim().isEmpty()) {
            return actual == 200;
        }

        for (String item : expected.split(",")) {

            String v = item.trim().toLowerCase(Locale.ROOT);

            if (v.equals(String.valueOf(actual))) {
                return true;
            }

            if (v.matches("[1-5]xx")
                && actual / 100 == (v.charAt(0) - '0')) {
                return true;
            }
        }

        return false;
    }

    // ===== INTERNET VALIDATION =====

    private boolean hasValidatedInternet() {

        try {

            ConnectivityManager cm =
                (ConnectivityManager) context.getSystemService(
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

    // Jaringan aktif apa pun (WiFi/Ethernet/VPN/seluler), validasi internet tidak wajib.
    private boolean hasActiveNetwork() {

        try {

            ConnectivityManager cm =
                (ConnectivityManager) context.getSystemService(
                    Context.CONNECTIVITY_SERVICE
                );

            if (cm == null) return false;

            Network network = cm.getActiveNetwork();

            if (network == null) return false;

            return cm.getNetworkCapabilities(network) != null;

        } catch (Exception e) {
            return false;
        }
    }

    private boolean hasConnectivityFor(boolean localTarget) {
        return localTarget
            ? hasActiveNetwork()
            : hasValidatedInternet();
    }

    // ===== RESPONSE TIME =====

    private static long elapsed(long start) {

        return TimeUnit.NANOSECONDS.toMillis(
            System.nanoTime() - start
        );
    }

    // ===== SAFE ERROR MESSAGE =====

    private static String safeMessage(Exception e) {

        String msg = e.getMessage();

        if (msg == null || msg.trim().isEmpty()) {
            return e.getClass().getSimpleName();
        }

        return msg.length() > 180
            ? msg.substring(0, 180)
            : msg;
    }

    // ===== CHECK RESULT =====

    private static final class CheckResult {

        final String status;
        final String errorType;
        final String message;

        final Long responseMs;
        final Integer httpCode;

        CheckResult(
            String s,
            Long r,
            Integer h,
            String e,
            String m
        ) {
            status = s;
            responseMs = r;
            httpCode = h;
            errorType = e;
            message = m;
        }

        static CheckResult up(long ms, Integer code) {

            return new CheckResult(
                "UP",
                ms,
                code,
                null,
                null
            );
        }

        static CheckResult down(
            String type,
            String message,
            long ms
        ) {

            return new CheckResult(
                "DOWN",
                ms,
                null,
                type,
                message
            );
        }
    }
}