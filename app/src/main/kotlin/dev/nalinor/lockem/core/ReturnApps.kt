package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Hider

internal suspend fun PersistentLockEngine.beginReturn(
    reason: UnlockReason,
    request: Request?,
    alone: Boolean = false,
    source: Mode? = ready?.mode,
): LockReport {
    if (request != null && request.id in pending) {
        pending[request.id] = request
        return returnHeld(source = source)
    }
    val refusal = staleness(request)
    if (refusal != null) return refuse(refusal, request)
    if (reason == UnlockReason.COMPUTER && !disk.hasSettings && !alone) return LockReport.Pending(false)
    val more =
        when (reason) {
            UnlockReason.BUTTON -> now.strays
            UnlockReason.COMPUTER -> if (settings.mode == source) settings.apps.toSet() else emptySet()
            else -> emptySet()
        }
    if (!alone && now.state == LockState.UNLOCKED && more.isEmpty() && reason != UnlockReason.COMPUTER) {
        return refuse(Refusal.NOT_NOW, request)
    }
    if (request != null) pending[request.id] = request
    val owner = settings.mode
    val withTargets = if (owner == null) now else now.withHeld(owner, now.heldByMode[owner].orEmpty() + more)
    val pause = reason == UnlockReason.COMPUTER || reason == UnlockReason.BOOT_KEY
    val next = withTargets.copy(paused = now.paused || pause, strays = now.strays - more)
    return returnHeld(record.copy(status = next, reason = reason.name), source)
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
    val launcher = android?.restoreLauncher() ?: true
    val returns = Returns()
    val session = ready?.session
    for ((mode, held) in now.heldByMode) {
        val available = mode == Mode.FULL || (source == mode && session != null)
        val hider = hiders[mode].takeIf { available }
        returns.show(mode, held, hider, this) { mode == Mode.FULL || ready?.session == session }
    }
    val remaining = returns.remaining.values.flatten()
    if (now.trial == null) runExtras { onUnlock(returns.done - remaining.toSet()) }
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
    if (!launcher) android?.let { returns.failed[it.packageName] = HideResult.Unknown }
    val waiting = returns.waiting
    val completed = launcher && returns.remaining.isEmpty()
    val state =
        when {
            waiting -> LockState.UNLOCKING
            completed -> LockState.UNLOCKED
            else -> LockState.LOCKED
        }
    val result =
        when {
            waiting -> LockReport.Pending(saved)
            completed -> LockReport.Completed
            else -> LockReport.Partial(returns.failed)
        }
    val finished =
        now.transition(state, hidden = !launcher).copy(
            heldByMode = returns.remaining,
            waitingForAccess = waiting,
            lastReport = retain ?: result,
            trial = if (completed && endingTrial) null else now.trial,
        )
    val next = record.copy(status = finished)
    val accepted = if (completed) pending.keys.fold(next) { acc, id -> acc.remember(id) } else next
    val written = disk.save(accepted, keepOnFailure = true)
    if (completed) {
        endingTrial = false
        answerPending()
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
