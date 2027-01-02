package probe.l1;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class ReadProbe extends Activity {
  private static final String TAG = "LPROBE";

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    Log.i(TAG, "uid=" + Process.myUid() + " sdk=" + android.os.Build.VERSION.SDK_INT);

    // 1. Can an unprivileged app resolve the HOME activity without <queries>?
    try {
      Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
      ResolveInfo ri = getPackageManager().resolveActivity(home, 0);
      Log.i(TAG, "resolveHome=" + (ri == null ? "null" : ri.activityInfo.packageName + "/" + ri.activityInfo.name));
    } catch (Throwable t) {
      Log.i(TAG, "resolveHome err=" + t);
    }

    // 2. LauncherApps API
    try {
      LauncherApps la = getSystemService(LauncherApps.class);
      Log.i(TAG, "hasShortcutHostPermission=" + la.hasShortcutHostPermission());
      List<LauncherActivityInfo> acts = la.getActivityList(null, Process.myUserHandle());
      Log.i(TAG, "LauncherApps.getActivityList(null) count=" + acts.size());
      for (int i = 0; i < Math.min(5, acts.size()); i++) {
        LauncherActivityInfo info = acts.get(i);
        Log.i(TAG, "  act[" + i + "]=" + info.getComponentName().flattenToShortString() + " label=" + info.getLabel());
      }
      List<String> posMethods = new ArrayList<>();
      for (Method m : LauncherActivityInfo.class.getMethods()) {
        String n = m.getName().toLowerCase();
        if (n.contains("cell") || n.contains("screen") || n.contains("folder") || n.contains("pos") || n.contains("rank") || n.contains("grid")) {
          posMethods.add(m.getName());
        }
      }
      Log.i(TAG, "LauncherActivityInfo position-like methods=" + posMethods);

      try {
        LauncherApps.ShortcutQuery sq = new LauncherApps.ShortcutQuery();
        sq.setQueryFlags(
            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                | LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST);
        List<ShortcutInfo> sc = la.getShortcuts(sq, Process.myUserHandle());
        Log.i(TAG, "LauncherApps.getShortcuts=" + (sc == null ? "null" : "size=" + sc.size()));
      } catch (Throwable t) {
        Log.i(TAG, "LauncherApps.getShortcuts err=" + t.getClass().getSimpleName() + ": " + t.getMessage());
      }
    } catch (Throwable t) {
      Log.i(TAG, "LauncherApps err=" + t);
    }

    // 3. ContentResolver.query on launcher providers
    Set<String> uris = new LinkedHashSet<>();
    uris.add("content://com.android.launcher3.settings/favorites");
    uris.add("content://com.android.launcher3.settings/favorites?notify=false");
    uris.add("content://com.android.launcher3.settings/workspaceScreens");
    uris.add("content://com.android.launcher3.grid_control/list_options");
    uris.add("content://com.android.launcher3.grid_control/default_grid");
    String extra = getIntent().getStringExtra("extra_uris");
    if (extra != null && !extra.isEmpty()) {
      for (String u : extra.split(",")) {
        if (!u.trim().isEmpty()) {
          uris.add(u.trim());
        }
      }
    }
    ContentResolver cr = getContentResolver();
    for (String u : uris) {
      try (Cursor c = cr.query(Uri.parse(u), null, null, null, null)) {
        if (c == null) {
          Log.i(TAG, "query " + u + " -> null");
        } else {
          Log.i(TAG, "query " + u + " -> rows=" + c.getCount() + " cols=" + Arrays.toString(c.getColumnNames()));
          int shown = 0;
          while (c.moveToNext() && shown < 5) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < c.getColumnCount(); i++) {
              if (i > 0) sb.append("|");
              sb.append(c.getColumnName(i)).append("=").append(c.getString(i));
            }
            Log.i(TAG, "  row[" + shown + "]: " + sb);
            shown++;
          }
        }
      } catch (Throwable t) {
        Log.i(TAG, "query " + u + " -> ERR " + t.getClass().getSimpleName() + ": " + t.getMessage());
      }
    }

    // 4. ContentResolver.call on settings / grid_control
    String[][] calls = new String[][] {
      {"content://com.android.launcher3.settings", "get_grid_size"},
      {"content://com.android.launcher3.settings", "get_workspace_layout"},
      {"content://com.android.launcher3.grid_control", "list_options"},
    };
    for (String[] pair : calls) {
      try {
        Bundle res = cr.call(Uri.parse(pair[0]), pair[1], null, null);
        Log.i(TAG, "call " + pair[0] + " " + pair[1] + " -> " + (res == null ? "null" : res.toString()));
      } catch (Throwable t) {
        Log.i(TAG, "call " + pair[0] + " " + pair[1] + " -> ERR " + t.getClass().getSimpleName() + ": " + t.getMessage());
      }
    }

    // 5. Direct file read of launcher DB
    String dbPath = getIntent().getStringExtra("db_path");
    if (dbPath != null && !dbPath.isEmpty()) {
      File f = new File(dbPath);
      Log.i(TAG, "file " + dbPath + " exists=" + f.exists() + " canRead=" + f.canRead());
      try (FileInputStream fis = new FileInputStream(f)) {
        Log.i(TAG, "file read firstByte=" + fis.read());
      } catch (Throwable t) {
        Log.i(TAG, "file open -> ERR " + t.getClass().getSimpleName() + ": " + t.getMessage());
      }
    }

    Log.i(TAG, "DONE");
    finish();
  }
}
