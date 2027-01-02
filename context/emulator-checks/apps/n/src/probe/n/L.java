package probe.n;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Log;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** One log line format for every component. The host reads it with `adb logcat -s N`. */
final class L {
    private L() {}

    static void log(Context c, String s) {
        Log.i("N", c.getPackageName() + " " + s);
    }

    /** Local wall-clock time in the zone this process believes it is in. */
    static String local(long ms) {
        return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date(ms)) + " " + TimeZone.getDefault().getID();
    }

    /** Everything a timing question needs, in device terms. */
    static String stamp(Context c) {
        long w = System.currentTimeMillis();
        return "wall=" + w + " local=" + local(w) + " elapsed=" + SystemClock.elapsedRealtime()
                + " uptime=" + SystemClock.uptimeMillis()
                + " unlocked=" + c.getSystemService(UserManager.class).isUserUnlocked()
                + " idle=" + c.getSystemService(PowerManager.class).isDeviceIdleMode();
    }
}
