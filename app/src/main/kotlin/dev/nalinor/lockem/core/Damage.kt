package dev.nalinor.lockem.core

/** Evidence expires on process death, on new damage and when access changes. */
internal fun PersistentLockEngine.damageReconciled(): Boolean {
    val mode = settings.mode
    val checked =
        when (mode) {
            null -> false
            Mode.FULL -> disk.ownerChecked
            else -> !catalog.isOwner && ready?.session == disk.reconciledSession
        }
    val clear = now.state == LockState.UNLOCKED && now.held.isEmpty() && now.trial == null
    return checked && hasAccess(mode) && clear && pending.isEmpty()
}

internal fun PersistentLockEngine.settleDamage() {
    if (now.damaged && now.leaving == null && now.release == null && damageReconciled()) {
        disk.save(record.copy(status = now.copy(damaged = false)))
    }
}
