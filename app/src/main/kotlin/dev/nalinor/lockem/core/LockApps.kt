package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Hider
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

private const val PREPARE_MS = 2_000L

internal suspend fun PersistentLockEngine.beginLock(
    reason: LockReason,
    request: Request?,
): LockReport {
    val denial = staleness(request) ?: lockDenial(reason)
    val mode = settings.mode
    val hider = hiders[mode]
    return when {
        denial != null -> refuse(denial, request)
        mode == null || hider == null -> refuse(Refusal.NO_ACCESS, request)
        else -> executeLock(LockBatch(mode, hider, ready?.session), reason, request)
    }
}

private suspend fun PersistentLockEngine.executeLock(
    batch: LockBatch,
    reason: LockReason,
    request: Request?,
): LockReport {
    batch.select(this)
    if (batch.targets.size > Settings.MAX_APPS) return refuse(Refusal.TOO_MANY, request)
    val next = now.withHeld(batch.mode, batch.targets).transition(LockState.LOCKING).copy(lastReport = null)
    val begin = record.copy(status = next, reason = reason.name).remember(request?.id)
    return if (disk.save(begin)) runBatch(batch, request) else refuse(Refusal.NOT_SAVED, request)
}

private suspend fun PersistentLockEngine.runBatch(
    batch: LockBatch,
    request: Request?,
): LockReport {
    request?.answer?.invoke()
    if (now.trial == null) {
        val prepared = withTimeoutOrNull(PREPARE_MS) { runExtras { prepare(batch.targets.toSet()) } }
        if (prepared == null) disk.log.write(LogLevel.WARNING, LogPart.LOCK, LogEvent.EXTRA_FAILED)
    }
    batch.execute(this)
    if (now.trial == null) runExtras { onLock() }
    return batch.finish(this)
}

private fun PersistentLockEngine.lockDenial(reason: LockReason): Refusal? =
    when {
        now.leaving != null -> Refusal.LEAVING
        now.damaged -> Refusal.DAMAGED
        now.paused && now.trial == null -> Refusal.PAUSED
        pending.isNotEmpty() || !allows(reason) -> Refusal.NOT_NOW
        record.future || (disk.unsaved && !disk.save(record)) -> Refusal.NOT_SAVED
        !lockAccess() -> Refusal.NO_ACCESS
        else -> null
    }

private fun PersistentLockEngine.lockAccess(): Boolean {
    val mode = settings.mode
    val checked = mode == Mode.FULL || ready?.session == disk.reconciledSession
    return checked && hasAccess(mode) && now.heldByMode.keys.all { it == mode }
}

private fun PersistentLockEngine.allows(reason: LockReason): Boolean =
    when {
        now.trial != null -> now.state == LockState.UNLOCKED && reason == LockReason.COMBO
        !settings.setupDone -> false
        now.state == LockState.UNLOCKED -> true
        now.state != LockState.LOCKED || now.selfHidden -> false
        else -> reason == LockReason.COMBO && settings.hideSelf && settings.lockCombo != settings.unlockCombo
    }

private class LockBatch(
    val mode: Mode,
    val hider: Hider,
    val session: Long?,
) {
    val targets = mutableSetOf<String>()
    private val failures = mutableMapOf<String, HideResult>()
    private val gone = mutableSetOf<String>()

    suspend fun select(engine: PersistentLockEngine) {
        targets += engine.now.held
        val chosen = engine.now.trial?.let(::listOf) ?: engine.settings.apps
        for (app in chosen) {
            val protection = engine.catalog.protection(app)
            when {
                protection != Protection.NONE -> failures[app] = HideResult.Skipped(protection)
                app !in targets -> addVisible(app, engine)
            }
        }
    }

    private suspend fun addVisible(
        app: String,
        engine: PersistentLockEngine,
    ) {
        when (hider.presence(app)) {
            Presence.VISIBLE -> targets += app
            Presence.GONE -> engine.store.forgetGone(app)
            Presence.UNKNOWN -> failures[app] = HideResult.Unknown
            Presence.HIDDEN -> Unit
        }
    }

    suspend fun execute(engine: PersistentLockEngine) {
        var stopped = false
        for (app in targets) {
            val protection = engine.catalog.protection(app)
            val lost = mode != Mode.FULL && engine.ready?.session != session
            val result =
                when {
                    stopped || lost || !engine.hasAccess(mode) -> HideResult.NoAccess
                    protection != Protection.NONE -> HideResult.Skipped(protection)
                    else -> hider.hide(app)
                }
            failures.remove(app)
            if (result == HideResult.Gone) {
                gone += app
                engine.store.forgetGone(app)
            } else if (result != HideResult.Done) {
                failures[app] = result
            }
            stopped = stopped || result == HideResult.NoAccess || (result == HideResult.Unknown && mode != Mode.FULL)
        }
    }

    suspend fun finish(engine: PersistentLockEngine): LockReport {
        val trial = engine.now.trial
        val missed = trial != null && failures[trial].unchanged() && hider.presence(trial) == Presence.VISIBLE
        val debt = if (missed) emptySet() else targets - gone
        val state = if (trial != null && debt.isEmpty()) LockState.UNLOCKED else LockState.LOCKED
        val outcome = if (failures.isEmpty()) LockReport.Completed else LockReport.Partial(failures)
        val held = engine.now.withHeld(mode, debt)
        val notice = outcome as? LockReport.Partial ?: held.unread
        val next = held.transition(state).copy(lastReport = outcome, unread = notice)
        val end = engine.record.copy(status = next)
        val incomplete = next.copy(lastReport = LockReport.Interrupted, unread = LockReport.Interrupted)
        val interrupted = end.copy(status = incomplete)
        val fallback = if (failures.isEmpty()) interrupted else end
        val saved = engine.disk.save(end, keepOnFailure = true, fallback = fallback)
        if (saved && failures.isEmpty()) {
            engine.disk.log.write(LogLevel.INFO, LogPart.LOCK, LogEvent.LOCKED)
        } else {
            engine.disk.log.write(LogLevel.WARNING, LogPart.LOCK, LogEvent.HIDE_FAILED, failures.size)
        }
        return if (saved) outcome else requireNotNull(fallback.status.lastReport)
    }
}

private fun HideResult?.unchanged(): Boolean =
    this is HideResult.Failed || this is HideResult.Skipped || this == HideResult.NoAccess

// An optional feature may fail in a vendor API. It must not strand the other apps.
@Suppress("TooGenericExceptionCaught")
internal suspend fun PersistentLockEngine.runExtras(action: suspend LockExtra.() -> Unit) {
    for (extra in extras) {
        try {
            extra.action()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            disk.log.write(LogLevel.WARNING, LogPart.LOCK, LogEvent.EXTRA_FAILED)
        }
    }
}
