package dev.nalinor.lockem.fake

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.contract.LockRig
import dev.nalinor.lockem.core.DaemonFindings
import dev.nalinor.lockem.core.Leaving
import dev.nalinor.lockem.core.LockEngine
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LockStatus
import dev.nalinor.lockem.core.OriginalValue
import dev.nalinor.lockem.core.OriginalValues
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.Request
import dev.nalinor.lockem.core.RequestId
import dev.nalinor.lockem.core.RestoreAt
import dev.nalinor.lockem.core.Settings
import dev.nalinor.lockem.core.SettingsStore
import dev.nalinor.lockem.core.SettingsUpdate
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Follows the contract of [LockEngine] in memory, as in Light, with [apps] as the chosen ones. To draw a
 * state that is hard to reach, such as [LockState.LOCKING], set [status] directly.
 */
class FakeLockEngine(
    initial: LockStatus = LockStatus(),
    override var apps: Set<String> = emptySet(),
) : LockEngine,
    LockRig {
    override val status = MutableStateFlow(initial)
    override val engine get() = this
    override val hidden = mutableSetOf<String>()
    override val protection = mutableMapOf<String, Protection>()
    override var diskWorks = true

    /** Apps that refuse to hide or to come back. */
    override val failures = mutableMapOf<String, HideResult>()
    override var hasAccess = true
    var hideSelf = true
    private var accepted: RequestId? = null
    private var hidesSelf = false
    private var endsTrial = false

    override fun restart(onDisk: LockStatus?) {
        if (onDisk != null) status.value = onDisk
    }

    override suspend fun leave(purpose: Leaving): LockReport = unlock(UnlockReason.BUTTON)

    override suspend fun stay(): Boolean = true

    override suspend fun giveUpRights(
        force: Boolean,
        step: suspend () -> Boolean,
    ): Boolean {
        if (status.value.mustReturn && !force) return false
        move { LockStatus(paused = it.paused, turn = it.turn) }
        return step()
    }

    override suspend fun lock(
        reason: LockReason,
        request: Request?,
    ): LockReport {
        val refusal = staleness(request) ?: lockRefusal(reason)
        if (refusal != null) return refuse(refusal, request)
        move { it.copy(state = LockState.LOCKING, held = it.held + toHide(it)) }
        hidesSelf = reason != LockReason.BUTTON && hideSelf
        accept(request)
        return finishLock()
    }

    override suspend fun unlock(
        reason: UnlockReason,
        request: Request?,
    ): LockReport {
        val now = status.value
        val refusal = staleness(request) ?: Refusal.NOT_NOW.takeIf { now.isUnlocked && now.strays.isEmpty() }
        if (refusal != null) return refuse(refusal, request)
        val pauses = reason == UnlockReason.BOOT_KEY || reason == UnlockReason.COMPUTER
        move {
            it.copy(
                state = LockState.UNLOCKING,
                held = it.held + it.strays,
                strays = emptySet(),
                paused = it.paused || pauses,
                selfHidden = false,
            )
        }
        accept(request)
        return finishUnlock()
    }

    override suspend fun resumeInterrupted(): LockReport =
        when {
            status.value.trial != null -> endTrial()
            status.value.state == LockState.UNLOCKING -> finishUnlock()
            else -> LockReport.Completed
        }

    override suspend fun adopt(findings: DaemonFindings): LockReport {
        val unknown = findings.held - status.value.held
        if (unknown.isNotEmpty()) {
            val state = if (status.value.isUnlocked) LockState.LOCKED else status.value.state
            move { it.copy(state = state, held = it.held + unknown) }
        }
        val alone = findings.alone
        if (alone != null && alone.request.id != accepted) return unlock(alone.reason, alone.request)
        alone?.request?.answer?.invoke()
        return when {
            endsTrial -> endTrial()
            status.value.state == LockState.LOCKING -> finishLock()
            status.value.state == LockState.UNLOCKING -> finishUnlock()
            else -> LockReport.Completed
        }
    }

    override suspend fun setPaused(paused: Boolean): Boolean {
        status.update { it.copy(paused = paused) }
        return true
    }

    override suspend fun startTrial(packageName: String): LockReport {
        if (status.value.mustReturn) return refuse(Refusal.NOT_NOW, request = null)
        status.update { it.copy(trial = packageName) }
        return LockReport.Completed
    }

    override suspend fun endTrial(): LockReport {
        val report = if (status.value.isUnlocked) LockReport.Completed else unlock(UnlockReason.BUTTON)
        endsTrial = report != LockReport.Completed
        if (!endsTrial) status.update { it.copy(trial = null) }
        return report
    }

    private fun lockRefusal(reason: LockReason): Refusal? {
        val now = status.value
        val inView = now.state == LockState.LOCKED && !now.selfHidden && now.trial == null
        val allowed = now.isUnlocked || (inView && reason == LockReason.COMBO)
        return when {
            now.paused && now.trial == null -> Refusal.PAUSED
            !allowed -> Refusal.NOT_NOW
            !hasAccess -> Refusal.NO_ACCESS
            (now.held + apps).size > Settings.MAX_APPS -> Refusal.TOO_MANY
            else -> null
        }
    }

    private fun toHide(now: LockStatus): Set<String> {
        val trial = now.trial ?: return apps
        return setOf(trial)
    }

    private fun staleness(request: Request?): Refusal? =
        when {
            request == null -> null
            request.id == accepted -> Refusal.NOT_NOW
            request.turn != null && request.turn != status.value.turn -> Refusal.STALE
            else -> null
        }

    private suspend fun refuse(
        refusal: Refusal,
        request: Request?,
    ): LockReport {
        request?.answer?.invoke()
        return LockReport.Refused(refusal)
    }

    private suspend fun accept(request: Request?) {
        if (request == null) return
        accepted = request.id
        request.answer()
    }

    private fun finishLock(): LockReport {
        val now = status.value
        val gone = now.held.filterTo(mutableSetOf()) { failures[it] == HideResult.Gone }
        val failed = failures.filterKeys { it in now.held && it !in gone }
        hidden += now.held - failures.keys
        val report = if (failed.isEmpty()) LockReport.Completed else LockReport.Partial(failed)
        val trialFailed = now.trial != null && failed[now.trial].isUnchanged
        move {
            it.copy(
                state = if (trialFailed) LockState.UNLOCKED else LockState.LOCKED,
                held = if (trialFailed) emptySet() else it.held - gone,
                selfHidden = hidesSelf && it.trial == null,
                lastReport = report,
            )
        }
        return report
    }

    private fun finishUnlock(): LockReport {
        if (!hasAccess) {
            val report = LockReport.Pending(saved = true)
            status.update { it.copy(waitingForAccess = true, lastReport = report) }
            return report
        }
        val failed = failures.filter { (app, result) -> app in status.value.held && result != HideResult.Gone }
        hidden -= status.value.held - failed.keys
        val report = if (failed.isEmpty()) LockReport.Completed else LockReport.Partial(failed)
        move {
            it.copy(
                state = if (failed.isEmpty()) LockState.UNLOCKED else LockState.LOCKED,
                held = failed.keys,
                waitingForAccess = false,
                lastReport = report,
            )
        }
        return report
    }

    private fun move(change: (LockStatus) -> LockStatus) {
        status.update { change(it).copy(turn = it.turn + 1) }
    }

    private val LockStatus.isUnlocked get() = state == LockState.UNLOCKED

    private val HideResult?.isUnchanged get() = this is HideResult.Failed || this == HideResult.NoAccess
}

