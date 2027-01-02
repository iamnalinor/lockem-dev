package dev.nalinor.lockem.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import dev.nalinor.lockem.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Takes the pairing code in a notification, because Android closes its window with the code as soon as
 * the person leaves it.
 */
class PairingNotification internal constructor(
    private val context: Context,
    private val link: AdbLink,
    private val scope: CoroutineScope,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val lastResult = MutableStateFlow<PairResult?>(null)

    /** Null until the first answer since [show]. */
    val result: StateFlow<PairResult?> = lastResult

    /** Needs the permission for notifications, or nobody will see it. */
    fun show() {
        lastResult.value = null
        post(R.string.pairing_waiting, asks = true)
    }

    fun hide() = manager.cancel(ID)

    internal suspend fun enter(text: String) {
        // Android shows its code without spaces, but people type them.
        val code = text.filterNot(Char::isWhitespace)
        post(R.string.pairing_working, asks = false)
        val result = link.pair(code)
        lastResult.value = result
        when (result) {
            PairResult.PAIRED -> post(R.string.pairing_done, asks = false)
            PairResult.WRONG_CODE -> post(R.string.pairing_wrong_code, asks = true)
            PairResult.NO_PAIRING_WINDOW -> post(R.string.pairing_no_window, asks = true)
            PairResult.NO_WIFI -> post(R.string.pairing_no_wifi, asks = true)
            PairResult.CONNECTION_FAILED -> post(R.string.pairing_failed, asks = true)
        }
    }

    private fun post(
        text: Int,
        asks: Boolean,
    ) {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.pairing_channel),
                // The person looks at Android's window, so the field has to come to them.
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        val notification =
            Notification
                .Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.pairing_title))
                .setContentText(context.getString(text))
                .setOnlyAlertOnce(true)
        if (asks) notification.addAction(field())
        manager.notify(ID, notification.build())
    }

    private fun field(): Notification.Action {
        val answer =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, PairingReceiver::class.java),
                // Android writes the code into it.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
        return Notification.Action
            .Builder(Icon.createWithResource(context, R.drawable.ic_notification), label(), answer)
            .addRemoteInput(RemoteInput.Builder(CODE).setLabel(label()).build())
            .build()
    }

    private fun label() = context.getString(R.string.pairing_enter)

    internal companion object {
        const val CODE = "code"
        const val CHANNEL = "setup"
        const val ID = 1
    }

    /** Called from the receiver of the answer. */
    internal fun answered(
        text: String,
        done: () -> Unit,
    ) {
        val work = scope.launch { enter(text) }
        scope.launch {
            // Android gives a receiver ten seconds. The work goes on after that.
            withTimeoutOrNull(RECEIVER_MS) { work.join() }
            done()
        }
    }
}

private const val RECEIVER_MS = 9_000L

/** Gets the code from the notification. */
class PairingReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(PairingNotification.CODE) ?: return
        val pairing = AdbAccess.current?.pairing ?: return
        val pending = goAsync()
        pairing.answered(code.toString()) { pending.finish() }
    }
}
