package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.RequestId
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

    /** The daemon trusts a Lockem with another signature. Setting up the access again fixes it. */
    DAEMON_UNTRUSTED,
}

enum class DaemonAbility {
    FULL,

    /**
     * A daemon of another version that could not be replaced yet, or one started for another mode. It
     * returns apps and listens to combos, but hides nothing and takes no settings.
     */
    RETURN_ONLY,
}

enum class DaemonStart { APP, BOOT, COMPUTER }

sealed interface DaemonConnection {
    data class Off(
        val problem: AccessProblem? = null,
    ) : DaemonConnection

    data object Connecting : DaemonConnection

    data class Ready(
        val ability: DaemonAbility,
        val versionCode: Int,
        val startedBy: DaemonStart,
        /** [DaemonConfig.revision] the daemon confirmed in its greeting. */
        val revision: Long,
        /** False when the daemon found no volume or power key to read. */
        val hasKeys: Boolean,
        /** What the greeting said, for [dev.nalinor.lockem.core.LockEngine.adopt]. Not updated later. */
        val held: Set<String>,
        val alone: StandaloneReturn?,
    ) : DaemonConnection {
        override fun toString(): String = "Ready($ability, held=${held.size}, alone=${alone != null})"
    }
}

/**
 * The daemon began to return the apps by itself, because Lockem did not answer. What it could not
 * return is in [DaemonConnection.Ready.held]. Comes in every greeting until it is acknowledged.
 */
data class StandaloneReturn(
    val id: RequestId,
    val cause: TriggerCause,
)

/** What the daemon listens to. */
enum class ComboTarget {
    NONE,
    LOCK,
    UNLOCK,

    /** Apps are hidden and Lockem is in view. Equal combos count as [UNLOCK]. */
    BOTH,
}

enum class TriggerAction { LOCK, UNLOCK }

enum class TriggerCause {
    COMBO,
    AUTO,
    BOOT_KEY,

    /** The recovery command was run from a computer. */
    COMPUTER,
}

sealed interface DaemonEvent {
    data class Trigger(
        val id: RequestId,
        /** What [DaemonClient.arm] was called with. */
        val turn: Long,
        /** CLOCK_MONOTONIC in milliseconds, when the combo was recognised. */
        val timeMs: Long,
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

enum class StopResult {
    STOPPED,

    /** An app did not come back, so the daemon stays. Never the answer to a forced stop. */
    HOLDS_APPS,

    /** There is no session, or it broke before the answer. The daemon may still run. */
    NO_ANSWER,
}

/**
 * One live session with one daemon. The newest daemon wins, the previous one is told to leave.
 *
 * Safe to call from any coroutine. Lines are sent in the order of the calls. Nothing here throws when
 * the session breaks: [hide], [show] and [stop] say so in their result, the rest is dropped, and the
 * caller does it again after the next [DaemonConnection.Ready]. Cancelling a caller does not take back
 * a line that was sent.
 *
 * After every [DaemonConnection.Ready], in this order: `LockEngine.adopt`, [keep], [arm].
 */
interface DaemonClient {
    val connection: StateFlow<DaemonConnection>

    /**
     * For one collector. Events that come while nobody collects wait for it. A repeated trigger is
     * emitted again, because the answer to the first one was lost.
     */
    val events: Flow<DaemonEvent>

    /** Keeps [config] and sends it to every daemon that connects. */
    suspend fun configure(config: DaemonConfig)

    /**
     * Gives the daemon our list, so that it can return the apps without us. Only adds: an app leaves
     * the daemon's list when [show] is done. Needed after a new daemon replaced the old one, whose list
     * was in memory.
     */
    suspend fun keep(held: Set<String>)

    /** Chooses what the daemon listens to. Every trigger resets it to [ComboTarget.NONE]. */
    suspend fun arm(
        turn: Long,
        target: ComboTarget,
    )

    /**
     * Answers a [DaemonEvent.Trigger] or a [StandaloneReturn], and answers again when it is repeated.
     * Call it from [dev.nalinor.lockem.core.Request.onAccepted]. Without it the daemon acts alone.
     */
    suspend fun acknowledge(id: RequestId)

    suspend fun setFeed(feed: KeyFeed)

    /**
     * [HideResult.NoAccess] when nothing was sent, or the daemon is [DaemonAbility.RETURN_ONLY].
     * [HideResult.Unknown] when the session broke or time ran out after that.
     */
    suspend fun hide(packageName: String): HideResult

    suspend fun show(packageName: String): HideResult

    /**
     * Makes the daemon return what it holds, delete its files and leave. With [force] it leaves even if
     * an app did not come back. Use [force] only for a reset: in Full and Root after the person agreed,
     * in Light always. A change of mode never forces.
     */
    suspend fun stop(force: Boolean): StopResult
}