/** Pass the status of a [FakeLockEngine] to get the same refusals as in the app. */
class FakeSettingsStore(
    initial: Settings = Settings(),
    private val lockStatus: () -> LockStatus = { LockStatus() },
) : SettingsStore {
    override val settings = MutableStateFlow(initial)
    var diskWorks = true

    override suspend fun update(change: (Settings) -> Settings): SettingsUpdate {
        val old = settings.value
        val new = change(old)
        val needsUnlocked = new.mode != old.mode || !new.apps.containsAll(old.apps)
        return when {
            needsUnlocked && lockStatus().mustReturn -> SettingsUpdate.MUST_RETURN_FIRST
            new.apps.size > Settings.MAX_APPS -> SettingsUpdate.TOO_MANY_APPS
            else -> save(new)
        }
    }

    override suspend fun forgetGone(packageName: String): SettingsUpdate =
        save(settings.value.copy(apps = settings.value.apps - packageName))

    private fun save(new: Settings): SettingsUpdate {
        if (!diskWorks) return SettingsUpdate.NOT_SAVED
        settings.value = new.copy(revision = settings.value.revision + 1)
        return SettingsUpdate.SAVED
    }
}

class FakeOriginalValues : OriginalValues {
    private val values = mutableMapOf<String, Pair<RestoreAt, OriginalValue>>()
    var diskWorks = true
    var damaged = false

    override suspend fun change(
        key: String,
        current: String?,
        until: RestoreAt,
        apply: suspend () -> Unit,
    ): Boolean {
        if (!diskWorks) return false
        values.putIfAbsent(key, until to OriginalValue(current))
        apply()
        return true
    }

    override suspend fun saved(until: RestoreAt): Map<String, OriginalValue>? =
        if (damaged) null else values.filterValues { it.first == until }.mapValues { it.value.second }

    override suspend fun forget(key: String) {
        values -= key
    }
}
