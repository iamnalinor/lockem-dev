package probe.l2;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import java.util.Arrays;

/** Same zero-permission read probe as probe.l1, but with <queries> for com.android.launcher3. */
public class ReadProbe extends Activity {
  private static final String TAG = "LPROBE2";

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    Log.i(TAG, "uid=" + Process.myUid() + " sdk=" + android.os.Build.VERSION.SDK_INT + " (with <queries>, zero permissions)");
    try {
      Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
      ResolveInfo ri = getPackageManager().resolveActivity(home, 0);
      Log.i(TAG, "resolveHome=" + (ri == null ? "null" : ri.activityInfo.packageName + "/" + ri.activityInfo.name));
    } catch (Throwable t) {
      Log.i(TAG, "resolveHome err=" + t);
    }

    String[] uris = new String[] {
      "content://com.android.launcher3.settings/favorites",
      "content://com.android.launcher3.settings/favorites?notify=false",
      "content://com.android.launcher3.settings/workspaceScreens",
      "content://com.android.launcher3.grid_control/list_options",
    };
    ContentResolver cr = getContentResolver();
    for (String u : uris) {
      try (Cursor c = cr.query(Uri.parse(u), null, null, null, null)) {
        if (c == null) {
          Log.i(TAG, "query " + u + " -> null");
        } else {
          Log.i(TAG, "query " + u + " -> rows=" + c.getCount() + " cols=" + Arrays.toString(c.getColumnNames()));
        }
      } catch (Throwable t) {
        Log.i(TAG, "query " + u + " -> ERR " + t.getClass().getSimpleName() + ": " + t.getMessage());
      }
    }
    Log.i(TAG, "DONE");
    finish();
  }
}
