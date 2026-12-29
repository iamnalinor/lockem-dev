package com.lockem;

import android.os.Build;
import android.os.IBinder;
import android.service.notification.StatusBarNotification;
import java.util.List;

/**
 * AOSP's cmd notification supports post but has no cancel verb. Use the same
 * Shell identity as NotificationShellCmd. The native launcher drops privileges
 * before app_process opens Binder and passes the read-only dex by descriptor.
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

    private void cancel(String tag, int id) throws Exception {
        if (Build.VERSION.SDK_INT == 29) {
            api.getMethod("cancelNotificationWithTag", String.class, String.class, int.class, int.class)
                    .invoke(service, SHELL, tag, id, 0);
        } else {
            api.getMethod("cancelNotificationWithTag", String.class, String.class, String.class,
                    int.class, int.class).invoke(service, SHELL, SHELL, tag, id, 0);
        }
    }

    // Android 10 lacks 'cmd notification list'. Never print notification contents.
    private List<?> active() throws Exception {
        Object slice = api.getMethod("getAppActiveNotifications", String.class, int.class)
                .invoke(service, SHELL, 0);
        if (slice == null) throw new IllegalStateException();
        List<?> items = (List<?>) slice.getClass().getMethod("getList").invoke(slice);
        if (items == null) throw new IllegalStateException();
        return items;
    }

    private boolean scan(List<?> items, String tag, boolean remove) throws Exception {
        boolean found = false;
        for (Object item : items) {
            StatusBarNotification notification = (StatusBarNotification) item;
            if (!SHELL.equals(notification.getPackageName()) || !tag.equals(notification.getTag())) {
                continue;
            }
            found = true;
            if (remove) cancel(tag, notification.getId());
        }
        // Even when nothing is active, exercise the cancel API before allowing
        // a post. Only this preflight needs the AOSP default for each release.
        if (remove && !found) cancel(tag, Build.VERSION.SDK_INT == 29 ? 1138 : 2020);
        return found;
    }

    private void run(String which) throws Exception {
        List<?> items = active();
        if ("visible".equals(which)) {
            System.out.println(scan(items, COMBO, false) ? "yes" : "no");
            return;
        }
        boolean boot = "all".equals(which) || "boot".equals(which);
        boolean combo = "all".equals(which) || "combo".equals(which);
        if (!boot && !combo) throw new IllegalArgumentException();
        try {
            if (boot) scan(items, BOOT, true);
        } finally {
            if (combo) scan(items, COMBO, true);
        }
        // Cancellation is asynchronous in system_server. Check the actual
        // Shell records before telling the daemon it is safe to proceed.
        for (int attempt = 0; attempt < 50; attempt++) {
            items = active();
            if ((!boot || !scan(items, BOOT, false)) && (!combo || !scan(items, COMBO, false))) {
                return;
            }
            Thread.sleep(40);
        }
        throw new IllegalStateException();
    }

    public static void main(String[] args) {
        if (Build.VERSION.SDK_INT < 29 || args.length != 1 || android.os.Process.myUid() != 2000) {
            System.exit(1);
        }
        try {
            new ShellNotifications().run(args[0]);
        } catch (Exception e) {
            // Null lists and Binder failures are unknown, never evidence of a swipe.
            System.exit(1);
        }
    }
}
