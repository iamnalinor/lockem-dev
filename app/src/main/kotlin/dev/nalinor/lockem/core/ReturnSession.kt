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
        if (!ready.matches(session.session, session.mode)) {
            return@operation LockReport.Refused(Refusal.STALE)
        }
        val alone =
            session.alone?.let {
                AloneUnlock(it.cause.reason(), returnRequest(session.session, session.mode, it.id, null))
            }
        val report = accept(DaemonFindings(session.mode, session.held, alone))
        syncReturn(session)
        report
    }

suspend fun PersistentLockEngine.returnRequested(
    session: DaemonConnection.Ready,
    event: DaemonEvent.Trigger,
): LockReport =
    disk.operation(LockReport.Pending(false)) {
        val current = ready?.takeIf { it.session == event.session }
        val expectedMode = current?.mode ?: settings.mode
        if (event.action != TriggerAction.UNLOCK || event.mode != expectedMode) {
            return@operation LockReport.Refused(Refusal.STALE)
        }
        val reason = event.cause.reason()
        val turn = if (reason == UnlockReason.COMBO) event.turn else null
        val request = returnRequest(event.session, event.mode, event.id, turn)
        val report = beginReturn(reason, request)
        if (current != null && session.matches(event.session, event.mode)) syncReturn(session)
        report
    }

private fun DaemonConnection.Ready?.matches(
    number: Long,
    expected: Mode,
): Boolean = this?.session == number && mode == expected

/** A pending answer can outlive its session. A repeat supplies a new callback. */
private fun PersistentLockEngine.returnRequest(
    session: Long,
    mode: Mode,
    id: RequestId,
    turn: Long?,
): Request {
    return Request(id, turn) {
        if (ready.matches(session, mode)) daemon.acknowledge(id)
    }
}

private fun TriggerCause.reason(): UnlockReason =
    when (this) {
        TriggerCause.COMPUTER -> UnlockReason.COMPUTER
        TriggerCause.BOOT_KEY -> UnlockReason.BOOT_KEY
        TriggerCause.COMBO, TriggerCause.AUTO -> UnlockReason.COMBO
    }

private suspend fun PersistentLockEngine.syncReturn(session: DaemonConnection.Ready) {
    sendTargets(session)
    val target = if (now.state == LockState.UNLOCKED) ComboTarget.NONE else ComboTarget.UNLOCK
    daemon.arm(session.session, now.turn, target)
}

internal suspend fun PersistentLockEngine.sendTargets(session: DaemonConnection.Ready) {
    if (session.session != ready?.session) return
    if (session.ability == DaemonAbility.FULL && session.mode == settings.mode && hasList) {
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
