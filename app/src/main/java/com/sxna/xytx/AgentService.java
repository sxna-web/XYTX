package com.sxna.xytx;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.PowerManager;
import android.os.IBinder;
import android.os.Looper;
import android.webkit.CookieManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import me.leolin.shortcutbadger.ShortcutBadger;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class AgentService extends Service {
    private static final String PREFS = "xytx_agent";
    private static final String KEY_BASE = "service_base";
    private static final String KEY_LAST_UNREAD = "last_unread";
    private static final String CHANNEL_SERVICE = "xytx_service";
    private static final String CHANNEL_MESSAGES = "xytx_messages";
    private static final int FOREGROUND_ID = 1001;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String baseUrl = "";
    private boolean polling = false;
    private int lastUnread = 0;
    private PowerManager.WakeLock wakeLock;
    private okhttp3.OkHttpClient wsClient;
    private okhttp3.WebSocket webSocket;
    private boolean wsStarted = false;

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            pollOnce();
            handler.postDelayed(this, 30000L);
        }
    };

    public static void start(Context context, String baseUrl) {
        Intent i = new Intent(context, AgentService.class);
        i.putExtra("base_url", baseUrl);
        try {
            ContextCompat.startForegroundService(context, i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
        startForeground(FOREGROUND_ID, foregroundNotification());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String b = intent.getStringExtra("base_url");
            if (b != null && b.startsWith("https://")) {
                baseUrl = trimSlash(b);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_BASE, baseUrl).apply();
                lastUnread = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_LAST_UNREAD, 0);
            }
        }
        if (baseUrl.isEmpty()) {
            baseUrl = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BASE, "");
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XYTX:agent");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (Exception ignored) {}
        handler.removeCallbacks(poller);
        handler.post(poller);
        startRealtime();
        return START_STICKY;
    }

    private String trimSlash(String s) {
        String v = s.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private void pollOnce() {
        if (polling || baseUrl.isEmpty()) return;
        final String base = baseUrl;
        final String cookie = CookieManager.getInstance().getCookie(base);
        if (cookie == null || cookie.isEmpty()) return;
        polling = true;
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(base + "/api/support/notifications");
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Cookie", cookie);
                conn.setRequestProperty("Accept", "application/json");
                int code = conn.getResponseCode();
                if (code != 200) return;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                JSONObject data = new JSONObject(sb.toString());
                int unread = data.optInt("unread", 0);
                String preview = data.optString("preview", "收到一条新消息");
                String conversation = data.optString("conversation", "");
                boolean notifyEnabled = data.optBoolean("enabled", true);
                String sound = data.optString("sound", "ding");
                if (unread == 0) {
                    lastUnread = 0;
                    try { ShortcutBadger.removeCount(AgentService.this); } catch (Exception ignored) {}
                } else {
                    if (unread > lastUnread && notifyEnabled) notifyMessage(preview, conversation, unread, sound, data.optBoolean("vibrate", true));
                    lastUnread = unread;
                    try { ShortcutBadger.applyCount(AgentService.this, unread); } catch (Exception ignored) {}
                }
                try { if (lastUnread > 0) ShortcutBadger.applyCount(AgentService.this, lastUnread); else ShortcutBadger.removeCount(AgentService.this); } catch (Exception ignored) {}
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_LAST_UNREAD, lastUnread).apply();
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
                polling = false;
            }
        }, "xytx-poll").start();
    }

    private void startRealtime() {
        if (wsStarted || baseUrl.isEmpty()) return;
        wsStarted = true;
        try {
            String wsUrl = baseUrl.replaceFirst("^https://", "wss://").replaceFirst("^http://", "ws://") + "/ws/agent?key=xytx-agent";
            if (wsClient == null) wsClient = new okhttp3.OkHttpClient.Builder().build();
            okhttp3.Request req = new okhttp3.Request.Builder().url(wsUrl).build();
            webSocket = wsClient.newWebSocket(req, new okhttp3.WebSocketListener() {
                @Override public void onOpen(okhttp3.WebSocket ws, okhttp3.Response response) { }
                @Override public void onMessage(okhttp3.WebSocket ws, String text) { pollOnce(); }
                @Override public void onFailure(okhttp3.WebSocket ws, Throwable t, okhttp3.Response response) {
                    webSocket = null; wsStarted = false;
                    handler.postDelayed(() -> startRealtime(), 15000L);
                }
                @Override public void onClosed(okhttp3.WebSocket ws, int code, String reason) {
                    webSocket = null; wsStarted = false;
                    handler.postDelayed(() -> startRealtime(), 15000L);
                }
            });
        } catch (Exception e) {
            wsStarted = false;
            handler.postDelayed(() -> startRealtime(), 20000L);
        }
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;

        NotificationChannel service = new NotificationChannel(
                CHANNEL_SERVICE, "客服在线", NotificationManager.IMPORTANCE_LOW);
        service.setDescription("保持客服连接");
        service.setShowBadge(false);
        nm.createNotificationChannel(service);

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .build();
        makeMessageChannel(nm, "xytx_messages2_ding", "新客服消息 · 叮咚", R.raw.xytx_ding, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_chime", "新客服消息 · 清脆", R.raw.xytx_chime, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_pop", "新客服消息 · 气泡", R.raw.xytx_pop, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_alert", "新客服消息 · 响亮", R.raw.xytx_alert, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_bright", "新客服消息 · 高音", R.raw.xytx_bright, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_beep", "新客服消息 · 短促", R.raw.xytx_beep, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_long", "新客服消息 · 2秒长音", R.raw.xytx_long, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_alarm2", "新客服消息 · 2秒警报", R.raw.xytx_alarm2, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_soft2", "新客服消息 · 2秒柔和", R.raw.xytx_soft2, attrs, true);
        makeMessageChannel(nm, "xytx_messages2_ding_nv", "新客服消息 · 叮咚（不振动）", R.raw.xytx_ding, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_chime_nv", "新客服消息 · 清脆（不振动）", R.raw.xytx_chime, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_pop_nv", "新客服消息 · 气泡（不振动）", R.raw.xytx_pop, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_alert_nv", "新客服消息 · 响亮（不振动）", R.raw.xytx_alert, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_bright_nv", "新客服消息 · 高音（不振动）", R.raw.xytx_bright, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_beep_nv", "新客服消息 · 短促（不振动）", R.raw.xytx_beep, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_long_nv", "新客服消息 · 2秒长音（不振动）", R.raw.xytx_long, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_alarm2_nv", "新客服消息 · 2秒警报（不振动）", R.raw.xytx_alarm2, attrs, false);
        makeMessageChannel(nm, "xytx_messages2_soft2_nv", "新客服消息 · 2秒柔和（不振动）", R.raw.xytx_soft2, attrs, false);
    }


    private void makeMessageChannel(NotificationManager nm, String id, String name, int soundRes, AudioAttributes attrs, boolean vibrate) {
        NotificationChannel ch = new NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("访客发来的新消息");
        ch.enableVibration(vibrate);
        if (vibrate) ch.setVibrationPattern(new long[]{0, 250, 120, 250});
        ch.setShowBadge(true);
        ch.enableLights(true);
        ch.setSound(Uri.parse("android.resource://" + getPackageName() + "/" + soundRes), attrs);
        nm.createNotificationChannel(ch);
    }

    private PendingIntent openIntent(String conversation) {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.putExtra("base_url", baseUrl);
        if (conversation != null && !conversation.isEmpty()) {
            i.putExtra("conversation", conversation);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 2, i, flags);
    }

    private Notification foregroundNotification() {
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_SERVICE)
                .setSmallIcon(R.drawable.ic_stat_chat)
                .setContentTitle("XYTX 客服在线")
                .setContentText("正在后台等待访客消息")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(openIntent(""));
        return b.build();
    }

    private void notifyMessage(String preview, String conversation, int unread, String sound, boolean vibrate) {
        String channel = "xytx_messages2_" + (("chime".equals(sound) || "pop".equals(sound) || "alert".equals(sound) || "bright".equals(sound) || "beep".equals(sound) || "long".equals(sound) || "alarm2".equals(sound) || "soft2".equals(sound)) ? sound : "ding") + (vibrate ? "" : "_nv");
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_stat_chat)
                .setContentTitle("新客服消息")
                .setContentText(preview)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(preview))
                .setAutoCancel(true)
                .setNumber(unread)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
                .setContentIntent(openIntent(conversation));
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify((int) (System.currentTimeMillis() % 100000), b.build());
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        AgentService.start(getApplicationContext(), baseUrl);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        try { if (webSocket != null) webSocket.close(1000, "bye"); } catch (Exception ignored) {}
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
        handler.removeCallbacks(poller);
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
