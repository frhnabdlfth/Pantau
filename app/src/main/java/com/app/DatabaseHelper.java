package com.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

public class DatabaseHelper extends SQLiteOpenHelper {

    public static final int DATABASE_VERSION = 1;
    public static final String DATABASE_NAME = "pantau.db";

    // Singleton: engine dan bridge harus memakai satu instance yang sama,
    // supaya `synchronized` benar-benar melindungi semua akses database.
    private static volatile DatabaseHelper instance;

    public static DatabaseHelper getInstance(Context ctx) {
        DatabaseHelper local = instance;

        if (local == null) {
            synchronized (DatabaseHelper.class) {
                local = instance;

                if (local == null) {
                    local = new DatabaseHelper(ctx.getApplicationContext());
                    instance = local;
                }
            }
        }

        return local;
    }

    private final Context appContext;

    private DatabaseHelper(Context ctx) {
        super(ctx, DATABASE_NAME, null, DATABASE_VERSION);
        this.appContext = ctx.getApplicationContext();
    }

    private static String now() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date());
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        // Foreign key wajib aktif agar ON DELETE CASCADE berjalan.
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {

        // ===== MONITORS =====
        db.execSQL(
            "CREATE TABLE monitors (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "name TEXT NOT NULL," +
            "host TEXT NOT NULL," +
            "type TEXT NOT NULL CHECK(type IN ('HTTP','HTTPS','TCP'))," +
            "port INTEGER," +
            "interval_seconds INTEGER NOT NULL DEFAULT 60," +
            "timeout_seconds INTEGER NOT NULL DEFAULT 10," +
            "retry_count INTEGER NOT NULL DEFAULT 2," +
            "expected_http_status TEXT NOT NULL DEFAULT '200'," +
            "current_status TEXT NOT NULL DEFAULT 'UNKNOWN' CHECK(current_status IN ('UP','DOWN','UNKNOWN','CHECKING','NO_INTERNET','SERVICE_OFF'))," +
            "consecutive_failures INTEGER NOT NULL DEFAULT 0," +
            "last_checked_at TEXT," +
            "telegram_enabled INTEGER NOT NULL DEFAULT 1," +
            "is_enabled INTEGER NOT NULL DEFAULT 1," +
            "created_at TEXT NOT NULL," +
            "updated_at TEXT NOT NULL" +
            ")"
        );

        // ===== CHECK HISTORY =====
        db.execSQL(
            "CREATE TABLE check_history (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "monitor_id INTEGER NOT NULL REFERENCES monitors(id) ON DELETE CASCADE," +
            "status TEXT NOT NULL," +
            "response_time_ms INTEGER," +
            "http_status_code INTEGER," +
            "error_type TEXT," +
            "error_message TEXT," +
            "checked_at TEXT NOT NULL" +
            ")"
        );

        // ===== INCIDENTS =====
        db.execSQL(
            "CREATE TABLE incidents (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "monitor_id INTEGER NOT NULL REFERENCES monitors(id) ON DELETE CASCADE," +
            "started_at TEXT NOT NULL," +
            "resolved_at TEXT," +
            "status TEXT NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','RESOLVED'))," +
            "reason TEXT" +
            ")"
        );

        // ===== APP SETTINGS =====
        // Token Telegram tidak disimpan di tabel ini.
        db.execSQL(
            "CREATE TABLE app_settings (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "setting_key TEXT UNIQUE NOT NULL," +
            "setting_value TEXT," +
            "updated_at TEXT NOT NULL" +
            ")"
        );

        // ===== NOTIFICATION OUTBOX =====
        db.execSQL(
            "CREATE TABLE notification_outbox (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "incident_id INTEGER REFERENCES incidents(id) ON DELETE SET NULL," +
            "monitor_id INTEGER NOT NULL REFERENCES monitors(id) ON DELETE CASCADE," +
            "notification_type TEXT NOT NULL CHECK(notification_type IN ('DOWN','RECOVERY','TEST'))," +
            "message TEXT NOT NULL," +
            "status TEXT NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','SENT','FAILED'))," +
            "retry_count INTEGER NOT NULL DEFAULT 0," +
            "next_attempt_at TEXT," +
            "created_at TEXT NOT NULL," +
            "sent_at TEXT" +
            ")"
        );

        // ===== INDEX =====
        db.execSQL("CREATE INDEX idx_history_monitor_time ON check_history(monitor_id, checked_at)");
        db.execSQL("CREATE INDEX idx_incidents_monitor_status ON incidents(monitor_id, status)");
        db.execSQL("CREATE INDEX idx_outbox_status_next ON notification_outbox(status, next_attempt_at)");
        db.execSQL("CREATE INDEX idx_monitors_enabled ON monitors(is_enabled)");

        // ===== DEFAULT SETTINGS =====
        ContentValues v = new ContentValues();
        String t = now();

        v.put("setting_key", "allow_local_ip");
        v.put("setting_value", "0");
        v.put("updated_at", t);
        db.insert("app_settings", null, v);

        v.clear();
        v.put("setting_key", "default_interval");
        v.put("setting_value", "60");
        v.put("updated_at", t);
        db.insert("app_settings", null, v);

        v.clear();
        v.put("setting_key", "retention_days");
        v.put("setting_value", "30");
        v.put("updated_at", t);
        db.insert("app_settings", null, v);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Jangan DROP database tanpa migrasi.
        // Migrasi versi berikutnya ditambahkan secara bertahap.
        if (oldVersion < 1) {
            onCreate(db);
        }
    }

    // =========================================================
    // SETTINGS
    // =========================================================

    public synchronized void setSetting(String key, String value) {
        SQLiteDatabase db = getWritableDatabase();

        ContentValues v = new ContentValues();
        v.put("setting_key", key);
        v.put("setting_value", value);
        v.put("updated_at", now());

        int updated = db.update(
            "app_settings",
            v,
            "setting_key = ?",
            new String[]{key}
        );

        if (updated == 0) {
            db.insert("app_settings", null, v);
        }
    }

    public synchronized String getSetting(String key, String def) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = null;

        try {
            c = db.query(
                "app_settings",
                new String[]{"setting_value"},
                "setting_key = ?",
                new String[]{key},
                null,
                null,
                null
            );

            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }

            return def;

        } finally {
            if (c != null) c.close();
        }
    }

    public synchronized int getSettingInt(String key, int def) {
        try {
            return Integer.parseInt(getSetting(key, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    // =========================================================
    // MONITORS - CRUD
    // =========================================================

    public synchronized long insertMonitor(JSONObject j) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        String t = now();

        v.put("name", j.optString("name", "").trim());
        v.put("host", j.optString("host", "").trim());
        v.put("type", j.optString("type", "HTTPS"));

        if (!j.isNull("port")) {
            v.put("port", j.optInt("port"));
        } else {
            v.putNull("port");
        }

        v.put("interval_seconds", j.optInt("interval_seconds", 60));
        v.put("timeout_seconds", j.optInt("timeout_seconds", 10));
        v.put("retry_count", j.optInt("retry_count", 2));
        v.put("expected_http_status", j.optString("expected_http_status", "200"));
        v.put("telegram_enabled", j.optInt("telegram_enabled", 1));
        v.put("current_status", "UNKNOWN");
        v.put("consecutive_failures", 0);
        v.put("is_enabled", 1);
        v.put("created_at", t);
        v.put("updated_at", t);

        return db.insertOrThrow("monitors", null, v);
    }

    public synchronized void updateMonitor(JSONObject j) {
        if (!j.has("id")) return;

        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("name", j.optString("name", "").trim());
        v.put("host", j.optString("host", "").trim());
        v.put("type", j.optString("type", "HTTPS"));

        if (!j.isNull("port")) {
            v.put("port", j.optInt("port"));
        } else {
            v.putNull("port");
        }

        v.put("interval_seconds", j.optInt("interval_seconds", 60));
        v.put("timeout_seconds", j.optInt("timeout_seconds", 10));
        v.put("retry_count", j.optInt("retry_count", 2));
        v.put("expected_http_status", j.optString("expected_http_status", "200"));
        v.put("telegram_enabled", j.optInt("telegram_enabled", 1));
        v.put("updated_at", now());

        db.update(
            "monitors",
            v,
            "id = ?",
            new String[]{String.valueOf(j.optLong("id"))}
        );
    }

    public synchronized void deleteMonitor(long id) {
        SQLiteDatabase db = getWritableDatabase();

        // Foreign key CASCADE menghapus history, incidents, dan outbox.
        db.delete(
            "monitors",
            "id = ?",
            new String[]{String.valueOf(id)}
        );
    }

    public synchronized void setMonitorEnabled(long id, boolean enabled) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("is_enabled", enabled ? 1 : 0);
        v.put("updated_at", now());

        db.update(
            "monitors",
            v,
            "id = ?",
            new String[]{String.valueOf(id)}
        );
    }

    // Dipakai WebBridge.getMonitors().
    // Menghasilkan JSON yang dibaca pantau.html.
    public synchronized String getMonitorsJson() {
        SQLiteDatabase db = getReadableDatabase();
        JSONArray arr = new JSONArray();
        Cursor c = null;

        try {
            c = db.query(
                "monitors",
                null,
                null,
                null,
                null,
                null,
                "created_at ASC"
            );

            if (c != null) {
                while (c.moveToNext()) {
                    JSONObject o = new JSONObject();

                    o.put("id", c.getLong(c.getColumnIndexOrThrow("id")));
                    o.put("name", c.getString(c.getColumnIndexOrThrow("name")));
                    o.put("host", c.getString(c.getColumnIndexOrThrow("host")));
                    o.put("type", c.getString(c.getColumnIndexOrThrow("type")));
                    if (!c.isNull(c.getColumnIndexOrThrow("port"))) {
                        o.put("port", c.getInt(c.getColumnIndexOrThrow("port")));
                    } else {
                        o.put("port", JSONObject.NULL);
                    }

                    o.put("interval_seconds", c.getInt(c.getColumnIndexOrThrow("interval_seconds")));
                    o.put("timeout_seconds", c.getInt(c.getColumnIndexOrThrow("timeout_seconds")));
                    o.put("retry_count", c.getInt(c.getColumnIndexOrThrow("retry_count")));
                    o.put("expected_http_status", c.getString(c.getColumnIndexOrThrow("expected_http_status")));
                    o.put("current_status", c.getString(c.getColumnIndexOrThrow("current_status")));
                    o.put("consecutive_failures", c.getInt(c.getColumnIndexOrThrow("consecutive_failures")));
                    o.put("telegram_enabled", c.getInt(c.getColumnIndexOrThrow("telegram_enabled")));
                    o.put("is_enabled", c.getInt(c.getColumnIndexOrThrow("is_enabled")));

                    // Response time terakhir diambil dari history.
                    o.put("response_time_ms", getLastResponseTime(db, o.optLong("id")));

                    o.put(
                        "last_checked_at",
                        c.isNull(c.getColumnIndexOrThrow("last_checked_at"))
                            ? JSONObject.NULL
                            : c.getString(c.getColumnIndexOrThrow("last_checked_at"))
                    );

                    arr.put(o);
                }
            }
        } catch (Exception e) {
            // Jangan membuat UI crash karena kesalahan pembacaan database.
        } finally {
            if (c != null) c.close();
        }

        return arr.toString();
    }

    private long getLastResponseTime(SQLiteDatabase db, long monitorId) {
        Cursor c = null;

        try {
            c = db.query(
                "check_history",
                new String[]{"response_time_ms"},
                "monitor_id = ?",
                new String[]{String.valueOf(monitorId)},
                null,
                null,
                "checked_at DESC",
                "1"
            );

            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }

            return -1;

        } finally {
            if (c != null) c.close();
        }
    }

    // Mengambil monitor yang aktif saja untuk MonitorEngine.
    public synchronized JSONArray getEnabledMonitors() {
        SQLiteDatabase db = getReadableDatabase();
        JSONArray arr = new JSONArray();
        Cursor c = null;

        try {
            c = db.query(
                "monitors",
                null,
                "is_enabled = 1",
                null,
                null,
                null,
                "id ASC"
            );

            while (c != null && c.moveToNext()) {
                JSONObject o = new JSONObject();

                o.put("id", c.getLong(c.getColumnIndexOrThrow("id")));
                o.put("name", c.getString(c.getColumnIndexOrThrow("name")));
                o.put("host", c.getString(c.getColumnIndexOrThrow("host")));
                o.put("type", c.getString(c.getColumnIndexOrThrow("type")));

                o.put(
                    "port",
                    c.isNull(c.getColumnIndexOrThrow("port"))
                        ? JSONObject.NULL
                        : c.getInt(c.getColumnIndexOrThrow("port"))
                );

                o.put("interval_seconds", c.getInt(c.getColumnIndexOrThrow("interval_seconds")));
                o.put("timeout_seconds", c.getInt(c.getColumnIndexOrThrow("timeout_seconds")));
                o.put("retry_count", c.getInt(c.getColumnIndexOrThrow("retry_count")));
                o.put("expected_http_status", c.getString(c.getColumnIndexOrThrow("expected_http_status")));
                o.put("current_status", c.getString(c.getColumnIndexOrThrow("current_status")));
                o.put("consecutive_failures", c.getInt(c.getColumnIndexOrThrow("consecutive_failures")));
                o.put("telegram_enabled", c.getInt(c.getColumnIndexOrThrow("telegram_enabled")));

                arr.put(o);
            }

        } catch (Exception e) {
            // Abaikan kesalahan pembacaan.
        } finally {
            if (c != null) c.close();
        }

        return arr;
    }

    public synchronized void setMonitorChecking(long monitorId) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("current_status", "CHECKING");
        v.put("updated_at", now());

        db.update(
            "monitors",
            v,
            "id = ? AND is_enabled = 1",
            new String[]{String.valueOf(monitorId)}
        );
    }

    // =========================================================
    // CHECK HISTORY
    // =========================================================

    // Dipanggil MonitorEngine setelah pemeriksaan selesai.
    public synchronized void insertCheckResult(
        long monitorId,
        String status,
        Long responseTimeMs,
        Integer httpCode,
        String errorType,
        String errorMsg
    ) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();

        try {
            ContentValues v = new ContentValues();

            v.put("monitor_id", monitorId);
            v.put("status", status);

            if (responseTimeMs != null) {
                v.put("response_time_ms", responseTimeMs);
            }

            if (httpCode != null) {
                v.put("http_status_code", httpCode);
            }

            v.put("error_type", errorType);
            v.put("error_message", errorMsg);
            v.put("checked_at", now());

            db.insertOrThrow("check_history", null, v);

            // Update waktu pemeriksaan terakhir.
            ContentValues m = new ContentValues();

            m.put("last_checked_at", now());
            m.put("updated_at", now());

            // NO_INTERNET dan UNKNOWN tidak boleh menimpa
            // status monitor terakhir yang valid.
            if (!"NO_INTERNET".equals(status) &&
                !"UNKNOWN".equals(status)) {

                m.put("current_status", status);
            }

            db.update(
                "monitors",
                m,
                "id = ?",
                new String[]{String.valueOf(monitorId)}
            );

            db.setTransactionSuccessful();

        } finally {
            db.endTransaction();
        }
    }

    public synchronized String getHistoryJson(long monitorId) {
        SQLiteDatabase db = getReadableDatabase();
        JSONArray arr = new JSONArray();
        Cursor c = null;

        try {
            c = db.query(
                "check_history",
                null,
                "monitor_id = ?",
                new String[]{String.valueOf(monitorId)},
                null,
                null,
                "checked_at DESC",
                "100"
            );

            while (c != null && c.moveToNext()) {
                JSONObject o = new JSONObject();

                o.put("id", c.getLong(c.getColumnIndexOrThrow("id")));
                o.put("status", c.getString(c.getColumnIndexOrThrow("status")));

                o.put(
                    "response_time_ms",
                    c.isNull(c.getColumnIndexOrThrow("response_time_ms"))
                        ? JSONObject.NULL
                        : c.getLong(c.getColumnIndexOrThrow("response_time_ms"))
                );

                o.put(
                    "http_status_code",
                    c.isNull(c.getColumnIndexOrThrow("http_status_code"))
                        ? JSONObject.NULL
                        : c.getInt(c.getColumnIndexOrThrow("http_status_code"))
                );

                o.put(
                    "error_type",
                    c.isNull(c.getColumnIndexOrThrow("error_type"))
                        ? JSONObject.NULL
                        : c.getString(c.getColumnIndexOrThrow("error_type"))
                );

                o.put("checked_at", c.getString(c.getColumnIndexOrThrow("checked_at")));

                arr.put(o);
            }

        } catch (Exception e) {
            // Abaikan kesalahan pembacaan history.
        } finally {
            if (c != null) c.close();
        }

        return arr.toString();
    }

    // =========================================================
    // INCIDENTS + NOTIFICATION OUTBOX
    // =========================================================

    // Dipanggil ketika monitor berubah dari UP menjadi DOWN.
    // Pembuatan incident dan antrean notifikasi dilakukan atomik.
    public synchronized long openIncident(
        long monitorId,
        String reason,
        String telegramMessage
    ) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();

        try {
            Cursor c = db.query(
                "incidents",
                new String[]{"id"},
                "monitor_id = ? AND status = 'OPEN'",
                new String[]{String.valueOf(monitorId)},
                null,
                null,
                null
            );

            long incidentId;

            if (c != null && c.moveToFirst()) {
                incidentId = c.getLong(0);
                c.close();

            } else {
                if (c != null) c.close();

                ContentValues v = new ContentValues();

                v.put("monitor_id", monitorId);
                v.put("started_at", now());
                v.put("status", "OPEN");
                v.put("reason", reason);

                incidentId = db.insertOrThrow("incidents", null, v);
            }

            // Antrean notifikasi DOWN hanya dibuat satu kali.
            if (telegramMessage != null) {
                Cursor c2 = db.query(
                    "notification_outbox",
                    new String[]{"id"},
                    "incident_id = ? AND notification_type = 'DOWN'",
                    new String[]{String.valueOf(incidentId)},
                    null,
                    null,
                    null
                );

                boolean exists = c2 != null && c2.moveToFirst();

                if (c2 != null) c2.close();

                if (!exists) {
                    ContentValues o = new ContentValues();

                    o.put("incident_id", incidentId);
                    o.put("monitor_id", monitorId);
                    o.put("notification_type", "DOWN");
                    o.put("message", telegramMessage);
                    o.put("status", "PENDING");
                    o.put("retry_count", 0);
                    o.put("created_at", now());

                    db.insertOrThrow("notification_outbox", null, o);
                }
            }

            // Update monitor menjadi DOWN.
            ContentValues m = new ContentValues();

            m.put("current_status", "DOWN");
            m.put("updated_at", now());

            db.update(
                "monitors",
                m,
                "id = ?",
                new String[]{String.valueOf(monitorId)}
            );

            db.setTransactionSuccessful();
            return incidentId;

        } finally {
            db.endTransaction();
        }
    }

    public synchronized void closeIncident(
        long monitorId,
        String telegramMessage
    ) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();

        try {
            Cursor c = db.query(
                "incidents",
                new String[]{"id"},
                "monitor_id = ? AND status = 'OPEN'",
                new String[]{String.valueOf(monitorId)},
                null,
                null,
                null
            );

            long incidentId = -1;

            if (c != null && c.moveToFirst()) {
                incidentId = c.getLong(0);
            }

            if (c != null) c.close();

            if (incidentId != -1) {
                ContentValues v = new ContentValues();

                v.put("resolved_at", now());
                v.put("status", "RESOLVED");

                db.update(
                    "incidents",
                    v,
                    "id = ?",
                    new String[]{String.valueOf(incidentId)}
                );

                // Notifikasi recovery hanya dibuat jika sebelumnya
                // benar-benar ada incident OPEN.
                if (telegramMessage != null) {
                    ContentValues o = new ContentValues();

                    o.put("incident_id", incidentId);
                    o.put("monitor_id", monitorId);
                    o.put("notification_type", "RECOVERY");
                    o.put("message", telegramMessage);
                    o.put("status", "PENDING");
                    o.put("retry_count", 0);
                    o.put("created_at", now());

                    db.insertOrThrow("notification_outbox", null, o);
                }
            }

            ContentValues m = new ContentValues();

            m.put("current_status", "UP");
            m.put("consecutive_failures", 0);
            m.put("updated_at", now());

            db.update(
                "monitors",
                m,
                "id = ?",
                new String[]{String.valueOf(monitorId)}
            );

            db.setTransactionSuccessful();

        } finally {
            db.endTransaction();
        }
    }

    public synchronized void incrementFailures(long monitorId) {
        SQLiteDatabase db = getWritableDatabase();

        db.execSQL(
            "UPDATE monitors SET consecutive_failures = consecutive_failures + 1, updated_at = ? WHERE id = ?",
            new Object[]{now(), monitorId}
        );
    }

    public synchronized void resetFailures(long monitorId) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("consecutive_failures", 0);
        v.put("updated_at", now());

        db.update(
            "monitors",
            v,
            "id = ?",
            new String[]{String.valueOf(monitorId)}
        );
    }
    public synchronized void markOutboxFailed(long outboxId, int retryCount) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("status", retryCount >= 3 ? "FAILED" : "PENDING");
        v.put("retry_count", retryCount);
        db.update("notification_outbox", v, "id = ?", new String[]{String.valueOf(outboxId)});
    }

    // ===== OUTBOX TELEGRAM =====

    // Waktu sekarang digeser sekian detik, format sama dengan now()
    // supaya bisa dibandingkan sebagai string.
    private static String shiftedNow(long seconds) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(System.currentTimeMillis() + seconds * 1000L));
    }

    // Ambil pesan PENDING yang sudah waktunya dikirim (urut paling lama dulu).
    public synchronized JSONArray getPendingOutbox(int limit) {
        JSONArray arr = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = null;

        try {
            c = db.query(
                "notification_outbox",
                new String[]{"id", "message", "retry_count", "notification_type"},
                "status = 'PENDING' AND (next_attempt_at IS NULL OR next_attempt_at <= ?)",
                new String[]{now()},
                null,
                null,
                "id ASC",
                String.valueOf(limit)
            );

            while (c != null && c.moveToNext()) {
                JSONObject o = new JSONObject();

                o.put("id", c.getLong(0));
                o.put("message", c.getString(1));
                o.put("retry_count", c.getInt(2));
                o.put("notification_type", c.getString(3));

                arr.put(o);
            }

        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }

        return arr;
    }

    public synchronized void markOutboxSent(long outboxId) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("status", "SENT");
        v.put("sent_at", now());
        v.putNull("next_attempt_at");

        db.update("notification_outbox", v, "id = ?", new String[]{String.valueOf(outboxId)});
    }

    // Jadwalkan percobaan ulang. Kalau sudah melewati maxRetry, tandai FAILED.
    public synchronized void scheduleOutboxRetry(
        long outboxId,
        int retryCount,
        long delaySeconds,
        int maxRetry
    ) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("retry_count", retryCount);

        if (retryCount >= maxRetry) {
            v.put("status", "FAILED");
            v.putNull("next_attempt_at");

        } else {
            v.put("status", "PENDING");
            v.put("next_attempt_at", shiftedNow(delaySeconds));
        }

        db.update("notification_outbox", v, "id = ?", new String[]{String.valueOf(outboxId)});
    }

    public synchronized int countOutbox(String status) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = null;

        try {
            c = db.rawQuery(
                "SELECT COUNT(*) FROM notification_outbox WHERE status = ?",
                new String[]{status}
            );

            return c.moveToFirst() ? c.getInt(0) : 0;

        } catch (Exception e) {
            return 0;

        } finally {
            if (c != null) c.close();
        }
    }

    // Setelah konfigurasi Telegram dibenerin, kirim ulang pesan gagal yang masih baru.
    public synchronized void requeueFailedOutbox(long maxAgeSeconds) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("status", "PENDING");
        v.put("retry_count", 0);
        v.putNull("next_attempt_at");

        db.update(
            "notification_outbox",
            v,
            "status = 'FAILED' AND created_at >= ?",
            new String[]{shiftedNow(-maxAgeSeconds)}
        );
    }

    // Pesan PENDING yang terlalu lama dianggap basi dan ditandai FAILED.
    public synchronized void expireOldOutbox(long maxAgeSeconds) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();

        v.put("status", "FAILED");
        v.putNull("next_attempt_at");

        db.update(
            "notification_outbox",
            v,
            "status = 'PENDING' AND created_at < ?",
            new String[]{shiftedNow(-maxAgeSeconds)}
        );
    }

    // ===== RETENSI - Hapus history lama bertahap, jangan blokir UI =====
    public synchronized int cleanupOldHistory() {
        int retention = getSettingInt("retention_days", 30);
        SQLiteDatabase db = getWritableDatabase();

        // Hapus maksimal 500 baris per panggilan
        Cursor c = db.rawQuery(
            "SELECT id FROM check_history WHERE checked_at < datetime('now', '-' || ? || ' days') LIMIT 500",
            new String[]{String.valueOf(retention)}
        );

        int count = 0;
        if (c != null) {
            StringBuilder ids = new StringBuilder();

            while (c.moveToNext()) {
                if (ids.length() > 0) ids.append(",");
                ids.append(c.getLong(0));
                count++;
            }

            c.close();

            if (count > 0) {
                db.execSQL("DELETE FROM check_history WHERE id IN (" + ids.toString() + ")");
            }
        }

        return count;
    }

    public synchronized void clearHistory(long monitorId) {
        SQLiteDatabase db = getWritableDatabase();

        if (monitorId == 0) {
            db.delete("check_history", null, null);
        } else {
            db.delete(
                "check_history",
                "monitor_id = ?",
                new String[]{String.valueOf(monitorId)}
            );
        }
    }

    // Untuk Settings: tampilkan ukuran DB
    public synchronized long getDatabaseSizeBytes() {
        try {
            return new java.io.File(getReadableDatabase().getPath()).length();
        } catch (Exception e) {
            return 0;
        }
    }

    // ===== FASE 3 - STORAGE STATS + BACKUP / RESTORE =====
    public synchronized JSONObject getStorageStats() {
        JSONObject o = new JSONObject();

        try {
            SQLiteDatabase db = getReadableDatabase();

            Cursor c1 = db.rawQuery("SELECT COUNT(*) FROM monitors", null);
            if (c1.moveToFirst()) o.put("total_monitors", c1.getLong(0));
            c1.close();

            Cursor c2 = db.rawQuery("SELECT COUNT(*) FROM check_history", null);
            if (c2.moveToFirst()) o.put("total_history", c2.getLong(0));
            c2.close();

            Cursor c3 = db.rawQuery(
                "SELECT COUNT(*) FROM incidents WHERE status='OPEN'",
                null
            );
            if (c3.moveToFirst()) o.put("open_incidents", c3.getLong(0));
            c3.close();

            Cursor c4 = db.rawQuery(
                "SELECT COUNT(*) FROM notification_outbox WHERE status='PENDING'",
                null
            );
            if (c4.moveToFirst()) o.put("pending_notifications", c4.getLong(0));
            c4.close();

            o.put("db_size_bytes", getDatabaseSizeBytes());
            o.put("retention_days", getSettingInt("retention_days", 30));

        } catch (Exception e) {}

        return o;
    }

    public synchronized JSONArray getIncidentsJson(int limit) {
        JSONArray arr = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = null;

        try {
            // Join monitors untuk mendapatkan nama dan host
            c = db.rawQuery(
                "SELECT i.id, i.monitor_id, i.started_at, i.resolved_at, i.status, i.reason, " +
                "m.name, m.host FROM incidents i JOIN monitors m ON i.monitor_id = m.id " +
                "ORDER BY i.started_at DESC LIMIT ?",
                new String[]{String.valueOf(limit)}
            );

            while (c != null && c.moveToNext()) {
                JSONObject o = new JSONObject();

                o.put("id", c.getLong(0));
                o.put("monitor_id", c.getLong(1));
                o.put("started_at", c.getString(2));
                o.put("resolved_at", c.isNull(3) ? JSONObject.NULL : c.getString(3));
                o.put("status", c.getString(4));
                o.put("reason", c.isNull(5) ? JSONObject.NULL : c.getString(5));
                o.put("monitor_name", c.getString(6));
                o.put("host", c.getString(7));

                arr.put(o);
            }

        } catch (Exception e) {
        } finally {
            if (c != null) c.close();
        }

        return arr;
    }

    // History dengan filter: monitor_id (0 = semua), status ("" = semua), error_type, limit
    public synchronized String getHistoryFilteredJson(
        long monitorId,
        String status,
        String errorType,
        int limit
    ) {
        SQLiteDatabase db = getReadableDatabase();
        JSONArray arr = new JSONArray();

        StringBuilder where = new StringBuilder("1=1");
        java.util.ArrayList<String> args = new java.util.ArrayList<>();

        if (monitorId != 0) {
            where.append(" AND monitor_id = ?");
            args.add(String.valueOf(monitorId));
        }

        if (status != null && !status.isEmpty() && !status.equals("ALL")) {
            where.append(" AND status = ?");
            args.add(status);
        }

        if (errorType != null && !errorType.isEmpty() && !errorType.equals("ALL")) {
            where.append(" AND error_type = ?");
            args.add(errorType);
        }

        Cursor c = null;

        try {
            c = db.query(
                "check_history",
                null,
                where.toString(),
                args.toArray(new String[0]),
                null,
                null,
                "checked_at DESC",
                String.valueOf(limit)
            );

            while (c != null && c.moveToNext()) {
                JSONObject o = new JSONObject();

                o.put("id", c.getLong(c.getColumnIndexOrThrow("id")));
                o.put("monitor_id", c.getLong(c.getColumnIndexOrThrow("monitor_id")));
                o.put("status", c.getString(c.getColumnIndexOrThrow("status")));

                int responseIndex = c.getColumnIndexOrThrow("response_time_ms");
                o.put(
                    "response_time_ms",
                    c.isNull(responseIndex) ? JSONObject.NULL : c.getLong(responseIndex)
                );

                int httpIndex = c.getColumnIndexOrThrow("http_status_code");
                o.put(
                    "http_status_code",
                    c.isNull(httpIndex) ? JSONObject.NULL : c.getInt(httpIndex)
                );

                int errorIndex = c.getColumnIndexOrThrow("error_type");
                o.put(
                    "error_type",
                    c.isNull(errorIndex) ? JSONObject.NULL : c.getString(errorIndex)
                );

                o.put("checked_at", c.getString(c.getColumnIndexOrThrow("checked_at")));

                arr.put(o);
            }

        } catch (Exception e) {
        } finally {
            if (c != null) c.close();
        }

        return arr.toString();
    }

    // ===== BACKUP / RESTORE - File copy, token tidak ikut karena token di Keystore =====

    private static void copyFile(java.io.File src, java.io.File dst)
        throws java.io.IOException {

        try (java.io.FileInputStream in = new java.io.FileInputStream(src);
             java.io.FileOutputStream out = new java.io.FileOutputStream(dst)) {

            byte[] buf = new byte[8192];
            int len;

            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }

            out.getFD().sync();
        }
    }

    // File pendamping SQLite harus dihapus saat file database diganti.
    private static void deleteSideFiles(java.io.File dbFile) {
        new java.io.File(dbFile.getPath() + "-wal").delete();
        new java.io.File(dbFile.getPath() + "-shm").delete();
        new java.io.File(dbFile.getPath() + "-journal").delete();
    }

    public synchronized boolean backupDatabase(java.io.File destFile) {
        try {
            SQLiteDatabase db = getReadableDatabase();

            // Cursor harus dijalankan (moveToFirst), kalau tidak PRAGMA tidak pernah dieksekusi
            // dan isi WAL bisa tertinggal di luar file backup.
            Cursor cp = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null);

            try {
                cp.moveToFirst();
            } finally {
                cp.close();
            }

            copyFile(new java.io.File(db.getPath()), destFile);

            return true;

        } catch (Exception e) {
            return false;
        }
    }

    // Validasi file backup tanpa menyentuh database aktif.
    // Hasil: null = valid, selain itu pesan error untuk user.
    public static String validateBackupFile(java.io.File f) {

        if (f == null || !f.exists() || f.length() < 512) {
            return "File kosong atau bukan database Pantau.";
        }

        // Header SQLite ("SQLite format 3").
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {

            byte[] header = new byte[16];
            int n = 0;

            while (n < 16) {
                int r = in.read(header, n, 16 - n);
                if (r < 0) break;
                n += r;
            }

            if (n != 16
                || !new String(header, "ISO-8859-1").startsWith("SQLite format 3")) {
                return "File bukan database SQLite.";
            }

        } catch (Exception e) {
            return "File backup tidak bisa dibaca.";
        }

        SQLiteDatabase t = null;
        Cursor c = null;

        try {
            try {
                t = SQLiteDatabase.openDatabase(
                    f.getPath(), null, SQLiteDatabase.OPEN_READONLY
                );

            } catch (Exception e) {
                // Sebagian versi Android gagal membuka DB mode WAL secara read-only.
                t = SQLiteDatabase.openDatabase(
                    f.getPath(), null, SQLiteDatabase.OPEN_READWRITE
                );
            }

            int v = t.getVersion();

            if (v < 1 || v > DATABASE_VERSION) {
                return "Versi database backup (v" + v
                    + ") tidak cocok, app mendukung sampai v"
                    + DATABASE_VERSION + ".";
            }

            String[] required = {
                "monitors", "check_history", "incidents",
                "app_settings", "notification_outbox"
            };

            for (String name : required) {

                c = t.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                    new String[]{name}
                );

                boolean ok = c.moveToFirst();

                c.close();
                c = null;

                if (!ok) {
                    return "Backup tidak lengkap, tabel '" + name + "' tidak ada.";
                }
            }

            c = t.rawQuery("PRAGMA quick_check", null);

            if (!c.moveToFirst()
                || !"ok".equalsIgnoreCase(c.getString(0))) {
                return "Database backup rusak (integrity check gagal).";
            }

            return null;

        } catch (Exception e) {
            return "Database backup tidak bisa dibuka.";

        } finally {
            if (c != null) c.close();
            if (t != null) t.close();
        }
    }

    // Timpa database aktif dengan file backup.
    // Hasil: null = sukses, selain itu pesan error (data lama dikembalikan otomatis).
    public synchronized String restoreDatabase(
        java.io.File srcFile,
        java.io.File safetyCopy
    ) {

        String err = validateBackupFile(srcFile);

        if (err != null) return err;

        java.io.File dest = appContext.getDatabasePath(DATABASE_NAME);

        // Salinan pengaman database sekarang, dipakai untuk rollback.
        if (!backupDatabase(safetyCopy)) {
            return "Gagal membuat salinan pengaman, restore dibatalkan.";
        }

        try {
            close();
            deleteSideFiles(dest);
            copyFile(srcFile, dest);

            // Buka ulang database hasil restore dan pastikan bisa dibaca.
            SQLiteDatabase db = getWritableDatabase();

            Cursor c = db.rawQuery("SELECT COUNT(*) FROM monitors", null);

            try {
                c.moveToFirst();
            } finally {
                c.close();
            }

            // Status lama tidak relevan lagi, service dalam keadaan berhenti.
            db.execSQL("UPDATE monitors SET current_status='UNKNOWN'");

            return null;

        } catch (Exception e) {

            // Rollback ke database sebelum restore.
            try {
                close();
                deleteSideFiles(dest);
                copyFile(safetyCopy, dest);
                getWritableDatabase();

            } catch (Exception ignored) {
            }

            return "Restore gagal, data lama dikembalikan.";
        }
    }
}
