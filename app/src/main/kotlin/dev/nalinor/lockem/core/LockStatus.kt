package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.HideResult

enum class LockState { UNLOCKED, LOCKING, LOCKED, UNLOCKING }

enum class LockReason { COMBO, BUTTON, AUTO }

enum class UnlockReason {
    COMBO,
    BUTTON,

    /** Volume down held after a reboot. Also pauses locking. */
    BOOT_KEY,

    /**
     * The command run from a computer. Returns every app in [Settings.apps] too, whoever hid it and
     * whatever the state is, and pauses locking. Without a list, that is, when [Settings] could not be
     * read or [Settings.setupDone] is false, a trigger is left to the daemon and its own copy.
     */
    COMPUTER,
}

/** Why Lockem gives up the right to hide apps. While it is set, nothing can be hidden. */
enum class Leaving { RESET, MODE_CHANGE }

/** Written before the first irreversible action. [verified] expires when the process dies. */
data class RightsRelease(
    val from: Mode?,
    val verified: Boolean = false,
)

/**
 * One press of the keys seen by one daemon process. It stays the same when the daemon repeats it. Later
 * requests of the same daemon have a greater [sequence].
 */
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
     * Tells the daemon that the app has dealt with the request. Must not call the engine. Runs once:
     * - when the new state and [id] are on disk, before the first app is touched;
     * - when the request is refused, after [id] is remembered;
     * - at once when [id] or a later request of the same daemon was answered before.
     *
     * An unsaved unlock runs it only after every app is back or a later write accepts the return.
     * A repeat while pending or partial is still the same return, even after the turn changed.
     *
     * Never runs for a new [UnlockReason.COMPUTER] trigger without a list: the daemon must use its own
     * copy. It does run for the [AloneUnlock] that follows.
     */
    val answer: suspend () -> Unit,
)

/**
 * Why nothing was done at all. The state is what it was before the call. A refusal is final: the same
 * request is refused again even if the reason is gone.
 */
enum class Refusal {
    /** A reset or a change of mode is running: [LockStatus.leaving]. */
    LEAVING,

    /** [LockStatus.damaged]. Only for locking and a trial. It is not a lack of space. */
    DAMAGED,

    PAUSED,

    /** Light without ADB, Root without root: there is nobody to hide the apps. Only for locking. */
    NO_ACCESS,

    /** Locking or unlocking is still running, or the state already is the requested one. */
    NOT_NOW,

    /** The state changed after the daemon was armed, so the combo was meant for the previous state. */
    STALE,

    /** More than [Settings.MAX_APPS] apps would be held. Only for locking. */
    TOO_MANY,

    /** The state could not be written to disk. Never for unlocking: it goes on without it. */
    NOT_SAVED,
}

/** How a call ended. */
sealed interface LockReport {
    /** The requested state is reached and Android confirms it for every app. */
    data object Completed : LockReport

    /**
     * Some apps did not hide or did not come back. They stay in [LockStatus.held] and the state is
     * [LockState.LOCKED]. A trial is the exception: it ends unlocked when Android confirms that the app
     * is in view after any result but [HideResult.Unknown].
     *
     * After locking, [failed] also names chosen apps that were [HideResult.Skipped]. Such an app is in
     * [LockStatus.held] only if it was there before.
     */
    data class Partial(
        val failed: Map<String, HideResult>,
    ) : LockReport {
        override fun toString(): String = "Partial(${failed.size})"
    }

    /** Unlocking is accepted and goes on by itself when the access is back. */
    data class Pending(
        /**
         * False when the disk is full: the unlock is forgotten if this process dies. Also false for a
         * [UnlockReason.COMPUTER] trigger without a list: nothing was begun or saved.
         */
        val saved: Boolean,
    ) : LockReport

    /**
     * The process died while it was hiding apps. Nothing more was hidden after that: what is in view
     * stays in view until the person locks again. Also reported when reconciliation finds Lockem
     * still in view after the final state was written with [LockStatus.selfHidden].
     */
    data object Interrupted : LockReport

    data class Refused(
        val refusal: Refusal,
    ) : LockReport
}

/** [strays] and verification of the released rights are checked afresh at every start. */
data class LockStatus(
    val state: LockState = LockState.UNLOCKED,
    /** Grows with every change of [state] or [selfHidden]. */
    val turn: Long = 0,
    /**
     * Apps that Lockem may have hidden and has not seen back. It is a duty to return them, not a
     * permission to hide them again. Can be empty while locked.
     */
    val heldByMode: Map<Mode, Set<String>> = emptyMap(),
    val paused: Boolean = false,
    /** [LockReport.Pending] is the last answer. */
    val waitingForAccess: Boolean = false,
    /** Lockem itself is hidden too: locked by a combo or automatically with [Settings.hideSelf]. */
    val selfHidden: Boolean = false,
    /** The app on trial. While it is set, it is the only app that locks. */
    val trial: String? = null,
    /**
     * Chosen apps that are hidden while the state is unlocked, in Light and Root. Either a state file
     * was lost or the person disabled them, so they come back only with [UnlockReason.BUTTON] and
     * [UnlockReason.COMPUTER].
     */
    val strays: Set<String> = emptySet(),
    /**
     * The state file was damaged, so it may have lost a debt or the beginning of an exit. Survives a
     * restart and forbids locking, a trial and the cancellation of an exit. Returning and
     * [LockEngine.leave] work. Only the engine clears it, see [LockEngine.adopt].
     */
    val damaged: Boolean = false,
    /** Set by [LockEngine.leave]. Survives a restart, and only [LockEngine.stay] clears it. */
    val leaving: Leaving? = null,
    /** Only [LockEngine.giveUpRights] can cross this boundary. Cancellation is then forbidden. */
    val release: RightsRelease? = null,
    /** How the last lock or unlock ended, until the next one. Null before the first. */
    val lastReport: LockReport? = null,
    /**
     * The last lock that ended [LockReport.Partial] or [LockReport.Interrupted] and was not shown yet.
     * Neither a later return nor a later lock that succeeded clears it: only
     * [LockEngine.dismissReport] does.
     */
    val unread: LockReport? = null,
) {
    /** For display only. Return each debt through its own mode, even for the same package name. */
    val held: Set<String>
        get() = heldByMode.values.flatten().toSet()

    /**
     * Something may still have to come back. Until it is false, no app leaves the list, the mode does
     * not change, and the right to hide apps is not given up. An empty [held] is not enough.
     */
    val mustReturn: Boolean
        get() = state != LockState.UNLOCKED || held.isNotEmpty() || trial != null || strays.isNotEmpty()

    /** App names must not reach logs. */
    override fun toString(): String = "LockStatus($state, turn=$turn, held=${held.size})"
}
