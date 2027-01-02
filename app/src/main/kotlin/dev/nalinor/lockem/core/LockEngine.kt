package dev.nalinor.lockem.core

import kotlinx.coroutines.flow.StateFlow

/** What a daemon knows and this process may not. Taken from every greeting. */
data class DaemonFindings(
    /** Verified mode from the greeting, even when it differs from [Settings.mode]. */
    val mode: Mode,
    /** Apps the daemon still has to return. */
    val held: Set<String>,
    /** The daemon began to return the apps without waiting for Lockem. */
    val alone: AloneUnlock?,
) {
    override fun toString(): String = "DaemonFindings(held=${held.size}, alone=${alone != null})"
}

class AloneUnlock(
    val reason: UnlockReason,
    val request: Request,
)

/**
 * The only owner of the lock state. Calls run one at a time in the order they came, go on when the
 * caller is cancelled, and do not throw: a failure is a [LockReport]. [LockReport.Completed] is also
 * the answer when there was nothing to do. The main and rescue processes hold the same exclusive
 * file lock throughout each operation, reloading durable state under it before making decisions.
 *
 * Only [lock] hides anything. Neither a restart, nor a new connection, nor the return of the access
 * goes on with hiding: apps may have been returned since, and not every return can be written down.
 *
 * An app leaves [LockStatus.held] when Android confirms that it is back or not installed, and in no
 * other way except a forced [giveUpRights].
 */
interface LockEngine {
    val status: StateFlow<LockStatus>

    /**
     * Adds every chosen app that is in view to [LockStatus.held], then hides what is there. Asks about
     * the protection of every app right before its command, also of an app that was held already.
     *
     * When the apps are already hidden but Lockem is in view, [LockReason.COMBO] hides Lockem and
     * whatever is in view. Any other reason is refused with [Refusal.NOT_NOW]. During a trial only
     * [LockReason.COMBO] works.
     */
    suspend fun lock(
        reason: LockReason,
        request: Request? = null,
    ): LockReport

    /**
     * Returns [LockReport.Pending] at once when the access is missing, and also, without beginning
     * anything, for a new [UnlockReason.COMPUTER] trigger without a list.
     *
     * While [LockStatus.damaged] is set and no exit has begun, [UnlockReason.BUTTON] is accepted in
     * [LockState.UNLOCKED] too and reconciles again.
     */
    suspend fun unlock(
        reason: UnlockReason,
        request: Request? = null,
    ): LockReport

    /**
     * Runs at every start of the process. Goes on with returning apps and ends a trial. Interrupted
     * locking becomes [LockState.LOCKED] with [LockReport.Interrupted], and nothing more is hidden. If
     * everything turns out to be in view, ends unlocked; in Light and Root only [adopt] does that,
     * because a command of the previous process may still be running. In Full it also clears
     * [LockStatus.damaged] on the terms of [adopt].
     */
    suspend fun resumeInterrupted(): LockReport

    /**
     * Runs after every connection of a daemon, before it is armed. Saves [DaemonFindings.held]
     * under its own mode, goes on with returning apps, and never hides. A new
     * [DaemonFindings.alone] is an unlock that has already begun, so the engine finishes it in any
     * state. If everything turns out to be in view, ends unlocked and keeps [LockStatus.lastReport].
     *
     * Clears [LockStatus.damaged] when the mode is known, see [Settings.mode], its access works now, the
     * debts are fully reconciled and none is left, no return waits to be saved, the state is unlocked
     * and no exit has begun. Fully means an answer about every app in Full, and this call for a session
     * of the saved mode with full abilities in Light and Root. A return that ends this way later clears
     * it too, because the next connection may be days away.
     */
    suspend fun adopt(findings: DaemonFindings): LockReport

    /** What is hidden stays hidden, and the unlock combo keeps working. Returns false if not saved. */
    suspend fun setPaused(paused: Boolean): Boolean

    /**
     * The screen has shown [LockStatus.unread]. Clears it if it still equals [shown]. Returns false if
     * that was not saved or a newer one has replaced it.
     */
    suspend fun dismissReport(shown: LockReport): Boolean

    /**
     * Saves the trial. Nothing hides until the lock combo, which works even while locking is paused.
     * Refused when something must still return.
     */
    suspend fun startTrial(packageName: String): LockReport

    /**
     * Returns the app and, only when Android confirms it, ends the trial. Otherwise the trial stays on
     * disk and is ended again at the next start and when the access is back.
     */
    suspend fun endTrial(): LockReport

    /**
     * Begins a reset or a change of mode: saves [LockStatus.leaving] and returns everything held. From
     * then on nothing can be hidden, also after a restart, until [stay]. Repeat it to try again. Refused
     * with [Refusal.NOT_SAVED] on write failure.
     *
     * After [LockStatus.release] a change of mode is refused with [Refusal.LEAVING], but
     * [Leaving.RESET] is always accepted, also in place of [Leaving.MODE_CHANGE]: otherwise a mode that
     * never starts would leave no way out. It keeps [RightsRelease.from] and has to be verified again.
     * [LockStatus.strays] are left alone: the person decides.
     */
    suspend fun leave(purpose: Leaving): LockReport

    /**
     * Cancels before [LockStatus.release] if the old access is intact. After that boundary only a
     * verified switch to a different, saved and working mode can end [leave], and it clears
     * [LockStatus.damaged] too. Before the boundary a damaged status cannot be cancelled. A reset must
     * finish.
     */
    suspend fun stay(): Boolean

    /**
     * The only place where Lockem loses the right to hide and return apps. [step] removes the daemon or
     * Device Owner and verifies the result against Android, including on resumption. A false result
     * does not imply the old access still works. The engine saves [LockStatus.release] before calling
     * [step]. It holds the operation lock from the final check through [step], which must not call
     * the engine. A failed write never authorizes the step. Repeating the step must be safe.
     *
     * The step is for [RightsRelease.from]. For [Leaving.MODE_CHANGE] it is skipped once the saved mode
     * is known and differs from it, so that the rights of the new mode stay. For [Leaving.RESET] it
     * always runs and looks for traces of all three modes.
     *
     * Returns false without running [step] when [leave] was not called or [LockStatus.mustReturn], and
     * before [LockStatus.release] also while a [LockStatus.damaged] status is not fully reconciled, see
     * [adopt]. [force] overrides both only for [Leaving.RESET]. The caller must obtain
     * consent for Full or Root debts even if the current mode is Light. Only after a confirmed
     * forced step may the engine forget what could not be returned.
     */
    suspend fun giveUpRights(
        force: Boolean,
        step: suspend () -> Boolean,
    ): Boolean
}

/**
 * Something else that happens with the lock, such as closing Private Space. A failure is logged and
 * stops nothing.
 */
interface LockExtra {
    /**
     * Runs before the first app is hidden, when [LockState.LOCKING] is on disk, and gets at most 2
     * seconds. [hiding] is what is about to be hidden. The place to save what hiding destroys, such as
     * positions of icons. What is already saved for an app that did not come back must stay: the
     * second look would save its absence.
     */
    suspend fun prepare(hiding: Set<String>)

    /** Runs after the apps are hidden. */
    suspend fun onLock()

    /**
     * Runs after the return, also a partial one. [returned] is what Android confirmed: forget only
     * what was saved for these apps. Must be safe to repeat.
     */
    suspend fun onUnlock(returned: Set<String>)
}
