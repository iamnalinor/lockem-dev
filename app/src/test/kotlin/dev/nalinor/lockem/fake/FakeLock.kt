package dev.nalinor.lockem.fake

import dev.nalinor.lockem.core.LockEngine
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LockStatus
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.Settings
import dev.nalinor.lockem.core.SettingsStore
import dev.nalinor.lockem.core.UnlockReason
import kotlinx.coroutines.flow.MutableStateFlow

/** Set [status] to draw any state. [nextReport] is the answer to the next call. */
class FakeLockEngine(
    initial: LockStatus = LockStatus(),
) : LockEngine {
    override val status = MutableStateFlow(initial)
    var nextReport = LockReport()

    override suspend fun lock(reason: LockReason): LockReport {
        val refusal = if (status.value.paused) Refusal.PAUSED else nextReport.refusal
        if (refusal != null) return LockReport(refusal = refusal)
        return finish(LockState.LOCKED, selfHidden = reason != LockReason.BUTTON)
    }

    override suspend fun unlock(reason: UnlockReason): LockReport {
        if (reason == UnlockReason.BOOT_KEY || reason == UnlockReason.COMPUTER) setPaused(true)
        return finish(if (nextReport.complete) LockState.UNLOCKED else LockState.LOCKED, selfHidden = false)
    }

    override suspend fun resumeInterrupted(): LockReport = nextReport

    override suspend fun setPaused(paused: Boolean) {
        status.value = status.value.copy(paused = paused)
    }

    override suspend fun setTrial(packageName: String?): LockReport {
        status.value = status.value.copy(state = LockState.UNLOCKED, trial = packageName)
        return nextReport
    }

    private fun finish(
        state: LockState,
        selfHidden: Boolean,
    ): LockReport {
        status.value = status.value.copy(state = state, selfHidden = selfHidden, lastReport = nextReport)
        return nextReport
    }
}

class FakeSettingsStore(
    initial: Settings = Settings(),
) : SettingsStore {
    override val settings = MutableStateFlow(initial)
    var accepts = true

    override suspend fun update(change: (Settings) -> Settings): Boolean {
        if (accepts) settings.value = change(settings.value).copy(revision = settings.value.revision + 1)
        return accepts
    }
}
