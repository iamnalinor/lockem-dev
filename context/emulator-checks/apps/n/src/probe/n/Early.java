package probe.n;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The one direct-boot aware component, only to see what an application can read and do before the first unlock.
 * Credential-encrypted storage is reached by raw path, so that nothing creates directories by accident.
 */
public class Early extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String dir = c.getApplicationInfo().dataDir;
        StringBuilder sb = new StringBuilder("EARLY action=").append(i.getAction());
        sb.append(" ceState=");
        try (FileInputStream in = new FileInputStream(new File(dir, "files/" + S.NAME))) {
            byte[] b = new byte[4096];
            int n = in.read(b);
            sb.append("read [").append(n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8).trim() : "").append(']');
        } catch (Exception e) {
            sb.append("EXC ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());
        }
        sb.append(" ceMarker=");
        try {
            sb.append(new File(dir, "files/marker").canRead());
        } catch (Exception e) {
            sb.append("EXC ").append(e.getMessage());
        }
        sb.append(" ceList=");
        try {
            sb.append(Arrays.toString(new File(dir, "files").list()));
        } catch (Exception e) {
            sb.append("EXC ").append(e.getMessage());
        }
        sb.append(" dpList=");
        try {
            sb.append(Arrays.toString(c.createDeviceProtectedStorageContext().getFilesDir().list()));
        } catch (Exception e) {
            sb.append("EXC ").append(e.getMessage());
        }
        sb.append(' ').append(L.stamp(c));
        L.log(c, sb.toString());
        try {
            L.log(c, "EARLY-ARM " + A.set(c, "exact", 900, "rtc_wakeup", System.currentTimeMillis() + 90000, 0, "early", true));
        } catch (Exception e) {
            L.log(c, "EARLY-ARM EXC " + e);
        }
    }
}
