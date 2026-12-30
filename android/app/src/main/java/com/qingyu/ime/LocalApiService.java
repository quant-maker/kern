package com.qingyu.ime;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.security.SecureRandom;
import java.util.Locale;

/**
 * Foreground service that exposes Qingyu's existing llama.cpp session as a
 * loopback OpenAI-compatible API for Moss (or other local clients).
 */
public class LocalApiService extends Service {
    private static final String TAG = "QingyuApiService";
    private static final String CHANNEL_ID = "qingyu_local_api";
    private static final int NOTIFICATION_ID = 18080;
    private static final int DEFAULT_PORT = 18080;

    public static final String ACTION_STOP = "com.qingyu.ime.ACTION_STOP_LOCAL_API";

    private static volatile boolean running;
    private static volatile String lastError;

    private LocalApiServer server;

    public static boolean isRunning() {
        return running;
    }

    public static int port(Context c) {
        int p = App.prefs(c).getInt("local_api_port", DEFAULT_PORT);
        if (p < 1024 || p > 65535) p = DEFAULT_PORT;
        return p;
    }

    public static String baseUrl(Context c) {
        return "http://127.0.0.1:" + port(c) + "/v1";
    }

    public static String apiModelId(Context c) {
        String id = ModelManager.defaultModelId(c);
        return id == null || id.isEmpty() ? "qingyu" : id;
    }

    public static String ensureKey(Context c) {
        String key = App.prefs(c).getString("local_api_key", "");
        if (key != null && !key.isEmpty()) return key;
        byte[] raw = new byte[16];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        key = sb.toString();
        App.prefs(c).edit().putString("local_api_key", key).apply();
        return key;
    }

    public static String lastError(Context c) {
        String e = lastError;
        if (e == null || e.isEmpty()) {
            e = App.prefs(c).getString("local_api_error", "");
        }
        return e;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(NOTIFICATION_ID, buildNotification());
        if (!running) startServer();
        if (!running) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stop();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startServer() {
        if (server != null) return;
        final int p = port(this);
        final String key = ensureKey(this);
        try {
            LocalApiServer s = new LocalApiServer(this, p, key);
            s.start();
            server = s;
            running = true;
            lastError = null;
            App.prefs(this).edit().remove("local_api_error").apply();
            Log.i(TAG, "local API listening on 127.0.0.1:" + p);
        } catch (Throwable e) {
            running = false;
            lastError = "本地 API 启动失败：" + e.getMessage();
            App.prefs(this).edit().putString("local_api_error", lastError).apply();
            Log.e(TAG, "local API start failed", e);
        }
    }

    private void stop() {
        running = false;
        if (server != null) {
            try {
                server.stop();
            } catch (Throwable ignored) {
            }
            server = null;
        }
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                "轻语本地 API", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("轻语作为本地引擎给 Moss 调用时的常驻通知");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, SettingsActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent content = PendingIntent.getActivity(this, 1, open, flags);

        Intent stop = new Intent(this, LocalApiService.class).setAction(ACTION_STOP);
        PendingIntent stopPI = PendingIntent.getService(this, 2, stop, flags);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_qingyu)
                .setContentTitle("轻语本地 API 正在运行")
                .setContentText("127.0.0.1:" + port(this) + " · 点击打开设置")
                .setContentIntent(content)
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE);
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stat_qingyu), "停止", stopPI).build());
        return b.build();
    }
}
