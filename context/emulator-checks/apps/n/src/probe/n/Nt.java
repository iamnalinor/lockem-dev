package probe.n;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.service.notification.StatusBarNotification;

final class Nt {
    private Nt() {}

    static NotificationManager nm(Context c) {
        return c.getSystemService(NotificationManager.class);
    }

    /** Idempotent: Android keeps the channels after the first creation. */
    static void channels(Context c) {
        NotificationManager nm = nm(c);
        nm.createNotificationChannel(new NotificationChannel("c_default", "default", NotificationManager.IMPORTANCE_DEFAULT));
        nm.createNotificationChannel(new NotificationChannel("c_high", "high", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel("c_low", "low", NotificationManager.IMPORTANCE_LOW));
        try {
            nm.createNotificationChannel(new NotificationChannel("c_none", "none", NotificationManager.IMPORTANCE_NONE));
        } catch (Exception e) {
            L.log(c, "CHANNEL c_none: " + e);
        }
    }

    static String post(Context c, int id, String ch, String title, String text, boolean ongoing) {
        Notification n = new Notification.Builder(c, ch)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(text)
                .setOngoing(ongoing).setWhen(System.currentTimeMillis())
                .build();
        nm(c).notify(id, n);
        return "POST id=" + id + " ch=" + ch + " ongoing=" + ongoing;
    }

    /** What the step 4 document asks to look at instead of the Android version. */
    static String status(Context c) {
        NotificationManager nm = nm(c);
        StringBuilder sb = new StringBuilder("STATUS");
        sb.append(" canExact=").append(A.canExact(c));
        sb.append(" notifEnabled=").append(nm.areNotificationsEnabled());
        sb.append(" postPerm=").append(Build.VERSION.SDK_INT >= 33
                ? (c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED ? "granted" : "denied")
                : "n/a(api " + Build.VERSION.SDK_INT + ")");
        sb.append(" active=[");
        for (StatusBarNotification a : nm.getActiveNotifications()) {
            sb.append(a.getId()).append(' ');
        }
        sb.append("] channels=[");
        for (NotificationChannel ch : nm.getNotificationChannels()) {
            sb.append(ch.getId()).append(':').append(ch.getImportance())
                    .append(ch.getImportance() == NotificationManager.IMPORTANCE_NONE ? " BLOCKED" : "").append(' ');
        }
        sb.append("] ignoringBattery=").append(c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName()));
        sb.append(' ').append(L.stamp(c));
        return sb.toString();
    }
}
