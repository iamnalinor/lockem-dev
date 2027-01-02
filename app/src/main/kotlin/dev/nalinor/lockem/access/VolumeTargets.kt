package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.PersistentLockEngine
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.core.beginLock
import dev.nalinor.lockem.core.beginReturn
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.TriggerAction

internal fun PersistentLockEngine.volumeTarget(): ComboTarget {
    val unlocked = now.state == LockState.UNLOCKED
    return when {
        now.state == LockState.LOCKING -> ComboTarget.NONE
        now.state == LockState.UNLOCKING && !now.waitingForAccess -> ComboTarget.NONE
        returnOnly() -> if (unlocked) ComboTarget.NONE else ComboTarget.UNLOCK
        now.trial != null -> if (unlocked) ComboTarget.LOCK else ComboTarget.UNLOCK
        unlocked -> if (settings.setupDone && !now.paused) ComboTarget.LOCK else ComboTarget.NONE
        canListenToBoth() -> ComboTarget.BOTH
        else -> ComboTarget.UNLOCK
    }
}

private fun PersistentLockEngine.returnOnly(): Boolean =
    now.leaving != null || ready?.ability == DaemonAbility.RETURN_ONLY ||
        now.heldByMode.keys.any { it != settings.mode } || pending.isNotEmpty()

private fun PersistentLockEngine.canListenToBoth(): Boolean =
    !now.selfHidden && !now.waitingForAccess && !now.paused &&
        settings.hideSelf && settings.lockCombo != settings.unlockCombo

/** Check the turn after reloading the file under the engine's lock, without inventing a daemon id. */
internal suspend fun PersistentLockEngine.volumeCombo(
    action: TriggerAction,
    turn: Long,
): LockReport =
    disk.operation(LockReport.Pending(false)) {
        when {
            now.turn != turn -> LockReport.Refused(Refusal.STALE)
            action == TriggerAction.UNLOCK -> beginReturn(UnlockReason.COMBO, null)
            else -> beginLock(LockReason.COMBO, null)
        }
    }
