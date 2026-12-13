package com.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

public class MonitoringService extends Service {

    public static final String ACTION_START =
            "com.app.action.START_MONITORING";

    public static final String ACTION_STOP =
            "com.app.action.STOP_MONITORING";

    private static final String CHANNEL_ID = "pantau_monitoring";

    private static volatile MonitoringService instance;

    private MonitorEngine engine;

    public static boolean isRunning() {
        return instance != null && instance.engine != null;
    }

    public static void requestCheck(long id) {
        MonitoringService service = instance;

        if (service != null && service.engine != null) {
            service.engine.checkNow(id);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();

        instance = this;

        createChannel();

        startForeground(1101, buildNotification());

        engine = new MonitorEngine(this);
        engine.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {

        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }

        return START_STICKY;
    }

    @Override
    public void onDestroy() {

        if (engine != null) {
            engine.stop();
        }

        engine = null;
        instance = null;

        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {

            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Pantau Monitoring",
                    NotificationManager.IMPORTANCE_LOW
            );

            channel.setDescription(
                    "Menampilkan status layanan monitoring Pantau."
            );

            NotificationManager nm =
                    getSystemService(NotificationManager.class);

            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification() {

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Pantau sedang memonitor")
                .setContentText(
                        "Pemeriksaan website dan server berjalan di latar belakang."
                )
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build();
    }
}