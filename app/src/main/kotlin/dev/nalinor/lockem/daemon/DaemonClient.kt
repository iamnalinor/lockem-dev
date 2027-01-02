package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Why there is no daemon. The main screen turns it into a text and a way out. */
enum class AccessProblem {
    NO_WIFI,
    NETWORK_NOT_ALLOWED,
    DEBUGGING_OFF,
    KEY_FORGOTTEN,
    ROOT_DENIED,

    /** The access works, but the daemon does not start or does not answer. */
    DAEMON_FAILED,
}

sealed interface DaemonConnection {
    data class Off(
        val problem: AccessProblem? = null,
    ) : DaemonConnection

    data object Connecting : DaemonConnection

    data class Ready(
        /** False when the daemon found no volume or power key to read. */
        val hasKeys: Boolean,
        /** A daemon of another version that could not be replaced yet. It can only return apps. */
        val outdated: Boolean,
        /** Apps this daemon hid and did not return. */
        val held: Set<String>,
        /** The daemon returned everything by itself, because Lockem did not answer. */
        val unlockedAlone: TriggerCause?,
    ) : DaemonConnection
}

/** What the daemon listens to. */
enum class ComboTarget {
    NONE,
    LOCK,
    UNLOCK,

    /** Apps are hidden and Lockem is in view. Equal combos count as [UNLOCK]. */
    BOTH,
}

enum class TriggerAction { LOCK, UNLOCK }

enum class TriggerCause { COMBO, AUTO, BOOT_KEY }

sealed interface DaemonEvent {
    data class Trigger(
        val sequence: Long,
        val action: TriggerAction,
        val cause: TriggerCause,
    ) : DaemonEvent

    data class Key(
        val change: KeyChange,
    ) : DaemonEvent
}

data class DaemonConfig(
    val revision: Long,
    val lockCombo: ComboText?,
    val unlockCombo: ComboText?,
    val vibrate: Boolean,
    val autoLock: AutoLock,
)

/** One live session with one daemon. The newest daemon wins, the previous one is told to leave. */
interface DaemonClient {
    val connection: StateFlow<DaemonConnection>

    /** A trigger that was not acknowledged comes again with the same sequence and is emitted once. */
    val events: Flow<DaemonEvent>

    /** Keeps [config] and sends it again to every daemon that connects. */
    suspend fun configure(config: DaemonConfig)

    /** Chooses what the daemon listens to. Every trigger resets it to [ComboTarget.NONE]. */
    suspend fun arm(target: ComboTarget)

    /** Call it once the new lock state is on disk. Without it the daemon acts alone. */
    suspend fun acknowledge(trigger: DaemonEvent.Trigger)

    suspend fun setFeed(feed: KeyFeed)

    suspend fun hide(packageName: String): HideResult

    suspend fun show(packageName: String): HideResult

    /** Ends the daemon for a reset or a change of mode. Refuses while it holds apps unless [force]. */
    suspend fun stop(force: Boolean): Boolean
}
