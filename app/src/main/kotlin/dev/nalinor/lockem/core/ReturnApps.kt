package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Hider

internal val PersistentLockEngine.hasList get() = disk.hasSettings && settings.setupDone

internal suspend fun PersistentLockEngine.beginReturn(
    reason: UnlockReason,
    request: Request?,
    alone: Boolean = false,
    source: Mode? = ready?.mode,
): LockReport {
    val repeat = request != null && request.id in pending
    val refusal = staleness(request)
    val noList = reason == UnlockReason.COMPUTER && !hasList
    return when {
        repeat -> resumeRequest(requireNotNull(request), source)
        refusal != null -> refuse(refusal, request)
        noList && !alone -> LockReport.Pending(false)
        !alone && nothingToReturn(reason) -> refuse(Refusal.NOT_NOW, request)
        else -> resumeRequest(request, source, returnTargets(reason, source))
    }
}

private fun PersistentLockEngine.nothingToReturn(reason: UnlockReason): Boolean {
    val explicit = reason == UnlockReason.BUTTON && (now.strays.isNotEmpty() || recheckRequested())
    return now.state == LockState.UNLOCKED && reason != UnlockReason.COMPUTER && !explicit
}

private suspend fun PersistentLockEngine.resumeRequest(
    request: Request?,
    source: Mode?,
    start: LockRecord = record,
): LockReport {
    if (request != null) pending[request.id] = request
    return returnHeld(start, source)
}

private fun PersistentLockEngine.recheckRequested(): Boolean = now.damaged && now.leaving == null

private suspend fun PersistentLockEngine.returnTargets(
    reason: UnlockReason,
    source: Mode?,
): LockRecord {
    if (reason == UnlockReason.BUTTON && recheckRequested() && catalog.isOwner) scanOwner()
    val owner = settings.mode
    val ownList = hasList && (source == null || owner == source)
    val more =
        when (reason) {
            UnlockReason.BUTTON -> now.strays
            UnlockReason.COMPUTER -> if (ownList) settings.apps.toSet() else emptySet()
            else -> emptySet()
        }
    val targets = if (owner == null) now else now.withHeld(owner, now.heldByMode[owner].orEmpty() + more)
    val pause = reason == UnlockReason.COMPUTER || reason == UnlockReason.BOOT_KEY
    val next = targets.copy(paused = now.paused || pause, strays = now.strays - more)
    return record.copy(status = next, reason = reason.name)
}

internal suspend fun PersistentLockEngine.returnHeld(
    start: LockRecord = record,
    source: Mode? = ready?.mode,
    retain: LockReport? = null,
): LockReport {
    val next = start.copy(status = start.status.transition(LockState.UNLOCKING).copy(waitingForAccess = false))
    val accepted = pending.keys.fold(next) { acc, id -> acc.remember(id) }
    val saved = disk.save(accepted, keepOnFailure = true, fallback = next)
    if (start.reason == UnlockReason.COMPUTER.name) ready?.let { sendTargets(it) }
    if (saved) answerPending()
    val launcher = catalog.restoreLauncher()
    val returns = Returns()
    val session = ready?.session
    for ((mode, held) in now.heldByMode) {
        val available = if (mode == Mode.FULL) catalog.isOwner else source == mode && session != null
        val hider = hiders[mode].takeIf { available }
        returns.show(mode, held, hider, this) { if (mode == Mode.FULL) catalog.isOwner else ready?.session == session }
    }
    val outstanding = returns.remaining.values.flatten()
    val confirmed = returns.done - outstanding.toSet()
    if (now.trial == null && confirmed.isNotEmpty()) runExtras { onUnlock(confirmed) }
    return finishReturn(returns, launcher, saved, retain)
}

private class Returns {
    val remaining = mutableMapOf<Mode, Set<String>>()
    val failed = mutableMapOf<String, HideResult>()
    val done = mutableSetOf<String>()
    var waiting = false

    suspend fun show(
        mode: Mode,
        held: Set<String>,
        hider: Hider?,
        engine: PersistentLockEngine,
        connected: () -> Boolean,
    ) {
        val left = mutableSetOf<String>()
        for (app in held) {
            val result = if (connected()) hider?.show(app) ?: HideResult.NoAccess else HideResult.NoAccess
            when (result) {
                HideResult.Done -> {
                    done += app
                }

                HideResult.Gone -> {
                    engine.store.forgetGone(app)
                }

                else -> {
                    left += app
                    failed[app] = result
                    if (result == HideResult.NoAccess || !connected()) waiting = true
                }
            }
        }
        if (left.isNotEmpty()) remaining[mode] = left
    }
}

private suspend fun PersistentLockEngine.finishReturn(
    returns: Returns,
    launcher: Boolean,
    saved: Boolean,
    retain: LockReport?,
): LockReport {
    if (!launcher) returns.failed[catalog.packageName] = HideResult.Unknown
    val waiting = returns.waiting
    val completed = launcher && returns.remaining.isEmpty()
    val result = returns.outcome(saved, completed)
    val state = result.returnState()
    val finished =
        now.transition(state, hidden = !launcher).copy(
            heldByMode = returns.remaining,
            strays = if (completed) disk.strays() else now.strays,
            waitingForAccess = waiting,
            lastReport = if (completed) retain ?: result else result,
            trial = if (completed && endingTrial) null else now.trial,
        )
    val next = record.copy(status = finished)
    val accepted = if (completed) pending.keys.fold(next) { acc, id -> acc.remember(id) } else next
    val written = disk.save(accepted, keepOnFailure = true)
    if (completed) {
        endingTrial = false
        answerPending()
        settleDamage()
    }
    logReturn(result)
    return if (waiting && written && pending.isEmpty()) LockReport.Pending(true) else result
}

private fun PersistentLockEngine.logReturn(report: LockReport) {
    when (report) {
        LockReport.Completed -> disk.log.write(LogLevel.INFO, LogPart.LOCK, LogEvent.UNLOCKED)
        is LockReport.Pending -> disk.log.write(LogLevel.WARNING, LogPart.LOCK, LogEvent.RETURN_PENDING)
        else -> disk.log.write(LogLevel.ERROR, LogPart.LOCK, LogEvent.RETURN_FAILED)
    }
}

private fun Returns.outcome(
    saved: Boolean,
    completed: Boolean,
): LockReport =
    when {
        waiting -> LockReport.Pending(saved)
        completed -> LockReport.Completed
        else -> LockReport.Partial(failed)
    }

private fun LockReport.returnState(): LockState =
    when (this) {
        is LockReport.Pending -> LockState.UNLOCKING
        LockReport.Completed -> LockState.UNLOCKED
        else -> LockState.LOCKED
    }
