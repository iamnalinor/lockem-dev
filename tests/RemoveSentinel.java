import android.os.Build;
import android.os.IBinder;
import android.service.notification.StatusBarNotification;
import java.util.List;

/** CI only. AOSP's notification shell command has no cancel verb. */
public final class RemoveSentinel {
    private static final String SHELL = "com.android.shell";

    public static void main(String[] args) throws Exception {
        Class<?> api = Class.forName("android.app.INotificationManager");
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "notification");
        Object service = Class.forName("android.app.INotificationManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, binder);
        Object slice = api.getMethod("getAppActiveNotifications", String.class, int.class)
                .invoke(service, SHELL, 0);
        List<?> items = (List<?>) slice.getClass().getMethod("getList").invoke(slice);
        for (Object item : items) {
            StatusBarNotification sbn = (StatusBarNotification) item;
            if (!SHELL.equals(sbn.getPackageName()) || !args[0].equals(sbn.getTag())) continue;
            if (Build.VERSION.SDK_INT == 29) {
                api.getMethod("cancelNotificationWithTag", String.class, String.class, int.class,
                        int.class).invoke(service, SHELL, sbn.getTag(), sbn.getId(), 0);
            } else {
                api.getMethod("cancelNotificationWithTag", String.class, String.class, String.class,
                        int.class, int.class).invoke(service, SHELL, SHELL, sbn.getTag(),
                        sbn.getId(), 0);
            }
        }
    }
}
