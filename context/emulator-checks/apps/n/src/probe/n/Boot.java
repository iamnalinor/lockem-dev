package probe.n;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.TimeZone;

/**
 * The receivers of an ordinary application, none of them direct-boot aware: BOOT_COMPLETED comes after the first
 * unlock. On BOOT_COMPLETED it reads files/state and puts the alarm back.
 */
public class Boot extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        L.log(c, "EVT action=" + a + (Intent.ACTION_TIMEZONE_CHANGED.equals(a) ? " zone=" + TimeZone.getDefault().getID() : "")
                + " canExact=" + A.canExact(c) + " " + L.stamp(c));
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)) {
            try {
                String state = S.load(c);
                L.log(c, "BOOT state=[" + state + "]");
                String[] p = S.parse(state);
                if (p != null) {
                    L.log(c, "REARM " + A.rearm(c, p));
                }
            } catch (Exception e) {
                L.log(c, "BOOT EXC " + e);
            }
        }
    }
}
