import android.app.NotificationManager;
import android.content.Context;
import android.os.Looper;
import android.service.notification.StatusBarNotification;

/** CI only. AOSP's notification shell command has no cancel verb. */
public final class RemoveSentinel {
    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object main = thread.getMethod("systemMain").invoke(null);
        Context system = (Context) thread.getMethod("getSystemContext").invoke(main);
        Context shell = system.createPackageContext("com.android.shell", 0);
        NotificationManager manager = shell.getSystemService(NotificationManager.class);
        for (StatusBarNotification item : manager.getActiveNotifications()) {
            if ("com.android.shell".equals(item.getPackageName()) && args[0].equals(item.getTag())) {
                manager.cancel(item.getTag(), item.getId());
            }
        }
        System.exit(0);
    }
}
