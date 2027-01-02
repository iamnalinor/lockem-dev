package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.Presence

internal suspend fun PersistentLockEngine.recover(): LockReport {
    val interrupted = checkInterruption()
    val wasUnlocked = now.state == LockState.UNLOCKED
    val scan = if (catalog.isOwner) scanOwner() else null
    return when {
        now.trial != null -> finishTrial()
        now.state == LockState.UNLOCKING -> returnHeld()
        wasUnlocked && !scan?.held.isNullOrEmpty() -> returnHeld()
        scan != null || settings.mode == Mode.FULL -> reconcile(Mode.FULL)
        else -> interrupted
    }
}

internal data class OwnerScan(
    val held: Set<String>,
    val complete: Boolean,
)

internal suspend fun PersistentLockEngine.scanOwner(): OwnerScan {
    val owner = hiders[Mode.FULL]
    val entries = if (catalog.refresh()) catalog.apps.value else null
    disk.ownerChecked = false
    if (owner == null || entries == null) return OwnerScan(emptySet(), false)
    val packages = entries.associate { it.packageName to owner.presence(it.packageName) }
    val held = packages.filterValues { it == Presence.HIDDEN }.keys
    disk.ownerChecked = Presence.UNKNOWN !in packages.values && catalog.isOwner
    merge(Mode.FULL, held)
    return OwnerScan(held, disk.ownerChecked)
}

internal suspend fun PersistentLockEngine.accept(findings: DaemonFindings): LockReport =
    adoptOrResume(findings).also { settleDamage() }

private suspend fun PersistentLockEngine.adoptOrResume(findings: DaemonFindings): LockReport {
    val session = ready
    if (session?.mode == findings.mode) disk.reconciledSession = session.session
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
    val visible = catalog.launcherVisible()
    val interrupted = now.state == LockState.LOCKING
    val missed = now.state == LockState.LOCKED && now.selfHidden && visible == true
    if (!interrupted && !missed) return LockReport.Completed
    val partial = now.lastReport as? LockReport.Partial
    val report = partial ?: LockReport.Interrupted
    // A failed return also leaves selfHidden set. It is not a new lock failure.
    val returnFailed = missed && partial?.failed?.containsKey(catalog.packageName) == true
    val unread = if (returnFailed) now.unread else report
    val next = now.transition(LockState.LOCKED, hidden = visible != true).copy(lastReport = report, unread = unread)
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
