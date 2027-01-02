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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Follows the contract of [LockEngine] in memory, as in Light, with [apps] as the chosen ones, and plays
 * the phone around it. To draw a state that is hard to reach, such as [LockState.LOCKING], set [status]
 * directly.
 */
class FakeLockEngine(
    initial: LockStatus = LockStatus(),
    override var apps: Set<String> = emptySet(),
) : LockEngine,
    LockRig {
    override val status = MutableStateFlow(initial)
    override val engine get() = this
    override val hidden = initial.held.toMutableSet()
    override val failures = mutableMapOf<String, HideResult>()
    override val protection = mutableMapOf<String, Protection>()
    override var hasAccess = true
    override var diskWorks = true
    var hideSelf = true
    private val queue = Mutex()
    private var onDisk = Saved(initial, answered = null)
    private var answered: RequestId? = null
    private var endsTrial = false

    override fun restart(onDisk: LockStatus?) {
        if (onDisk != null) this.onDisk = Saved(onDisk, answered = null)
        status.value = this.onDisk.status
        answered = this.onDisk.answered
        endsTrial = false
    }

    override suspend fun lock(
        reason: LockReason,
        request: Request?,
    ): LockReport =
        queue.withLock {
            val now = status.value
            val next = now.copy(state = LockState.LOCKING, held = now.held + newcomers(now))
            val refusal = staleness(request) ?: lockRefusal(reason, next)
            if (refusal != null) return@withLock refuse(refusal, request)
            if (!move(next, request)) {
                status.value = now
                return@withLock refuse(Refusal.NOT_SAVED, request)
            }
            request?.answer?.invoke()
            hideAll(hidesSelf = reason != LockReason.BUTTON && hideSelf && now.trial == null)
        }

    override suspend fun unlock(
        reason: UnlockReason,
        request: Request?,
    ): LockReport =
        queue.withLock {
            val refusal = staleness(request) ?: Refusal.NOT_NOW.takeIf { isNothingToReturn(reason) }
            if (refusal != null) refuse(refusal, request) else giveBack(reason, request)
        }

    override suspend fun resumeInterrupted(): LockReport =
        queue.withLock {
            when {
                status.value.trial != null -> finishTrial()
                status.value.state == LockState.UNLOCKING -> showAll(saved = true)
                status.value.state == LockState.LOCKING -> interrupted()
                else -> LockReport.Completed
            }
        }

    override suspend fun adopt(findings: DaemonFindings): LockReport =
        queue.withLock {
            val now = status.value
            if (!now.held.containsAll(findings.held)) {
                val state = if (now.isUnlocked) LockState.LOCKED else now.state
                move(now.copy(state = state, held = now.held + findings.held))
            }
            val alone = findings.alone
            val isNew = alone != null && !isAnswered(alone.request.id)
            if (!isNew) alone?.request?.answer?.invoke()
            when {
                isNew -> giveBack(alone.reason, alone.request)
                endsTrial -> finishTrial()
                status.value.state == LockState.UNLOCKING -> showAll(saved = true)
                isAllInView() -> showAll(saved = true, report = status.value.lastReport)
                else -> LockReport.Completed
            }
        }

    override suspend fun setPaused(paused: Boolean): Boolean =
        queue.withLock { change(status.value.copy(paused = paused)) }

    override suspend fun startTrial(packageName: String): LockReport =
        queue.withLock {
            val now = status.value
            when {
                now.leaving != null -> LockReport.Refused(Refusal.LEAVING)
                now.mustReturn -> LockReport.Refused(Refusal.NOT_NOW)
                change(now.copy(trial = packageName)) -> LockReport.Completed
                else -> LockReport.Refused(Refusal.NOT_SAVED)
            }
        }

    override suspend fun endTrial(): LockReport = queue.withLock { finishTrial() }

    override suspend fun leave(purpose: Leaving): LockReport =
        queue.withLock {
            when {
                !change(status.value.copy(leaving = purpose)) -> LockReport.Refused(Refusal.NOT_SAVED)
                status.value.trial != null -> finishTrial()
                status.value.isUnlocked -> LockReport.Completed
                else -> giveBack(UnlockReason.COMBO, request = null)
            }
        }

    override suspend fun stay(): Boolean = queue.withLock { change(status.value.copy(leaving = null)) }

    override suspend fun giveUpRights(
        force: Boolean,
        step: suspend () -> Boolean,
    ): Boolean =
        queue.withLock {
            val now = status.value
            val forced = force && now.leaving == Leaving.RESET
            val allowed = now.leaving != null && (forced || !now.mustReturn)
            if (!allowed || !step()) return@withLock false
            if (now.mustReturn) move(LockStatus(turn = now.turn, paused = now.paused, leaving = now.leaving))
            true
        }

    private fun newcomers(now: LockStatus): Set<String> =
        chosen(now).filterTo(mutableSetOf()) { it !in hidden && it !in protection }

    private fun chosen(now: LockStatus): Set<String> = now.trial?.let { setOf(it) } ?: apps

    private fun lockRefusal(
        reason: LockReason,
        next: LockStatus,
    ): Refusal? {
        val now = status.value
        return when {
            now.leaving != null -> Refusal.LEAVING
            now.paused && now.trial == null -> Refusal.PAUSED
            !canStart(now, reason) -> Refusal.NOT_NOW
            !hasAccess -> Refusal.NO_ACCESS
            next.held.size > Settings.MAX_APPS -> Refusal.TOO_MANY
            else -> null
        }
    }

    private fun canStart(
        now: LockStatus,
        reason: LockReason,
    ): Boolean {
        val isCombo = reason == LockReason.COMBO
        val isSelfInView = now.state == LockState.LOCKED && !now.selfHidden
        return if (now.trial != null) now.isUnlocked && isCombo else now.isUnlocked || (isSelfInView && isCombo)
    }

    private fun isNothingToReturn(reason: UnlockReason): Boolean {
        val now = status.value
        val returnsStrays = reason == UnlockReason.BUTTON && now.strays.isNotEmpty()
        return now.isUnlocked && !returnsStrays && reason != UnlockReason.COMPUTER
    }

    private fun isAnswered(id: RequestId): Boolean {
        val last = answered ?: return false
        return id.daemon == last.daemon && id.sequence <= last.sequence
    }

    private fun staleness(request: Request?): Refusal? =
        when {
            request == null -> null
            isAnswered(request.id) -> Refusal.NOT_NOW
            request.turn != null && request.turn != status.value.turn -> Refusal.STALE
            else -> null
        }

    private suspend fun refuse(
        refusal: Refusal,
        request: Request?,
    ): LockReport {
        if (request != null) {
            if (!isAnswered(request.id)) answered = request.id
            save()
            request.answer()
        }
        return LockReport.Refused(refusal)
    }

    private fun hideAll(hidesSelf: Boolean): LockReport {
        val now = status.value
        val results = (now.held + chosen(now).filter { it in protection }).associateWith(::hide)
        val gone = results.filterValues { it == HideResult.Gone }.keys
        val failed = results.filterValues { it != HideResult.Done && it != HideResult.Gone }
        val report = if (failed.isEmpty()) LockReport.Completed else LockReport.Partial(failed)
        val trialFailed = now.trial != null && failed[now.trial].isUnchanged
        move(
            now.copy(
                state = if (trialFailed) LockState.UNLOCKED else LockState.LOCKED,
                held = if (trialFailed) emptySet() else now.held - gone,
                selfHidden = hidesSelf,
                lastReport = report,
            ),
        )
        return report
    }

    private fun hide(app: String): HideResult {
        val result = protection[app]?.let { HideResult.Skipped(it) } ?: failures[app] ?: HideResult.Done
        if (result == HideResult.Done) hidden += app
        return result
    }

    /** Begins an unlock that is not refused. */
    private suspend fun giveBack(
        reason: UnlockReason,
        request: Request?,
    ): LockReport {
        val now = status.value
        val more =
            when (reason) {
                UnlockReason.BUTTON -> now.strays
                UnlockReason.COMPUTER -> now.strays + apps
                UnlockReason.COMBO, UnlockReason.BOOT_KEY -> emptySet()
            }
        val next =
            now.copy(
                state = LockState.UNLOCKING,
                held = now.held + more,
                strays = now.strays - more,
                paused = now.paused || reason == UnlockReason.BOOT_KEY || reason == UnlockReason.COMPUTER,
                selfHidden = false,
            )
        val saved = move(next, request)
        if (saved) request?.answer?.invoke()
        val report = showAll(saved)
        if (!saved && report !is LockReport.Pending) request?.answer?.invoke()
        return report
    }

    /** With [report] the apps are already in view: this only confirms it and keeps the old report. */
    private fun showAll(
        saved: Boolean,
        report: LockReport? = null,
    ): LockReport {
        val now = status.value
        if (!hasAccess) {
            val pending = LockReport.Pending(saved)
            change(now.copy(waitingForAccess = true, lastReport = pending))
            return pending
        }
        val failed = failures.filter { (app, result) -> app in now.held && result != HideResult.Gone }
        hidden -= now.held - failed.keys
        val outcome = if (failed.isEmpty()) LockReport.Completed else LockReport.Partial(failed)
        move(
            now.copy(
                state = if (failed.isEmpty()) LockState.UNLOCKED else LockState.LOCKED,
                held = failed.keys,
                waitingForAccess = false,
                lastReport = report ?: outcome,
            ),
        )
        return outcome
    }

    private suspend fun finishTrial(): LockReport {
        val now = status.value
        val report = if (now.isUnlocked) LockReport.Completed else giveBack(UnlockReason.COMBO, request = null)
        endsTrial = report != LockReport.Completed
        if (!endsTrial) change(status.value.copy(trial = null))
        return report
    }

    private fun interrupted(): LockReport {
        move(status.value.copy(state = LockState.LOCKED, selfHidden = false, lastReport = LockReport.Interrupted))
        return LockReport.Interrupted
    }

    private fun isAllInView(): Boolean {
        val now = status.value
        return now.state == LockState.LOCKED && !now.selfHidden && now.trial == null && now.held.none { it in hidden }
    }

    /** A new [LockStatus.state]. It becomes visible even if the disk is full: then returns false. */
    private fun move(
        next: LockStatus,
        request: Request? = null,
    ): Boolean {
        if (request != null) answered = request.id
        status.value = next.copy(turn = next.turn + 1)
        return save()
    }

    /** Everything except a new state. Nothing changes when it cannot be saved. */
    private fun change(next: LockStatus): Boolean {
        val before = status.value
        status.value = next
        val saved = save()
        if (!saved && !next.waitingForAccess) status.value = before
        return saved
    }

    private fun save(): Boolean {
        if (diskWorks) onDisk = Saved(status.value, answered)
        return diskWorks
    }

    private class Saved(
        val status: LockStatus,
        val answered: RequestId?,
    )

    private val LockStatus.isUnlocked get() = state == LockState.UNLOCKED

    private val HideResult?.isUnchanged
        get() = this is HideResult.Failed || this is HideResult.Skipped || this == HideResult.NoAccess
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
        val lock = lockStatus()
        val switches = old.mode != null && new.mode != old.mode
        return when {
            switches && (lock.mustReturn || lock.leaving != Leaving.MODE_CHANGE) -> SettingsUpdate.MUST_LEAVE_FIRST
            lock.mustReturn && !new.apps.containsAll(old.apps) -> SettingsUpdate.MUST_RETURN_FIRST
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
