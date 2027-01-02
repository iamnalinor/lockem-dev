package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.HideResult

enum class LockState { UNLOCKED, LOCKING, LOCKED, UNLOCKING }

enum class LockReason { COMBO, BUTTON, AUTO }

enum class UnlockReason {
    COMBO,
    BUTTON,

    /** Volume down held after a reboot. Also pauses locking. */
    BOOT_KEY,

    /** The command run from a computer. Also pauses locking. */
    COMPUTER,

    RESET,
}

/** One press of the keys seen by one daemon process. It stays the same when the daemon repeats it. */
data class RequestId(
    val daemon: String,
    val sequence: Long,
)

/** A request that came from a daemon, which waits for an answer and acts alone without one. */
class Request(
    val id: RequestId,
    /** [LockStatus.turn] the daemon was armed for. Null when the request is valid in any state. */
    val turn: Long?,
    /**
     * Runs exactly once per call, and never later than the first app is touched:
     * - when the new state and [id] are on disk;
     * - at once when the request is refused or [id] was accepted before.
     *
     * One exception: an unlock that cannot be written to disk runs it after everything is back, so
     * that the daemon takes over if this process dies.
     */
    val onAccepted: suspend () -> Unit,
)

/** Why nothing was done at all. The state is what it was before the call. */
enum class Refusal {
    PAUSED,

    /** Light without ADB, Root without root: there is nobody to hide the apps. Only for locking. */
    NO_ACCESS,

    /** Locking or unlocking is still running, or the state already is the requested one. */
    NOT_NOW,

    /** The state changed after the daemon was armed, so the combo was meant for the previous state. */
    STALE,

    /** More than [Settings.MAX_APPS] apps would be held. Only for locking. */
    TOO_MANY,

    /** The state could not be written to disk. Only for locking: unlocking goes on without it. */
    NOT_SAVED,
}

/** How a call ended. */
sealed interface LockReport {
    /** The requested state is reached and Android confirms it for every app. */
    data object Completed : LockReport

    /**
     * Some apps did not hide or did not come back. They stay in [LockStatus.held] and the state is
     * [LockState.LOCKED]. A trial whose app did not hide is the exception: it ends unlocked.
     */
    data class Partial(
        val failed: Map<String, HideResult>,
    ) : LockReport {
        override fun toString(): String = "Partial(${failed.size})"
    }

    /** Unlocking is accepted and saved, and goes on by itself when the access is back. */
    data object Pending : LockReport

    data class Refused(
        val refusal: Refusal,
    ) : LockReport
}

/** Everything about the lock. Only [strays] is not on disk: it is found again at every start. */
data class LockStatus(
    val state: LockState = LockState.UNLOCKED,
    /** Grows with every change of [state] or [selfHidden]. */
    val turn: Long = 0,
    /** Apps that Lockem may have hidden and has not seen back. Can be empty while locked. */
    val held: Set<String> = emptySet(),
    val paused: Boolean = false,
    /** [LockReport.Pending] is the last answer. */
    val waitingForAccess: Boolean = false,
    /** Lockem itself is hidden too: locked by a combo or automatically with [Settings.hideSelf]. */
    val selfHidden: Boolean = false,
    /** The app on trial. While it is set, it is the only app that locks. */
    val trial: String? = null,
    /**
     * Chosen apps that are hidden while the state is unlocked, in Light and Root. Either a state file
     * was lost or the person disabled them, so they come back only with the Unlock button.
     */
    val strays: Set<String> = emptySet(),
    /** How the last lock or unlock ended, until the next one. Null before the first. */
    val lastReport: LockReport? = null,
) {
    /**
     * Something may still have to come back. Until it is false, no app leaves the list, the mode does
     * not change, and the right to hide apps is not given up. An empty [held] is not enough.
     */
    val mustReturn: Boolean
        get() = state != LockState.UNLOCKED || held.isNotEmpty() || trial != null || strays.isNotEmpty()

    /** App names must not reach logs. */
    override fun toString(): String = "LockStatus($state, turn=$turn, held=${held.size})"
}
