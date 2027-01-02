package dev.nalinor.lockem.core

import kotlinx.coroutines.flow.StateFlow

/** What a daemon knows and this process may not. Taken from every greeting. */
data class DaemonFindings(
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
 * the answer when there was nothing to do.
 *
 * [LockStatus.held] only grows while locking. An app leaves it when Android confirms that it is back
 * or not installed, and in no other way except [abandon].
 */
interface LockEngine {
    val status: StateFlow<LockStatus>

    /**
     * Hides everything in [LockStatus.held] again and every chosen app that is in view now.
     *
     * When the apps are already hidden but Lockem is in view, [LockReason.COMBO] hides Lockem and
     * whatever came back in the meantime. Any other reason is refused with [Refusal.NOT_NOW], and so is
     * a [request] accepted before.
     */
    suspend fun lock(
        reason: LockReason,
        request: Request? = null,
    ): LockReport

    /** Returns [LockReport.Pending] at once when the access is missing. Also returns [LockStatus.strays]. */
    suspend fun unlock(
        reason: UnlockReason,
        request: Request? = null,
    ): LockReport

    /**
     * Runs at every start of the process. Goes on with returning apps at once. Goes on with hiding,
     * Lockem included, at once only in Full: in Light and Root the daemon may have returned the apps
     * already, so hiding waits for [adopt].
     */
    suspend fun resumeInterrupted(): LockReport

    /**
     * Runs after every connection of a daemon, before it is armed. Saves [DaemonFindings.held]
     * together with our own. Then [DaemonFindings.alone] wins over everything that was interrupted: it
     * is an unlock that has already begun, and nothing is hidden again. Without it, or when it was
     * accepted before and only the answer was lost, goes on with what was interrupted.
     */
    suspend fun adopt(findings: DaemonFindings): LockReport

    /** What is hidden stays hidden, and the unlock combo keeps working. Returns false if not saved. */
    suspend fun setPaused(paused: Boolean): Boolean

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
     * Forgets what could not be returned. The only way to lose an app on purpose: for a reset after
     * `unlock(RESET)` failed, when the person agreed in Full or Root, and always in Light.
     */
    suspend fun abandon()
}

/** Something else that happens with the lock, such as closing Private Space. */
interface LockExtra {
    /** Runs after the apps are hidden. A failure is logged and stops nothing. */
    suspend fun onLock()

    /** Runs after the apps are back. Must be safe to repeat. */
    suspend fun onUnlock()
}
