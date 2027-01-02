package dev.nalinor.lockem.core

internal fun LockRecord.answered(id: RequestId): Boolean = id.sequence <= (answered[id.daemon] ?: 0L)

internal fun LockRecord.remember(id: RequestId?): LockRecord =
    if (id == null || answered(id)) this else copy(answered = answered + (id.daemon to id.sequence))

internal fun PersistentLockEngine.staleness(request: Request?): Refusal? =
    when {
        request == null -> null
        record.answered(request.id) -> Refusal.NOT_NOW
        request.turn != null && request.turn != now.turn -> Refusal.STALE
        else -> null
    }

internal suspend fun PersistentLockEngine.refuse(
    refusal: Refusal,
    request: Request?,
): LockReport {
    if (request != null) {
        if (!record.answered(request.id)) disk.save(record.remember(request.id), keepOnFailure = true)
        request.answer()
    }
    disk.log.write(LogLevel.WARNING, LogPart.LOCK, LogEvent.LOCK_REFUSED)
    return LockReport.Refused(refusal)
}

internal suspend fun PersistentLockEngine.answerPending() {
    val accepted = pending.values.toList()
    pending.clear()
    accepted.forEach { it.answer() }
}
