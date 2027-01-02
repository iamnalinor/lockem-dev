package dev.nalinor.lockem.core

import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonConfig
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.DaemonEvent
import dev.nalinor.lockem.daemon.TriggerAction
import dev.nalinor.lockem.daemon.TriggerCause

/** Called once per verified Ready.session, before listening for requests. */
suspend fun PersistentLockEngine.connected(session: DaemonConnection.Ready): LockReport =
    disk.operation(LockReport.Pending(false)) {
        if (ready?.session != session.session) return@operation LockReport.Refused(Refusal.STALE)
        val alone =
            session.alone?.let {
                AloneUnlock(it.cause.reason(), Request(it.id, null) { daemon.acknowledge(it.id) })
            }
        val report = accept(DaemonFindings(session.mode, session.held, alone))
        reconciledSession = session.session
        syncReturn(session)
        report
    }

suspend fun PersistentLockEngine.returnRequested(
    session: DaemonConnection.Ready,
    event: DaemonEvent.Trigger,
): LockReport =
    disk.operation(LockReport.Pending(false)) {
        if (ready?.session != session.session || event.action != TriggerAction.UNLOCK) {
            return@operation LockReport.Refused(Refusal.STALE)
        }
        val reason = event.cause.reason()
        val turn = if (reason == UnlockReason.COMBO) event.turn else null
        val report = beginReturn(reason, Request(event.id, turn) { daemon.acknowledge(event.id) })
        syncReturn(session)
        report
    }

private fun TriggerCause.reason(): UnlockReason =
    when (this) {
        TriggerCause.COMPUTER -> UnlockReason.COMPUTER
        TriggerCause.BOOT_KEY -> UnlockReason.BOOT_KEY
        TriggerCause.COMBO, TriggerCause.AUTO -> UnlockReason.COMBO
    }

private suspend fun PersistentLockEngine.syncReturn(session: DaemonConnection.Ready) {
    sendTargets(session)
    armReturn(session)
}

internal suspend fun PersistentLockEngine.muteCombos(mute: Boolean) {
    disk.operation(Unit) {
        combosMuted = mute
        ready?.takeIf { it.session == reconciledSession }?.let { armReturn(it) }
    }
}

private suspend fun PersistentLockEngine.armReturn(session: DaemonConnection.Ready) {
    val target = if (combosMuted || now.state == LockState.UNLOCKED) ComboTarget.NONE else ComboTarget.UNLOCK
    daemon.arm(session.session, now.turn, target)
}

internal suspend fun PersistentLockEngine.sendTargets(session: DaemonConnection.Ready) {
    if (session.session != ready?.session) return
    if (session.ability == DaemonAbility.FULL && session.mode == settings.mode && disk.hasSettings) {
        daemon.configure(
            DaemonConfig(
                settings.revision,
                settings.lockCombo,
                settings.unlockCombo,
                settings.vibrate,
                settings.autoLock,
                if (session.mode == Mode.FULL) emptySet() else settings.apps.toSet(),
            ),
        )
    }
    if (session.mode != Mode.FULL) daemon.keep(session.session, debts(session.mode))
}

/** SocketDaemonClient calls this under its session mutex. Never wait for files/operation here. */
fun LockEngine.debts(mode: Mode): Set<String> {
    val held = status.value.heldByMode[mode]
    return held.orEmpty().toSet()
}
