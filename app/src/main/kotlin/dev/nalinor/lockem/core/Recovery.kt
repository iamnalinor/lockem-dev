package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.Presence

internal suspend fun PersistentLockEngine.recover(): LockReport {
    val interrupted = checkInterruption()
    return when {
        now.trial != null -> finishTrial()
        now.state == LockState.UNLOCKING -> returnHeld()
        android?.isOwner == true -> recoverOwner()
        settings.mode == Mode.FULL -> reconcile(Mode.FULL)
        else -> interrupted
    }
}

private suspend fun PersistentLockEngine.recoverOwner(): LockReport {
    val found = findOwnerDebts() ?: return LockReport.Pending(false)
    val unlocked = now.state == LockState.UNLOCKED
    merge(Mode.FULL, found)
    return if (unlocked && found.isNotEmpty()) returnHeld() else reconcile(Mode.FULL)
}

internal suspend fun PersistentLockEngine.findOwnerDebts(): Set<String>? {
    val owner = hiders[Mode.FULL]
    val entries = if (android?.refresh() == true) catalog.apps.value else null
    if (owner == null || entries == null) return null
    val packages = entries.associate { it.packageName to owner.presence(it.packageName) }
    return packages.filterValues { it == Presence.HIDDEN }.keys.takeUnless { Presence.UNKNOWN in packages.values }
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
        disk.save(record.remember(request.id), keepOnFailure = true)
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
    val next = now.transition(LockState.LOCKED, hidden = visible != true).copy(lastReport = report, unread = report)
    disk.save(record.copy(status = next), keepOnFailure = true)
    return report
}

private suspend fun PersistentLockEngine.reconcile(mode: Mode): LockReport {
    val eligible = now.state == LockState.LOCKED && !now.selfHidden && now.trial == null
    val hider = hiders[mode]
    return when {
        !eligible || now.heldByMode.keys.any { it != mode } -> LockReport.Completed
        hider == null -> LockReport.Pending(false)
        now.held.all { hider.presence(it) in VISIBLE_OR_GONE } -> returnHeld(source = mode, retain = now.lastReport)
        else -> LockReport.Completed
    }
}

private val VISIBLE_OR_GONE = setOf(Presence.VISIBLE, Presence.GONE)

internal suspend fun PersistentLockEngine.finishTrial(): LockReport {
    if (now.trial == null) return LockReport.Completed
    return when {
        now.state != LockState.UNLOCKED || now.held.isNotEmpty() -> endAfterReturn()
        disk.save(record.copy(status = now.copy(trial = null))) -> LockReport.Completed
        else -> PersistentLockEngine.NOT_SAVED
    }
}

private suspend fun PersistentLockEngine.endAfterReturn(): LockReport {
    endingTrial = true
    return returnHeld()
}
