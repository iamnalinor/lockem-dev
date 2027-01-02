package dev.nalinor.lockem.fake

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.contract.LockRig
import dev.nalinor.lockem.core.DaemonFindings
import dev.nalinor.lockem.core.Leaving
import dev.nalinor.lockem.core.LockEngine
import dev.nalinor.lockem.core.LockExtra
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LockStatus
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.OriginalValue
import dev.nalinor.lockem.core.OriginalValues
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.Request
import dev.nalinor.lockem.core.RequestId
import dev.nalinor.lockem.core.RestoreAt
import dev.nalinor.lockem.core.RightsRelease
import dev.nalinor.lockem.core.Settings
import dev.nalinor.lockem.core.SettingsStore
import dev.nalinor.lockem.core.SettingsUpdate
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private const val PREPARE_MS = 2_000L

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
    override val extras = mutableListOf<LockExtra>()
    private val unknown = mutableSetOf<String>()
    private var same = false
    var hideSelf = true

    override fun unknownPresence(app: String) {
        unknown += app
    }

    override fun configure(
        hideSelf: Boolean,
        sameCombos: Boolean,
    ) {
        this.hideSelf = hideSelf
        same = sameCombos
    }

    override var mode = Mode.LIGHT
    private var connectedMode = mode
    private val queue = Mutex()
    private var onDisk = Saved(initial, answered = emptyMap())
    private var answered = emptyMap<String, Long>()
    private val pending = mutableMapOf<RequestId, Request>()
    private var endsTrial = false
    private var hasSettings = true

    /** A daemon of the saved mode has told its debts to this process. */
    private var isReconciled = false

    override fun restart(onDisk: LockStatus?) {
        if (onDisk != null) this.onDisk = Saved(onDisk, answered = emptyMap())
        status.value = this.onDisk.status
        answered = this.onDisk.answered
        pending.clear()
        connectedMode = mode
        endsTrial = false
        isReconciled = false
    }

    override fun loseSettings() {
        hasSettings = false
        apps = emptySet()
    }

    override suspend fun lock(
        reason: LockReason,
        request: Request?,
    ): LockReport =
        queue.withLock {
            val now = status.value
            val next = now.withHeld(mode, now.held + newcomers(now)).copy(state = LockState.LOCKING)
            val refusal = staleness(request) ?: lockRefusal(reason, next)
            if (refusal != null) return@withLock refuse(refusal, request)
            if (!move(next, request)) {
                status.value = now
                return@withLock refuse(Refusal.NOT_SAVED, request)
            }
            request?.answer?.invoke()
            if (now.trial == null) withTimeoutOrNull(PREPARE_MS) { runExtras { prepare(next.held) } }
            val result = hideAll(hidesSelf = reason != LockReason.BUTTON && hideSelf && now.trial == null)
            if (now.trial == null) runExtras { onLock() }
            result
        }

    override suspend fun unlock(
        reason: UnlockReason,
        request: Request?,
    ): LockReport =
        queue.withLock {
            if (request != null && request.id in pending) return@withLock resumeReturn(request)
            if (isForTheDaemon(reason, request)) return@withLock LockReport.Pending(saved = false)
            val refusal = staleness(request) ?: Refusal.NOT_NOW.takeIf { isNothingToReturn(reason) }
            if (refusal != null) refuse(refusal, request) else giveBack(reason, request).also { settleDamage() }
        }

    override suspend fun resumeInterrupted(): LockReport =
        queue.withLock {
            when {
                status.value.trial != null -> finishTrial()
                status.value.state == LockState.UNLOCKING -> resumeReturn()
                status.value.state == LockState.LOCKING -> interrupted()
                else -> LockReport.Completed
            }
        }

    override suspend fun adopt(findings: DaemonFindings): LockReport =
        queue.withLock { accept(findings).also { settleDamage() } }

    private suspend fun accept(findings: DaemonFindings): LockReport {
        val now = status.value
        connectedMode = findings.mode
        isReconciled = hasAccess && connectedMode == mode
        val known = now.heldByMode[connectedMode].orEmpty()
        if (!known.containsAll(findings.held)) {
            val state = if (now.isUnlocked) LockState.LOCKED else now.state
            move(now.withHeld(connectedMode, known + findings.held).copy(state = state))
        }
        val alone = findings.alone
        return when {
            alone == null -> reconcile()
            alone.request.id in pending -> resumeReturn(alone.request)
            !isAnswered(alone.request.id) -> giveBack(alone.reason, alone.request)
            else -> alone.request.answer().let { reconcile() }
        }
    }

    private suspend fun reconcile(): LockReport =
        when {
            endsTrial -> finishTrial()
            status.value.state == LockState.UNLOCKING -> resumeReturn()
            pending.isNotEmpty() -> resumeReturn()
            isAllInView() -> giveBack(UnlockReason.COMBO, null, status.value.lastReport)
            else -> LockReport.Completed
        }

    override suspend fun setPaused(paused: Boolean): Boolean =
        queue.withLock { change(status.value.copy(paused = paused)) }

    override suspend fun dismissReport(shown: LockReport): Boolean =
        queue.withLock { status.value.unread == shown && change(status.value.copy(unread = null)) }

    override suspend fun startTrial(packageName: String): LockReport =
        queue.withLock {
            val now = status.value
            when {
                now.leaving != null -> LockReport.Refused(Refusal.LEAVING)
                now.damaged -> LockReport.Refused(Refusal.DAMAGED)
                now.mustReturn -> LockReport.Refused(Refusal.NOT_NOW)
                change(now.copy(trial = packageName)) -> LockReport.Completed
                else -> LockReport.Refused(Refusal.NOT_SAVED)
            }
        }

    override suspend fun endTrial(): LockReport = queue.withLock { finishTrial().also { settleDamage() } }

    override suspend fun leave(purpose: Leaving): LockReport =
        queue.withLock {
            val now = status.value
            val release = now.release?.copy(verified = false)
            when {
                release != null && purpose != Leaving.RESET -> LockReport.Refused(Refusal.LEAVING)
                !change(now.copy(leaving = purpose, release = release)) -> LockReport.Refused(Refusal.NOT_SAVED)
                status.value.trial != null -> finishTrial()
                status.value.isUnlocked -> LockReport.Completed
                else -> giveBack(UnlockReason.COMBO, request = null)
            }
        }

    override suspend fun stay(): Boolean =
        queue.withLock {
            val now = status.value
            val release = now.release
            val switched = release?.verified == true && isSwitched(now.leaving, release)
            val canCancel = now.leaving != null && release == null && !now.damaged
            val after = now.copy(leaving = null, release = null, damaged = false)
            hasSettings && hasAccess && (canCancel || switched) && change(after)
        }

    override suspend fun giveUpRights(
        force: Boolean,
        step: suspend () -> Boolean,
    ): Boolean =
        queue.withLock {
            val now = status.value
            val forced = force && now.leaving == Leaving.RESET
            val allowed = now.leaving != null && (forced || (!force && !now.mustReturn && !mayOweMore(now)))
            if (!allowed) return@withLock false
            val release = now.release?.copy(verified = false) ?: RightsRelease(mode.takeIf { hasSettings })
            val isStepDone = isSwitched(now.leaving, release)
            if (!change(now.copy(release = release)) || !(isStepDone || step())) return@withLock false
            val result =
                if (now.mustReturn) {
                    LockStatus(turn = now.turn + 1, paused = now.paused, leaving = now.leaving)
                } else {
                    now
                }
            change(result.copy(release = release.copy(verified = true)))
        }

    /** A lost mode says nothing about a switch. */
    private fun isSwitched(
        leaving: Leaving?,
        release: RightsRelease,
    ): Boolean = leaving == Leaving.MODE_CHANGE && hasSettings && mode != release.from

    private fun LockStatus.withHeld(
        owner: Mode,
        apps: Set<String>,
    ): LockStatus = copy(heldByMode = if (apps.isEmpty()) heldByMode - owner else heldByMode + (owner to apps))

    private fun newcomers(now: LockStatus): Set<String> =
        chosen(now).filterTo(mutableSetOf()) { it !in hidden && it !in protection && it !in unknown }

    private fun chosen(now: LockStatus): Set<String> = now.trial?.let { setOf(it) } ?: apps

    private fun lockRefusal(
        reason: LockReason,
        next: LockStatus,
    ): Refusal? {
        val now = status.value
        return when {
            now.leaving != null -> Refusal.LEAVING
            now.damaged -> Refusal.DAMAGED
            now.paused && now.trial == null -> Refusal.PAUSED
            pending.isNotEmpty() || !canStart(now, reason) -> Refusal.NOT_NOW
            !hasAccess || connectedMode != mode || now.heldByMode.keys.any { it != mode } -> Refusal.NO_ACCESS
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
        if (now.trial != null) return now.isUnlocked && isCombo
        return now.isUnlocked || (isSelfInView && isCombo && hideSelf && !same)
    }

    private fun isNothingToReturn(reason: UnlockReason): Boolean {
        val now = status.value
        val isDoubtful = now.strays.isNotEmpty() || (now.damaged && now.leaving == null)
        return when (reason) {
            UnlockReason.COMPUTER -> false
            UnlockReason.BUTTON -> now.isUnlocked && !isDoubtful
            UnlockReason.COMBO, UnlockReason.BOOT_KEY -> now.isUnlocked
        }
    }

    /** The list is lost, so the daemon has to return its own copy. An old id is answered as always. */
    private fun isForTheDaemon(
        reason: UnlockReason,
        request: Request?,
    ): Boolean = reason == UnlockReason.COMPUTER && !hasSettings && request != null && !isAnswered(request.id)

    /** Before the first step a damaged file may still hide a debt that the old rights can return. */
    private fun mayOweMore(now: LockStatus): Boolean = now.damaged && now.release == null && !isSettled()

    private fun isSettled(): Boolean =
        hasSettings && hasAccess && isReconciled && connectedMode == mode && pending.isEmpty()

    /** Nothing is left that the damaged file could have known about, so locking is safe again. */
    private fun settleDamage() {
        val now = status.value
        val isQuiet = now.isUnlocked && now.held.isEmpty() && now.leaving == null && now.release == null
        if (now.damaged && isSettled() && isQuiet) change(now.copy(damaged = false))
    }

    private fun isAnswered(id: RequestId): Boolean = id.sequence <= (answered[id.daemon] ?: 0L)

    private fun remember(id: RequestId) {
        if (!isAnswered(id)) answered = answered + (id.daemon to id.sequence)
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
            remember(request.id)
            save()
            request.answer()
        }
        return LockReport.Refused(refusal)
    }

    private fun hideAll(hidesSelf: Boolean): LockReport {
        val now = status.value
        val results = (now.held + chosen(now).filter { it in protection || it in unknown }).associateWith(::hide)
        val gone = results.filterValues { it == HideResult.Gone }.keys
        val failed = results.filterValues { it != HideResult.Done && it != HideResult.Gone }
        val report = if (failed.isEmpty()) LockReport.Completed else LockReport.Partial(failed)
        val trialFailed = now.trial != null && failed[now.trial].isUnchanged
        val remaining = now.withHeld(mode, if (trialFailed) emptySet() else now.held - gone)
        move(
            remaining.copy(
                state = if (trialFailed) LockState.UNLOCKED else LockState.LOCKED,
                selfHidden = hidesSelf,
                lastReport = report,
                unread = if (report == LockReport.Completed) now.unread else report,
            ),
        )
        return report
    }

    private fun hide(app: String): HideResult {
        if (app in unknown) return HideResult.Unknown
        val result = protection[app]?.let { HideResult.Skipped(it) } ?: failures[app] ?: HideResult.Done
        if (result == HideResult.Done) hidden += app
        return result
    }

    /** Begins an unlock that is not refused. */
    private suspend fun giveBack(
        reason: UnlockReason,
        request: Request?,
        report: LockReport? = null,
    ): LockReport {
        val now = status.value
        val more =
            when (reason) {
                UnlockReason.BUTTON -> now.strays
                UnlockReason.COMPUTER -> apps
                UnlockReason.COMBO, UnlockReason.BOOT_KEY -> emptySet()
            }
        val combined = now.withHeld(mode, now.heldByMode[mode].orEmpty() + more)
        val next =
            combined.copy(
                state = LockState.UNLOCKING,
                strays = now.strays - more,
                paused = now.paused || reason == UnlockReason.BOOT_KEY || reason == UnlockReason.COMPUTER,
                selfHidden = false,
            )
        status.value = next.copy(turn = next.turn + 1)
        return resumeReturn(request, report)
    }

    private suspend fun resumeReturn(
        request: Request? = null,
        previous: LockReport? = null,
    ): LockReport {
        if (request != null) pending[request.id] = request
        val now = status.value
        if (now.state != LockState.UNLOCKING) {
            status.value = now.copy(state = LockState.UNLOCKING, turn = now.turn + 1)
        }
        val saved = if (diskWorks) saveReturn() else pending.isEmpty() && onDisk.status == status.value
        if (saved) answerPending()
        val result = showAll(saved, previous)
        val returned = (now.held - status.value.held).filterTo(mutableSetOf()) { it !in failures }
        if (now.trial == null && returned.isNotEmpty()) runExtras { onUnlock(returned) }
        if (!saved && result == LockReport.Completed) answerPending()
        return result
    }

    // Extras are allowed to fail without cancelling subsequent callbacks.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun runExtras(action: suspend LockExtra.() -> Unit) {
        for (extra in extras) {
            try {
                extra.action()
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private fun saveReturn(): Boolean {
        pending.keys.forEach(::remember)
        return save()
    }

    private suspend fun answerPending() {
        for (request in pending.values) {
            remember(request.id)
            request.answer()
        }
        pending.clear()
    }

    /** With [report] the apps are already in view: this only confirms it and keeps the old report. */
    private fun showAll(
        saved: Boolean,
        report: LockReport?,
    ): LockReport {
        val now = status.value
        val ours = now.heldByMode[connectedMode].orEmpty()
        val failed = failures.filter { (app, result) -> app in ours && result != HideResult.Gone }
        val remaining = if (hasAccess) now.withHeld(connectedMode, failed.keys.toSet()) else now
        if (!hasAccess || remaining.heldByMode.keys.any { it != connectedMode }) {
            val result = LockReport.Pending(saved)
            status.value = remaining.copy(waitingForAccess = true, lastReport = result)
            if (hasAccess) hidden -= ours - remaining.held
            save()
            return result
        }
        hidden -= ours - failed.keys
        val outcome = if (failed.isEmpty()) LockReport.Completed else LockReport.Partial(failed)
        move(
            remaining.copy(
                state = if (failed.isEmpty()) LockState.UNLOCKED else LockState.LOCKED,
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
        val report = LockReport.Interrupted
        move(status.value.copy(state = LockState.LOCKED, selfHidden = false, lastReport = report, unread = report))
        return report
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
        if (request != null && diskWorks) remember(request.id)
        status.value = next.copy(turn = next.turn + 1)
        return save()
    }

    /** Everything except a new state. Nothing changes when it cannot be saved. */
    private fun change(next: LockStatus): Boolean {
        if (!diskWorks) return false
        status.value = next
        return save()
    }

    private fun save(): Boolean {
        val now = status.value
        if (diskWorks) onDisk = Saved(now.copy(release = now.release?.copy(verified = false)), answered)
        return diskWorks
    }

    private class Saved(
        val status: LockStatus,
        val answered: Map<String, Long>,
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
        val switches = new.mode != old.mode && (old.mode != null || lock.leaving != null)
        val released = lock.leaving == Leaving.MODE_CHANGE && lock.release?.verified == true
        val frozen = lock.mustReturn || lock.leaving != null || lock.damaged
        return when {
            switches && (lock.mustReturn || !released) -> SettingsUpdate.MUST_LEAVE_FIRST
            frozen && !new.apps.containsAll(old.apps) -> SettingsUpdate.MUST_RETURN_FIRST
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
