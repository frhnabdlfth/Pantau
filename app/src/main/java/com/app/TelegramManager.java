package com.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.SSLException;

/**
 * Semua urusan Telegram ada di sini:
 * - Bot Token disimpan terenkripsi (Android Keystore, AES-GCM) di SharedPreferences,
 *   BUKAN di SQLite, jadi tidak ikut ter-backup database.
 * - Kirim pesan lewat Telegram Bot API.
 * - Kirim antrean notification_outbox (DOWN / RECOVERY) dengan retry + backoff.
 *
 * Token tidak boleh masuk log, toast, atau pesan error.
 */
public final class TelegramManager {

    // ===== HASIL PANGGILAN API =====

    public static final class Result {
        public final boolean ok;
        public final int httpCode;
        public final String message;      // Pesan aman (tanpa token) untuk ditampilkan ke user
        public final int retryAfterSec;   // Dari HTTP 429, 0 kalau tidak ada

        Result(boolean ok, int httpCode, String message, int retryAfterSec) {
            this.ok = ok;
            this.httpCode = httpCode;
            this.message = message;
            this.retryAfterSec = retryAfterSec;
        }
    }

    private static final String API_BASE = "https://api.telegram.org/bot";
    private static final String PREFS_NAME = "pantau_secure";
    private static final String PREF_TOKEN = "tg_token_enc";
    private static final String KEY_ALIAS = "pantau_telegram_key";
    private static final String SETTING_CHAT_ID = "telegram_chat_id";

    private static final int TIMEOUT_MS = 10000;

    // Percobaan ulang maksimum per pesan outbox, setelah itu ditandai FAILED.
    private static final int MAX_RETRY = 5;

    // Pesan PENDING yang lebih tua dari ini dibuang (status FAILED) supaya
    // tidak ada notifikasi basi yang tiba-tiba terkirim berjam-jam kemudian.
    private static final long OUTBOX_MAX_AGE_SEC = 3L * 3600L;

    private static final Pattern TOKEN_PATTERN =
        Pattern.compile("^\\d{3,}:[A-Za-z0-9_-]{20,}$");

    // Chat ID numerik (grup biasanya negatif) atau @username channel.
    private static final Pattern CHAT_ID_PATTERN =
        Pattern.compile("^(-?\\d{3,20}|@[A-Za-z0-9_]{5,32})$");

    // Cegah dua flush outbox berjalan bersamaan (hindari pesan dobel).
    private static final AtomicBoolean FLUSHING = new AtomicBoolean(false);

    private TelegramManager() {}

    // ===== VALIDASI INPUT =====

    public static boolean isValidToken(String token) {
        return token != null && TOKEN_PATTERN.matcher(token).matches();
    }

    public static boolean isValidChatId(String chatId) {
        return chatId != null && CHAT_ID_PATTERN.matcher(chatId).matches();
    }

