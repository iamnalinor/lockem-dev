package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.Mode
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

    /** The connection broke in the middle of the work. Trying again is enough. */
    CONNECTION_LOST,

    /** The daemon trusts a Lockem with another signature. Setting up the access again fixes it. */
    DAEMON_UNTRUSTED,
}

enum class DaemonAbility {
    FULL,

    /**
     * A daemon of another version that could not be replaced yet, or a previous mode needed to
     * finish a return. Only the unlock combo is available. No settings are sent to it.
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
        /**
         * Grows with every greeting, so two greetings are never equal and a slow collector sees the
         * last one. [hasKeys] can change within a session, and nothing else does.
         */
        val session: Long,
        /** From hello, checked against the caller's UID before publishing this session. */
        val mode: Mode,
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
        override fun toString(): String = "Ready($session, $ability, held=${held.size}, alone=${alone != null})"
    }
}

/**
 * The daemon began to return the apps by itself, because Lockem did not answer. What it could not
 * return is in [DaemonConnection.Ready.held]. Comes in every greeting until it is acknowledged. [id] is
 * its own, not that of the trigger nobody answered.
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
        /**
         * [DaemonConnection.Ready.session] in which the line arrived. When it is not the current one,
         * drop a lock without an answer: a living daemon repeats it in the new session. Carry out an
         * unlock if [mode] is the one in the settings, even without a session: the daemon may have died.
         */
        val session: Long,
        /** [DaemonConnection.Ready.mode] of that session, which may be over by now. */
        val mode: Mode,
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
    /**
     * [dev.nalinor.lockem.core.Settings.apps] in Light and Root, so that the command from a computer
     * returns them without Lockem. Empty in Full, where the daemon cannot return anything.
     */
    val apps: Set<String>,
) {
    /** App names and combos must not reach logs. */
    override fun toString(): String = "DaemonConfig(revision=$revision, apps=${apps.size})"
}

sealed interface StopResult {
    data object Stopped : StopResult

    /**
     * These apps did not come back, so the daemon stays. Give them to
     * [dev.nalinor.lockem.core.LockEngine.adopt]. Never the answer to a forced stop.
     */
    data class HoldsApps(
        val mode: Mode,
        val held: Set<String>,
    ) : StopResult {
        override fun toString(): String = "HoldsApps(${held.size})"
    }

    /** There is no session, or it broke before the answer. The daemon may still run. */
    data object NoAnswer : StopResult
}

/**
 * One live session with one daemon. A newer session of the same mode replaces the previous one. A daemon
 * of another mode gets a return-only session if either side has a debt of that mode or the daemon
 * reports [StandaloneReturn]. Other modes wait until that return is confirmed.
 *
 * Safe to call from any coroutine. Lines are sent in the order of the calls. Nothing here throws when
 * the session breaks: [hide], [show] and [stop] say so in their result, the rest is dropped, and the
 * caller does it again after the next [DaemonConnection.Ready]. Cancelling a caller does not take back
 * a line that was sent.
 *
 * After every new [DaemonConnection.Ready.session], in this order: `LockEngine.adopt`, [keep], [arm].
 * Calls that name a session do nothing when it is over. [hide] works only after [arm] in the same
 * session, so nothing is hidden before the daemon's findings are saved.
 */
interface DaemonClient {
    val connection: StateFlow<DaemonConnection>

    /**
     * For one collector. Events that come while nobody collects wait for it, also when their session
     * ends meanwhile. A repeated trigger is emitted again, because the answer to the first one was lost.
     */
    val events: Flow<DaemonEvent>

    /** Keeps [config] and sends it in every session with [DaemonAbility.FULL], now and later. */
    suspend fun configure(config: DaemonConfig)

    /**
     * Gives the daemon only the debts of its own mode. Only adds: an app leaves
     * the daemon's list when [show] is done. Not needed in Full.
     */
    suspend fun keep(
        session: Long,
        held: Set<String>,
    )

    /**
     * Every trigger resets the target to [ComboTarget.NONE]. A [DaemonAbility.RETURN_ONLY] session
     * starts disarmed and accepts only [ComboTarget.NONE] and [ComboTarget.UNLOCK].
     */
    suspend fun arm(
        session: Long,
        turn: Long,
        target: ComboTarget,
    )

    /**
     * Answers a [DaemonEvent.Trigger] or a [StandaloneReturn], and answers again when it is repeated.
     * Call it from [dev.nalinor.lockem.core.Request.answer]. Without it the daemon acts alone.
     */
    suspend fun acknowledge(id: RequestId)

    suspend fun setFeed(feed: KeyFeed)

    /**
     * [HideResult.NoAccess] when nothing was sent: no session, no [arm] in it yet, or
     * [DaemonAbility.RETURN_ONLY].
     * [HideResult.Unknown] when the session broke or time ran out after that.
     */
    suspend fun hide(packageName: String): HideResult

    /** Reject a different session mode with [HideResult.NoAccess] before sending anything. */
    suspend fun show(
        mode: Mode,
        packageName: String,
    ): HideResult

    /**
     * Makes the daemon return what it holds, delete its files and leave. With [force] it leaves even if
     * an app did not come back. Call it only from the step of
     * [dev.nalinor.lockem.core.LockEngine.giveUpRights], with the same [force].
     */
    suspend fun stop(force: Boolean): StopResult
}
