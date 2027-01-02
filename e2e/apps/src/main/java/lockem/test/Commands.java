package lockem.test;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Runs one command from `am broadcast` and answers in the result data, so the caller knows it is done. */
public final class Commands extends BroadcastReceiver {
    private static final String CHANNEL = "test";

    @Override
    public void onReceive(Context context, Intent intent) {
        setResultData(run(context, intent));
    }

    private static String run(Context context, Intent intent) {
        String command = String.valueOf(intent.getStringExtra("command"));
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        switch (command) {
            case "notify":
                notifications.createNotificationChannel(
                        new NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_LOW));
                notifications.notify(
                        1,
                        new Notification.Builder(context, CHANNEL)
                                .setSmallIcon(android.R.drawable.ic_dialog_info)
                                .setContentTitle(CHANNEL)
                                .build());
                return "ok";
            case "cancel":
                notifications.cancelAll();
                return "ok";
            default:
                return RoleCommands.run(context, command, intent);
        }
    }
}
