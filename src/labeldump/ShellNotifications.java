package com.lockem;

import android.os.Build;
import android.os.IBinder;
import android.service.notification.StatusBarNotification;
import android.system.Os;
import java.util.List;

/**
 * AOSP's cmd notification supports post but has no cancel verb. Use the same
 * Shell identity, tag and id as NotificationShellCmd, never cancelAll. Loaded
 * from the module's existing private app_process dex, no installed package.
 */
public final class ShellNotifications {
    private static final String SHELL = "com.android.shell";
    private static final String BOOT = "lockem.boot_escape";
    private static final String COMBO = "lockem.combo_reminder";

    private final Class<?> api = Class.forName("android.app.INotificationManager");
    private final Object service;

    private ShellNotifications() throws Exception {
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "notification");
        service = Class.forName("android.app.INotificationManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, binder);
    }

    private void cancel(String tag) throws Exception {
        if (Build.VERSION.SDK_INT == 29) {
            api.getMethod("cancelNotificationWithTag", String.class, String.class, int.class, int.class)
                    .invoke(service, SHELL, tag, 1138, 0);
        } else {
            api.getMethod("cancelNotificationWithTag", String.class, String.class, String.class,
                    int.class, int.class).invoke(service, SHELL, SHELL, tag, 2020, 0);
        }
    }

    // Android 10 lacks 'cmd notification list'. Never print notification contents.
    private boolean visible(String which) throws Exception {
        Object slice = api.getMethod("getAppActiveNotifications", String.class, int.class)
                .invoke(service, SHELL, 0);
        List<?> items = (List<?>) slice.getClass().getMethod("getList").invoke(slice);
        for (Object item : items) {
            StatusBarNotification notification = (StatusBarNotification) item;
            String tag = notification.getTag();
            if (!"boot".equals(which) && COMBO.equals(tag)) return true;
            if (!"combo".equals(which) && BOOT.equals(tag)) return true;
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        if (Build.VERSION.SDK_INT < 29 || args.length != 1) System.exit(1);
        // Load this class as root before dropping to the uid that posted the notification.
        Os.setuid(2000);
        ShellNotifications notifications = new ShellNotifications();
        switch (args[0]) {
            case "all":
                try {
                    notifications.cancel(BOOT);
                } finally {
                    notifications.cancel(COMBO);
                }
                break;
            case "boot": notifications.cancel(BOOT); break;
            case "combo": notifications.cancel(COMBO); break;
            case "visible":
                System.out.println(notifications.visible("combo") ? "yes" : "no");
                return;
            default: System.exit(1);
        }
        // Cancellation is asynchronous in system_server. Check the actual
        // Shell records before telling the daemon it is safe to proceed.
        for (int attempt = 0; attempt < 10; attempt++) {
            if (!notifications.visible(args[0])) return;
            Thread.sleep(40);
        }
        System.exit(1);
    }
}
