package app.abe.nmexport;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Keeps the process alive (foreground notification) while finished downloads are written to Movies/NetMirror. */
public final class ExportService extends Service {
    private static final int NOTIFICATION_ID = 7710;
    private static final String CHANNEL = "nmexport_work";

    static void start(Context ctx) {
        try {
            Intent i = new Intent(ctx, ExportService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (RuntimeException e) {
            // Not allowed to start a foreground service right now: just work on a plain thread.
            L.w("foreground service not allowed, using a thread", e);
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    Exporter.drain();
                }
            }, "nmexport");
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm.getNotificationChannel(CHANNEL) == null) {
                    nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Saving downloads",
                            NotificationManager.IMPORTANCE_LOW));
                }
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL)
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("Saving to Movies/" + Exporter.DIR)
                    .setOngoing(true);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (RuntimeException e) {
            L.w("startForeground", e);
        }
        final int id = startId;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Exporter.drain();
                } finally {
                    stopSelf(id);
                }
            }
        }, "nmexport");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        return START_NOT_STICKY;
    }
}
