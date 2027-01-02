package lockem.test;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.content.Context;
import android.content.Intent;

/** Adds and removes the only account this app can have. */
final class RoleCommands {
    private static final Account ACCOUNT = new Account("test", "lockem.test.account");

    private RoleCommands() {}

    static String run(Context context, String command, Intent intent) {
        AccountManager accounts = AccountManager.get(context);
        switch (command) {
            case "add-account":
                return accounts.addAccountExplicitly(ACCOUNT, null, null) ? "ok" : "refused";
            case "add-refusing-account":
                Account refusing = new Account("refuse", "lockem.test.account");
                return accounts.addAccountExplicitly(refusing, null, null) ? "ok" : "refused";
            case "remove-account":
                return accounts.removeAccountExplicitly(ACCOUNT) ? "ok" : "refused";
            default:
                return "unknown command " + command;
        }
    }
}
