package lockem.test;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/** Hides and shows another app the way a Device Owner does. */
final class RoleCommands {
    private RoleCommands() {}

    static String run(Context context, String command, Intent intent) {
        DevicePolicyManager policy = context.getSystemService(DevicePolicyManager.class);
        ComponentName admin = new ComponentName(context, AdminReceiver.class);
        String target = intent.getStringExtra("package");
        switch (command) {
            case "hide":
                return policy.setApplicationHidden(admin, target, true) ? "ok" : "refused";
            case "show":
                return policy.setApplicationHidden(admin, target, false) ? "ok" : "refused";
            default:
                return "unknown command " + command;
        }
    }
}
