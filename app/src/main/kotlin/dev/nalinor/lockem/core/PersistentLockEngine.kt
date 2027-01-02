package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.AndroidAppCatalog
import dev.nalinor.lockem.apps.AppCatalog
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonClient
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.hide.Hider
import java.io.File

/** The commands below share one transaction boundary, including the rescue process. */
class PersistentLockEngine private constructor(
    internal val disk: LockStorage,
    internal val catalog: AppCatalog,
    internal val hiders: Map<Mode, Hider>,
    internal val daemon: DaemonClient,
    internal val extras: List<LockExtra>,
) : LockEngine {
    val store: SettingsStore = disk
    override val status = disk.status

    internal val now get() = status.value
    internal val record get() = disk.record
    internal val settings get() = disk.settings.value
    internal val ready get() = daemon.connection.value as? DaemonConnection.Ready
    internal val android get() = catalog as? AndroidAppCatalog
    internal val pending = mutableMapOf<RequestId, Request>()
    internal var endingTrial = false
    internal var reconciledSession: Long? = null

    override suspend fun lock(
        reason: LockReason,
        request: Request?,
    ): LockReport = disk.operation(NOT_SAVED) { beginLock(reason, request) }

    override suspend fun unlock(
        reason: UnlockReason,
        request: Request?,
    ): LockReport = disk.operation(LockReport.Pending(false)) { beginReturn(reason, request) }

    override suspend fun resumeInterrupted(): LockReport =
        disk.operation(NOT_SAVED) {
            disk.reserve()
            disk.log.write(LogLevel.INFO, LogPart.LOCK, LogEvent.RESUMED)
            recover()
        }

    override suspend fun adopt(findings: DaemonFindings): LockReport =
        disk.operation(LockReport.Pending(false)) { accept(findings) }

    override suspend fun setPaused(paused: Boolean): Boolean =
        disk.operation(false) { disk.save(record.copy(status = now.copy(paused = paused))) }

    override suspend fun dismissReport(shown: LockReport): Boolean =
        disk.operation(false) { now.unread == shown && disk.save(record.copy(status = now.copy(unread = null))) }

    override suspend fun startTrial(packageName: String): LockReport =
        disk.operation(NOT_SAVED) {
            when {
                now.leaving != null -> LockReport.Refused(Refusal.LEAVING)
                now.damaged -> LockReport.Refused(Refusal.DAMAGED)
                now.mustReturn || !validName(packageName) -> LockReport.Refused(Refusal.NOT_NOW)
                disk.save(record.copy(status = now.copy(trial = packageName))) -> LockReport.Completed
                else -> NOT_SAVED
            }
        }

    override suspend fun endTrial(): LockReport = disk.operation(NOT_SAVED) { finishTrial() }

    override suspend fun leave(purpose: Leaving): LockReport =
        disk.operation(NOT_SAVED) {
            val next = now.copy(leaving = purpose, release = now.release?.copy(verified = false))
            when {
                now.release != null && purpose != Leaving.RESET -> LockReport.Refused(Refusal.LEAVING)
                !disk.save(record.copy(status = next)) -> NOT_SAVED
                now.trial != null -> finishTrial()
                now.state == LockState.UNLOCKED -> LockReport.Completed
                else -> returnHeld()
            }
        }

    override suspend fun stay(): Boolean =
        disk.operation(false) {
            val release = now.release
            val switched = release?.verified == true && switchedFrom(release)
            val canStay = switched || (now.leaving != null && release == null && !now.damaged)
            val cleared = now.copy(leaving = null, release = null, damaged = false)
            canStay && hasAccess(settings.mode) && disk.save(record.copy(status = cleared))
        }

    override suspend fun giveUpRights(
        force: Boolean,
        step: suspend () -> Boolean,
    ): Boolean =
        disk.operation(false) {
            if (!mayRelease(force) || !debtsChecked(force)) return@operation false
            val release = now.release?.copy(verified = false) ?: RightsRelease(settings.mode)
            if (!switchedFrom(release)) {
                if (!disk.save(record.copy(status = now.copy(release = release)))) return@operation false
                if (unseenGreeting() || !step()) return@operation false
            }
            val result =
                if (force) {
                    LockStatus(turn = now.turn + 1, paused = now.paused, leaving = now.leaving)
                } else {
                    now
                }
            disk.save(record.copy(status = result.copy(release = release.copy(verified = true))))
        }

    companion object {
        internal val NOT_SAVED = LockReport.Refused(Refusal.NOT_SAVED)

        suspend fun open(
            files: File,
            catalog: AppCatalog,
            hiders: Map<Mode, Hider>,
            daemon: DaemonClient,
            extras: List<LockExtra> = emptyList(),
        ): PersistentLockEngine {
            val disk = LockStorage(files, hiders, FileEventLog(files))
            val engine = PersistentLockEngine(disk, catalog, hiders, daemon, extras)
            disk.operation(Unit) { disk.reserve() }
            return engine
        }
    }
}

// Same package grammar as protocol.h. Never accept another line as part of a name.
private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9._]{0,254}")

internal fun validName(name: String): Boolean = PACKAGE.matches(name)

private fun PersistentLockEngine.switchedFrom(release: RightsRelease): Boolean =
    now.leaving == Leaving.MODE_CHANGE && settings.mode != null && settings.mode != release.from

private fun PersistentLockEngine.unseenGreeting(): Boolean {
    val session = ready ?: return false
    return session.session != reconciledSession && (session.held.isNotEmpty() || session.alone != null)
}

private suspend fun PersistentLockEngine.debtsChecked(force: Boolean): Boolean {
    if (unseenGreeting()) return false
    return force || android?.isOwner != true || findOwnerDebts()?.isEmpty() == true
}

private fun PersistentLockEngine.mayRelease(force: Boolean): Boolean =
    when {
        now.leaving == null || record.future -> false
        force -> now.leaving == Leaving.RESET
        now.damaged || pending.isNotEmpty() || now.mustReturn -> false
        else -> true
    }

internal fun PersistentLockEngine.hasAccess(mode: Mode?): Boolean {
    val session = ready
    return when (mode) {
        null -> false
        Mode.FULL -> android?.isOwner == true
        else -> session?.mode == mode && session.ability == DaemonAbility.FULL
    }
}
