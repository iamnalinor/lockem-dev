package probe.n;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Target of every alarm. Says when it ran against when it was meant to, then shows a notification. */
public class Fire extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        long now = System.currentTimeMillis();
        long sched = i.getLongExtra("sched", 0);
        int id = i.getIntExtra("id", -1);
        L.log(c, "FIRE id=" + id + " tag=" + i.getStringExtra("tag") + " sched=" + sched + " now=" + now
                + " late_ms=" + (now - sched) + " local=" + L.local(now) + " " + L.stamp(c));
        if (i.getBooleanExtra("notif", true)) {
            try {
                L.log(c, "FIRE-SHOWN " + Nt.post(c, id, "c_default", "reminder " + i.getStringExtra("tag"),
                        "time to train", false) + " active=" + Nt.status(c));
            } catch (Exception e) {
                L.log(c, "FIRE-SHOWN EXC " + e);
            }
        }
    }
}
