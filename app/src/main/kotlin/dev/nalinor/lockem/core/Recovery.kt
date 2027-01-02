package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.Presence

internal suspend fun PersistentLockEngine.recover(): LockReport {
    if (now.trial != null) return finishTrial()
    val interrupted = checkInterruption()
    if (now.state == LockState.UNLOCKING) return returnHeld()
    if (android?.isOwner == true) {
        val found = findOwnerDebts() ?: return LockReport.Pending(false)
        val unlocked = now.state == LockState.UNLOCKED
        merge(Mode.FULL, found)
        if (unlocked && found.isNotEmpty()) return returnHeld()
    }
    return if (settings.mode == Mode.FULL) reconcile(Mode.FULL) else interrupted
}

internal suspend fun PersistentLockEngine.findOwnerDebts(): Set<String>? {
    val owner = hiders[Mode.FULL] ?: return null
    if (android?.refresh() != true) return null
    val entries = catalog.apps.value ?: return null
    val hidden = mutableSetOf<String>()
    for (app in entries) {
        when (owner.presence(app.packageName)) {
            Presence.HIDDEN -> hidden += app.packageName
            Presence.UNKNOWN -> return null
            else -> Unit
        }
    }
    return hidden
}

internal suspend fun PersistentLockEngine.accept(findings: DaemonFindings): LockReport {
    checkInterruption()
    merge(findings.mode, findings.held)
    val alone = findings.alone
    if (alone != null) {
        val request = alone.request
        if (!record.answered(request.id) || request.id in pending) {
            disk.log.write(LogLevel.INFO, LogPart.LOCK, LogEvent.DAEMON_ACTED_ALONE)
            return beginReturn(alone.reason, request, alone = true, source = findings.mode)
        }
        request.answer()
    }
    return when {
        endingTrial -> finishTrial()
        now.state == LockState.UNLOCKING || pending.isNotEmpty() -> returnHeld(source = findings.mode)
        else -> reconcile(findings.mode)
    }
}

private fun PersistentLockEngine.merge(
    mode: Mode,
    held: Set<String>,
) {
    val previously = now.heldByMode[mode].orEmpty()
    if (previously.containsAll(held)) return
    val state = if (now.state == LockState.UNLOCKED) LockState.LOCKED else now.state
    val combined = now.withHeld(mode, previously + held).transition(state)
    disk.save(record.copy(status = combined), keepOnFailure = true)
}

private fun PersistentLockEngine.checkInterruption(): LockReport {
    val visible = if (android == null) true else android?.launcherVisible()
    val interrupted = now.state == LockState.LOCKING
    val missed = now.state == LockState.LOCKED && now.selfHidden && visible == true
    if (!interrupted && !missed) return LockReport.Completed
    val report = now.lastReport as? LockReport.Partial ?: LockReport.Interrupted
    val next = now.transition(LockState.LOCKED, hidden = visible != true).copy(lastReport = report)
    disk.save(record.copy(status = next, failure = report), keepOnFailure = true)
    return report
}

private suspend fun PersistentLockEngine.reconcile(mode: Mode): LockReport {
    if (now.state != LockState.LOCKED || now.selfHidden || now.trial != null) return LockReport.Completed
    if (now.heldByMode.keys.any { it != mode }) return LockReport.Completed
    val hider = hiders[mode] ?: return LockReport.Pending(false)
    val visible =
        now.held.all {
            when (hider.presence(it)) {
                Presence.VISIBLE, Presence.GONE -> true
                else -> false
            }
        }
    return if (visible) returnHeld(source = mode, retain = now.lastReport) else LockReport.Completed
}

internal suspend fun PersistentLockEngine.finishTrial(): LockReport {
    if (now.trial == null) return LockReport.Completed
    if (now.state != LockState.UNLOCKED || now.held.isNotEmpty()) {
        endingTrial = true
        return returnHeld()
    }
    val cleared = disk.save(record.copy(status = now.copy(trial = null)))
    return if (cleared) LockReport.Completed else PersistentLockEngine.NOT_SAVED
}
