package dev.nalinor.lockem.dev

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import androidx.core.content.edit
import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.EventLog
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.LogEvent
import dev.nalinor.lockem.core.LogLevel
import dev.nalinor.lockem.core.LogPart
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonConfig
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.DaemonEvent
import dev.nalinor.lockem.daemon.DaemonLink
import dev.nalinor.lockem.daemon.SocketDaemonClient
import dev.nalinor.lockem.daemon.TriggerAction
import dev.nalinor.lockem.daemon.TriggerCause
import dev.nalinor.lockem.hide.DaemonHider
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Stands where `LockEngine` will, so that the end-to-end tests can drive the daemon before step 7.
 * Remove it then. Only in dev builds.
 *
 * `content call --uri content://<package>.driver --method <word> --arg <text>` answers in `answer`.
 */
@Suppress("TooManyFunctions", "InjectDispatcher") // Removed in step 7.
class DriverProvider : ContentProvider() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val events = CopyOnWriteArrayList<String>()
    private val log =
        object : EventLog {
            override fun write(
                level: LogLevel,
                part: LogPart,
                event: LogEvent,
                code: Int?,
            ) {
                events += "log $event $code"
            }
        }
    private val client = SocketDaemonClient(VERSION, { mode }, { if (it == heldBy) held else emptySet() }, log, scope)
    private val saved: SharedPreferences by lazy {
        requireNotNull(context).getSharedPreferences("driver", Context.MODE_PRIVATE)
    }
    private val hider by lazy { DaemonHider(requireNotNull(context), client, mode ?: Mode.LIGHT) }

    private val mode get() = text("mode")?.let(Mode::valueOf)
    private val apps get() = names("apps")

    /** Written before an app is hidden, as `LockEngine` does. */
    private val held get() = names("held")

    /** The mode that has hidden them, and the only one that can return them. */
    private val heldBy get() = Mode.valueOf(text("heldBy") ?: Mode.LIGHT.name)

    override fun onCreate(): Boolean {
        DaemonLink.listen(client)
        scope.launch { client.connection.filterIsInstance<DaemonConnection.Ready>().collect(::greet) }
        scope.launch { client.events.collect(::handle) }
        return true
    }

    private suspend fun greet(ready: DaemonConnection.Ready) {
        config()?.let { client.configure(it) }
        if (!answers) return
        if (ready.mode == heldBy) client.keep(ready.session, held)
        ready.alone?.let {
            save("held", held + ready.held)
            client.acknowledge(it.id)
            // The daemon may have died before the last app, so the return is finished here.
            unlock()
        }
        arm()
    }

    private val answers get() = text("answers") != "no"

    private val currentSession get() = (client.connection.value as? DaemonConnection.Ready)?.session

    private suspend fun arm() {
        val session = currentSession ?: return
        val target =
            text("target")?.let(ComboTarget::valueOf) ?: if (held.isEmpty()) ComboTarget.LOCK else ComboTarget.UNLOCK
        client.arm(session, turn = 1, target)
    }

    private suspend fun handle(event: DaemonEvent) {
        when (event) {
            is DaemonEvent.Key -> {
                events += "key ${event.change.key} ${event.change.down} ${event.change.timeMs}"
            }

            is DaemonEvent.Trigger -> {
                events += "trigger ${event.action} ${event.cause} ${event.id.sequence}"
                // A living daemon repeats a lock in the next session. An unlock may be its last word.
                val counts =
                    when (event.action) {
                        TriggerAction.LOCK -> event.session == currentSession
                        TriggerAction.UNLOCK -> event.mode == mode
                    }
                if (!answers || !counts) return
                // Without its own list the app leaves this one to the daemon.
                if (event.cause == TriggerCause.COMPUTER && config() == null) return
                if (event.action == TriggerAction.LOCK ||
                    event.cause == TriggerCause.COMPUTER
                ) {
                    save("held", held + apps)
                    mode?.let { save("heldBy", listOf(it.name)) }
                }
                if (event.cause == TriggerCause.COMPUTER) {
                    config()?.let { client.configure(it) }
                    (client.connection.value as? DaemonConnection.Ready)?.let { client.keep(it.session, held) }
                }
                client.acknowledge(event.id)
                if (event.action == TriggerAction.LOCK) lock() else unlock()
                arm()
            }
        }
    }

    private suspend fun lock() = apps.forEach { events += "hide $it ${client.hide(it)}" }

    private suspend fun unlock() =
        held.forEach {
            val result = client.show(heldBy, it)
            events += "show $it $result"
            if (result == HideResult.Done || result == HideResult.Gone) save("held", held - it)
        }

    private fun config(): DaemonConfig? {
        val fields = text("config")?.split(' ') ?: return null
        return DaemonConfig(
            revision = fields[0].toLong(),
            lockCombo = ComboText(fields[1]),
            unlockCombo = ComboText(fields[2]),
            vibrate = true,
            autoLock = AutoLock.valueOf(fields[AUTO_LOCK]),
            apps = if (mode == Mode.FULL) emptySet() else apps,
        )
    }

    override fun call(
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle {
        val uid = Binder.getCallingUid()
        if (uid != Process.SHELL_UID && uid != Process.ROOT_UID) throw SecurityException("only for tests")
        return Bundle().apply { putString("answer", runBlocking { answer(method, arg.orEmpty()) }) }
    }

    @Suppress("CyclomaticComplexMethod") // One branch per word.
    private suspend fun answer(
        method: String,
        arg: String,
    ): String =
        when (method) {
            "state" -> client.connection.value.describe()
            "events" -> events.joinToString("; ")
            "held" -> held.joinToString(",")
            "hide" -> client.hide(arg).toString()
            "show" -> client.show(heldBy, arg).toString()
            "presence" -> hider.presence(arg).toString()
            "feed" -> client.setFeed(KeyFeed.valueOf(arg)).let { "ok" }
            "stop" -> client.stop(force = arg == "force").toString()
            "mode", "apps", "answers", "target" -> save(method, listOf(arg)).also { arm() }
            "config" -> save(method, listOf(arg)).also { config()?.let { config -> client.configure(config) } }
            else -> throw IllegalArgumentException(method)
        }

    private fun DaemonConnection.describe() =
        when (this) {
            is DaemonConnection.Ready -> {
                "ready $session $mode $ability $startedBy $revision keys=$hasKeys " +
                    "held=${held.sorted()} alone=${alone?.cause}"
            }

            else -> {
                "off"
            }
        }

    private fun text(name: String) = saved.getString(name, null)?.ifEmpty { null }

    private fun names(name: String) = text(name)?.split(',')?.toSet().orEmpty()

    private fun save(
        name: String,
        values: Collection<String>,
    ): String {
        saved.edit(commit = true) { putString(name, values.joinToString(",")) }
        return "ok"
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        const val VERSION = 1

        /** Position in `config <revision> <lock combo> <unlock combo> <auto-lock>`. */
        const val AUTO_LOCK = 3
    }
}
