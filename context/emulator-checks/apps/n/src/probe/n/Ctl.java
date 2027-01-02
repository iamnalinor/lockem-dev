package probe.n;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Control by `adb shell am broadcast -n probe.n/.Ctl --es op <op> [--ei id N] [--el delay MS] [--el at EPOCH_MS]
 * [--es type rtc_wakeup|rtc|elapsed_wakeup|elapsed] [--el win MS] [--es tag NAME] [--ez notif true|false]
 * [--ez persist true|false] [--es ch CHANNEL] [--es text TEXT] [--ez ongoing true|false] [--es line STATE]`.
 * The answer goes to logcat (tag N) and to the result data of the broadcast.
 */
public class Ctl extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String op = i.getStringExtra("op");
        String out;
        try {
            out = run(c, i, op == null ? "status" : op);
        } catch (Throwable t) {
            out = "EXC " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        L.log(c, "CTL op=" + op + " -> " + out);
        setResultCode(1);
        setResultData(out);
    }

    private static String s(Intent i, String key, String def) {
        String v = i.getStringExtra(key);
        return v == null ? def : v;
    }

    static String run(Context c, Intent i, String op) throws Exception {
        Nt.channels(c);
        int id = i.getIntExtra("id", 1);
        long delay = i.getLongExtra("delay", 60000);
        String type = s(i, "type", "rtc_wakeup");
        boolean rtc = A.type(type) == AlarmManager.RTC || A.type(type) == AlarmManager.RTC_WAKEUP;
        long at = i.getLongExtra("at", 0);
        if (at == 0) {
            at = (rtc ? System.currentTimeMillis() : SystemClock.elapsedRealtime()) + delay;
        }
        long win = i.getLongExtra("win", 0);
        String tag = s(i, "tag", "r" + id);
        boolean notif = i.getBooleanExtra("notif", true);
        switch (op) {
            case "exact":
            case "exactplain":
            case "window":
            case "inexact": {
                String r = A.set(c, op, id, type, at, win, tag, notif);
                if (i.getBooleanExtra("persist", false) && rtc) {
                    S.save(c, op + " " + id + " " + type + " " + at + " " + tag + " " + notif);
                }
                return r;
            }
            case "cancel":
                A.cancel(c, id);
                return "CANCEL id=" + id + " " + L.stamp(c);
            case "cancelall":
                for (int k = 0; k < 1000; k++) {
                    A.cancel(c, k);
                }
                return "CANCELALL " + L.stamp(c);
            case "notif":
                return Nt.post(c, id, s(i, "ch", "c_default"), s(i, "title", "title " + id), s(i, "text", "text"),
                        i.getBooleanExtra("ongoing", false)) + " " + L.stamp(c);
            case "cancelnotif":
                Nt.nm(c).cancel(id);
                return "CANCELNOTIF id=" + id + " " + Nt.status(c);
            case "state":
                S.save(c, s(i, "line", ""));
                return "STATE saved [" + S.load(c) + "]";
            case "mark": {
                try (FileOutputStream o = new FileOutputStream(new java.io.File(c.getFilesDir(), "marker"))) {
                    o.write(L.stamp(c).getBytes(StandardCharsets.UTF_8));
                }
                return "MARK saved";
            }
            case "load":
                return "STATE read [" + S.load(c) + "]";
            default:
                return Nt.status(c);
        }
    }
}
