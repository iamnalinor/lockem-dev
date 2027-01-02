package lockem.test;

import android.content.Context;
import android.content.Intent;

/** The plain app has no commands of its own. */
final class RoleCommands {
    private RoleCommands() {}

    static String run(Context context, String command, Intent intent) {
        return "unknown command " + command;
    }
}
