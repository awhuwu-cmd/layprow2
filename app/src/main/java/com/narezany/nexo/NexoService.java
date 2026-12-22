package com.narezany.nexo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

public class NexoService extends Service {
    public static final String CHANNEL = "nexo_runner";
    public static final int NOTIF_ID = 7001;
    private static volatile boolean running = false;
    private PowerManager.WakeLock wakeLock;

    public static synchronized void ensureRunning(Context ctx, String label) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ctx, NexoService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
        } catch (Exception e) {
            LogBus.w("Serviço", "não consegui iniciar o serviço em segundo plano: " + Fmt.humanError(e));
        }
    }

    public static void refresh(Context ctx) {
        if (ctx == null) return;
        if (Tasks.activeCount() > 0) ensureRunning(ctx, "tarefas ativas");
        else stopIfIdle(ctx);
    }

    public static void stopIfIdle(Context ctx) {
        if (ctx != null) {
            try { ctx.stopService(new Intent(ctx, NexoService.class)); } catch (Exception ignored) { }
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("NEXO")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false);
        if (Build.VERSION.SDK_INT >= 26) b.setCategory(Notification.CATEGORY_SERVICE);
        return b.build();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Tarefas em andamento", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, buildNotification("Iniciando…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, buildNotification("Iniciando…"));
            }
        } catch (Exception e) {
            LogBus.w("Serviço", "startForeground: " + Fmt.humanError(e));
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NEXO:runner");
                wakeLock.setReferenceCounted(false);
                if (Config.getBool("keep_awake", true)) wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Exception ignored) { }
        updateNotification();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTIF_ID, buildNotification(statusText()));
        } catch (Exception ignored) { }
        if (Tasks.activeCount() <= 0) {
            stopSelf();
        }
        return START_STICKY;
    }

    private String statusText() {
        int n = Tasks.activeCount();
        if (n <= 0) return "Sem tarefas ativas";
        return n + " tarefa" + (n == 1 ? "" : "s") + " em andamento";
    }

    public void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(statusText()));
        } catch (Exception ignored) { }
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) { }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
