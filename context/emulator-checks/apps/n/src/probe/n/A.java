package probe.n;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Alarm registration. SecurityException goes through to the caller, which reports it. */
final class A {
    private A() {}

    static int type(String s) {
        switch (s) {
            case "rtc":
                return AlarmManager.RTC;
            case "elapsed_wakeup":
                return AlarmManager.ELAPSED_REALTIME_WAKEUP;
            case "elapsed":
                return AlarmManager.ELAPSED_REALTIME;
            default:
                return AlarmManager.RTC_WAKEUP;
        }
    }

    static PendingIntent pending(Context c, int id, long at, String tag, boolean notif) {
        Intent i = new Intent(c, Fire.class)
                .putExtra("id", id).putExtra("sched", at).putExtra("tag", tag).putExtra("notif", notif);
        return PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** "true" or "false" from API 31, "n/a" before: there was no permission to ask for. */
    static String canExact(Context c) {
        if (Build.VERSION.SDK_INT < 31) {
            return "n/a(api " + Build.VERSION.SDK_INT + ")";
        }
        return Boolean.toString(c.getSystemService(AlarmManager.class).canScheduleExactAlarms());
    }

    /** Before API 31 exact alarms need no permission at all. */
    static boolean mayExact(Context c) {
        return Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    /** op is exact, exactplain, window or inexact. */
    static String set(Context c, String op, int id, String type, long at, long win, String tag, boolean notif) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent pi = pending(c, id, at, tag, notif);
        int t = type(type);
        switch (op) {
            case "exact":
                am.setExactAndAllowWhileIdle(t, at, pi);
                break;
            case "exactplain":
                am.setExact(t, at, pi);
                break;
            case "window":
                am.setWindow(t, at, win, pi);
                break;
            default:
                am.setAndAllowWhileIdle(t, at, pi);
                op = "inexact";
                break;
        }
        boolean rtc = t == AlarmManager.RTC || t == AlarmManager.RTC_WAKEUP;
        return "ARM op=" + op + " id=" + id + " type=" + type + " at=" + at
                + (rtc ? " (" + L.local(at) + ")" : " (elapsed)")
                + " win=" + win + " tag=" + tag + " canExact=" + canExact(c) + " " + L.stamp(c);
    }

    /** What the application does after a reboot: exact when Android allows it, inexact otherwise. */
    static String rearm(Context c, String[] p) throws Exception {
        String op = mayExact(c) ? "exact" : "inexact";
        return set(c, op, Integer.parseInt(p[1]), p[2], Long.parseLong(p[3]), 0, p[4], Boolean.parseBoolean(p[5]));
    }

    static void cancel(Context c, int id) {
        c.getSystemService(AlarmManager.class).cancel(pending(c, id, 0, "", false));
    }
}
