package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.flow.StateFlow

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

/** Why nothing was done at all. */
enum class Refusal {
    PAUSED,

    /** Light without ADB, Root without root: there is nobody to hide the apps. */
    NO_ACCESS,

    /** Locking or unlocking is still running, or the state already is the requested one. */
    NOT_NOW,
}

data class LockReport(
    /** Apps that did not hide or did not come back, by package name. Never log it. */
    val failed: Map<String, HideResult> = emptyMap(),
    val refusal: Refusal? = null,
) {
    val complete: Boolean get() = failed.isEmpty() && refusal == null
}

data class LockStatus(
    val state: LockState = LockState.UNLOCKED,
    val paused: Boolean = false,
    /** Unlocking is accepted and continues by itself as soon as the access is back. */
    val waitingForAccess: Boolean = false,
    /** Lockem itself is hidden too: locked by a combo or automatically with [Settings.hideSelf]. */
    val selfHidden: Boolean = false,
    /** The app on trial. While it is set, it is the only app that locks. */
    val trial: String? = null,
    /** What went wrong the last time, until the next lock or unlock. */
    val lastReport: LockReport = LockReport(),
)

/** The only owner of the lock state. Calls run one at a time and survive the caller's cancellation. */
interface LockEngine {
    val status: StateFlow<LockStatus>

    /**
     * When the apps are already hidden but Lockem is in view, [LockReason.COMBO] hides Lockem and
     * whatever came back in the meantime. Any other reason is refused with [Refusal.NOT_NOW].
     */
    suspend fun lock(reason: LockReason): LockReport

    /** Returns at once with [LockStatus.waitingForAccess] set when the access is missing. */
    suspend fun unlock(reason: UnlockReason): LockReport

    /**
     * Finishes what a crash, a reboot or lost access interrupted, and takes over what the daemon did
     * alone. Runs on every start of the process and every time the access comes back.
     */
    suspend fun resumeInterrupted(): LockReport

    /** What is hidden stays hidden, and the unlock combo keeps working. */
    suspend fun setPaused(paused: Boolean)

    /** Starts a trial with one app. Null ends it and returns the app. */
    suspend fun setTrial(packageName: String?): LockReport
}

/** Something else that happens with the lock, such as closing Private Space. */
interface LockExtra {
    /** Runs after the apps are hidden. A failure is logged and stops nothing. */
    suspend fun onLock()

    /** Runs after the apps are back. Must be safe to repeat. */
    suspend fun onUnlock()
}