    // ===== PENYIMPANAN TOKEN (KEYSTORE) =====

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);

        if (ks.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry e = ks.getEntry(KEY_ALIAS, null);

            if (e instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) e).getSecretKey();
            }
        }

        KeyGenerator kg = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        );

        kg.init(
            new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        );

        return kg.generateKey();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // Enkripsi token lalu simpan sebagai "iv:ciphertext" (Base64).
    public static void saveToken(Context ctx, String token) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());

        byte[] iv = cipher.getIV();
        byte[] enc = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));

        String stored =
            Base64.encodeToString(iv, Base64.NO_WRAP)
            + ":"
            + Base64.encodeToString(enc, Base64.NO_WRAP);

        // commit() supaya benar-benar tertulis sebelum lanjut.
        if (!prefs(ctx).edit().putString(PREF_TOKEN, stored).commit()) {
            throw new IllegalStateException("Gagal menulis token.");
        }
    }

    // Mengembalikan null kalau belum ada token atau gagal didekripsi
    // (misalnya key Keystore hilang setelah perubahan keamanan perangkat).
    public static String loadToken(Context ctx) {
        try {
            String stored = prefs(ctx).getString(PREF_TOKEN, null);

            if (stored == null) return null;

            String[] parts = stored.split(":");

            if (parts.length != 2) return null;

            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] enc = Base64.decode(parts[1], Base64.NO_WRAP);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                new GCMParameterSpec(128, iv)
            );

            return new String(cipher.doFinal(enc), StandardCharsets.UTF_8);

        } catch (Exception e) {
            return null;
        }
    }

    public static boolean hasToken(Context ctx) {
        return loadToken(ctx) != null;
    }

    public static String getChatId(DatabaseHelper db) {
        String v = db.getSetting(SETTING_CHAT_ID, "");
        return v == null ? "" : v.trim();
    }

    public static void setChatId(DatabaseHelper db, String chatId) {
        db.setSetting(SETTING_CHAT_ID, chatId);
    }

    public static boolean isConfigured(Context ctx, DatabaseHelper db) {
        return hasToken(ctx) && !getChatId(db).isEmpty();
    }

    // ===== PANGGILAN API =====

    // Cek token valid. Kalau berhasil, message berisi @username bot.
    public static Result getMe(String token) {
        return call(token, "getMe", null);
    }

    public static Result sendMessage(String token, String chatId, String text) {
        try {
            String body =
                "chat_id=" + URLEncoder.encode(chatId, "UTF-8")
                + "&text=" + URLEncoder.encode(text, "UTF-8")
                + "&disable_web_page_preview=true";

            return call(token, "sendMessage", body);

        } catch (Exception e) {
            return new Result(false, 0, "Gagal menyusun pesan.", 0);
        }
    }

    // Kirim pesan tes pakai konfigurasi yang tersimpan.
    public static Result sendTest(Context ctx, DatabaseHelper db) {
        String token = loadToken(ctx);
        String chatId = getChatId(db);

        if (token == null || chatId.isEmpty()) {
            return new Result(
                false, 0,
                "Bot Token / Chat ID belum disimpan.", 0
            );
        }

        String text =
            "✅ Pantau: test notifikasi berhasil.\n"
            + "Waktu: " + timeNow();

        return sendMessage(token, chatId, text);
    }

    private static String timeNow() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(new Date());
    }

    // POST form (kalau body != null) atau GET. Pesan error TIDAK pernah
    // memakai e.getMessage() karena bisa memuat URL yang berisi token.
    private static Result call(String token, String method, String body) {
        HttpURLConnection conn = null;

        try {
            URL url = new URL(API_BASE + token + "/" + method);

            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", "Pantau-Android/1.0");

            if (body != null) {
                byte[] data = body.getBytes(StandardCharsets.UTF_8);

                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(data.length);
                conn.setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8"
                );

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(data);
                }

            } else {
                conn.setRequestMethod("GET");
            }

            int code = conn.getResponseCode();

            InputStream is = code >= 400
                ? conn.getErrorStream()
                : conn.getInputStream();

            String resp = readAll(is);

            return parse(code, resp, token);

        } catch (UnknownHostException e) {
            return new Result(false, 0,
                "Tidak bisa menjangkau Telegram (DNS / internet).", 0);

        } catch (SocketTimeoutException e) {
            return new Result(false, 0,
                "Timeout saat menghubungi Telegram.", 0);

        } catch (SSLException e) {
            return new Result(false, 0,
                "Gagal koneksi aman ke Telegram (TLS).", 0);

        } catch (Exception e) {
            return new Result(false, 0,
                "Gagal menghubungi Telegram.", 0);

        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";

        try (InputStream in = is;
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {

            byte[] buf = new byte[2048];
            int n;
            int total = 0;

            // Batasi 64 KB, respons Telegram kecil.
            while ((n = in.read(buf)) != -1 && total < 65536) {
                out.write(buf, 0, n);
                total += n;
            }

            return out.toString("UTF-8");
        }
    }

    private static Result parse(int code, String resp, String token) {
        boolean ok = false;
        String desc = "";
        int retryAfter = 0;
        String username = "";
        long migrateTo = 0;

        try {
            JSONObject j = new JSONObject(resp);

            ok = j.optBoolean("ok", false);
            desc = j.optString("description", "");

            JSONObject params = j.optJSONObject("parameters");

            if (params != null) {
                retryAfter = params.optInt("retry_after", 0);
                migrateTo = params.optLong("migrate_to_chat_id", 0);
            }

            JSONObject r = j.optJSONObject("result");

            if (r != null) {
                username = r.optString("username", "");
            }

        } catch (Exception ignored) {
            // Respons bukan JSON, ditangani lewat kode HTTP di bawah.
        }

        if (ok && code == 200) {
            return new Result(
                true, code,
                username.isEmpty() ? "OK" : "@" + username,
                0
            );
        }

        return new Result(
            false, code,
            friendlyError(code, desc, migrateTo, token),
            retryAfter
        );
    }

    private static String friendlyError(
        int code,
        String desc,
        long migrateTo,
        String token
    ) {
        String d = desc == null ? "" : desc.toLowerCase(Locale.ROOT);

        if (code == 401 || code == 404) {
            return "Bot Token salah atau sudah di-revoke.";
        }

        if (code == 403) {
            // Chat belum pernah /start ke bot yang tokennya dipakai.
            if (d.contains("initiate")) {
                return "Chat ini belum /start ke bot yang tokennya dipakai. "
                    + "Buka bot dengan username sesuai token lalu kirim /start.";
            }

            if (d.contains("blocked by the user")) {
                return "Bot diblokir oleh user pemilik Chat ID ini.";
            }

            if (d.contains("kicked") || d.contains("removed")) {
                return "Bot dikeluarkan dari grup / channel ini.";
            }

            // Alasan lain: tampilkan pesan asli dari Telegram supaya jelas.
            return "Telegram menolak (403): " + sanitize(desc, token);
        }

        if (code == 429) {
            return "Kena rate limit Telegram, nanti dicoba lagi.";
        }

        if (code == 400) {
            if (migrateTo != 0) {
                return "Grup sudah jadi supergroup. Pakai Chat ID baru: "
                    + migrateTo;
            }

            if (d.contains("chat not found")) {
                return "Chat ID tidak ditemukan. Pastikan bot sudah di-/start "
                    + "atau dimasukkan ke grup.";
            }
        }

        return "Telegram menolak (HTTP " + code + "): " + sanitize(desc, token);
    }

    // Buang karakter yang bisa merusak toast (HTML/JS) dan pastikan
    // token tidak ikut bocor ke pesan.
    public static String sanitize(String s, String token) {
        if (s == null) return "";

        String out = s;

        if (token != null && !token.isEmpty()) {
            out = out.replace(token, "***");
        }

        out = out.replaceAll("[<>&'\"\\\\\\r\\n]", " ").trim();

        return out.length() > 120 ? out.substring(0, 120) : out;
    }

    // ===== OUTBOX =====

    // Panggil setelah konfigurasi / test berhasil agar notif gagal yang masih baru dikirim ulang.
    public static void requeueRecentFailed(DatabaseHelper db) {
        db.requeueFailedOutbox(OUTBOX_MAX_AGE_SEC);
    }

    // Jeda sebelum percobaan ke-n: 30 dtk, 1 mnt, 2 mnt, 5 mnt, 10 mnt.
    private static long backoffSeconds(int retry) {
        switch (retry) {
            case 1:  return 30;
            case 2:  return 60;
            case 3:  return 120;
            case 4:  return 300;
            default: return 600;
        }
    }

    /**
     * Kirim pesan PENDING di notification_outbox.
     * Dipanggil dari thread background. Aman dipanggil berulang:
     * kalau sudah ada flush berjalan, panggilan ini langsung keluar.
     * Kalau token / chat id belum ada, pesan dibiarkan PENDING.
     */
    public static void flushOutbox(Context ctx, DatabaseHelper db) {
        if (!FLUSHING.compareAndSet(false, true)) return;

        try {
            // Buang pesan basi dulu.
            db.expireOldOutbox(OUTBOX_MAX_AGE_SEC);

            JSONArray pending = db.getPendingOutbox(10);

            if (pending.length() == 0) return;

            String token = loadToken(ctx);
            String chatId = getChatId(db);

            if (token == null || chatId.isEmpty()) return;

            for (int i = 0; i < pending.length(); i++) {
                JSONObject row = pending.getJSONObject(i);

                long id = row.getLong("id");
                int retry = row.optInt("retry_count", 0);

                Result r = sendMessage(
                    token,
                    chatId,
                    row.optString("message", "")
                );

                // Catat hasil kirim terakhir supaya bisa dilihat di Settings.
                db.setSetting(
                    "telegram_last_send",
                    timeNow() + (r.ok ? " - terkirim" : " - gagal: " + r.message)
                );

                if (r.ok) {
                    db.markOutboxSent(id);
                    continue;
                }

                int nextRetry = retry + 1;

                long delay = r.retryAfterSec > 0
                    ? Math.min(r.retryAfterSec + 1L, 3600L)
                    : backoffSeconds(nextRetry);

                db.scheduleOutboxRetry(id, nextRetry, delay, MAX_RETRY);

                // Kena rate limit atau token ditolak: berhenti, jangan
                // menghajar API dengan pesan sisanya.
                if (r.httpCode == 429
                    || r.httpCode == 401
                    || r.httpCode == 404) {
                    break;
                }
            }

        } catch (Exception ignored) {
        } finally {
            FLUSHING.set(false);
        }
    }
}
