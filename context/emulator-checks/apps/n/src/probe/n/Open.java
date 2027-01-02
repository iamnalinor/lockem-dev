package probe.n;

import android.app.Activity;
import android.os.Bundle;

/** Opened once after the install, so that the package leaves the stopped state before any alarm is set. */
public class Open extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.log(this, "OPEN " + L.stamp(this));
        finish();
    }
}
