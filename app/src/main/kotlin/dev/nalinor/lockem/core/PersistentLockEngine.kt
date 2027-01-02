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
    val failure = disk.failure

    internal val now get() = status.value
    internal val record get() = disk.record
    internal val settings get() = disk.settings.value
    internal val ready get() = daemon.connection.value as? DaemonConnection.Ready
    internal val android get() = catalog as? AndroidAppCatalog
    internal val pending = mutableMapOf<RequestId, Request>()
    internal var endingTrial = false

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

    suspend fun dismissFailure(shown: LockReport): Boolean =
        disk.operation(false) { record.failure == shown && disk.save(record.copy(failure = null)) }

    override suspend fun startTrial(packageName: String): LockReport =
        disk.operation(NOT_SAVED) {
            when {
                now.leaving != null -> LockReport.Refused(Refusal.LEAVING)
                now.mustReturn || record.damaged || !validName(packageName) -> LockReport.Refused(Refusal.NOT_NOW)
                disk.save(record.copy(status = now.copy(trial = packageName))) -> LockReport.Completed
                else -> NOT_SAVED
            }
        }

    override suspend fun endTrial(): LockReport = disk.operation(NOT_SAVED) { finishTrial() }

    override suspend fun leave(purpose: Leaving): LockReport =
        disk.operation(NOT_SAVED) {
            when {
                now.release != null -> LockReport.Refused(Refusal.LEAVING)
                !disk.save(record.copy(status = now.copy(leaving = purpose))) -> NOT_SAVED
                now.trial != null -> finishTrial()
                now.state == LockState.UNLOCKED -> LockReport.Completed
                else -> returnHeld()
            }
        }

    override suspend fun stay(): Boolean =
        disk.operation(false) {
            val release = now.release
            val switched =
                now.leaving == Leaving.MODE_CHANGE && release?.verified == true && settings.mode != release.from
            val canStay = !record.damaged && now.leaving != null && (release == null || switched)
            val cleared = now.copy(leaving = null, release = null)
            canStay && hasAccess(settings.mode) && disk.save(record.copy(status = cleared))
        }

    override suspend fun giveUpRights(
        force: Boolean,
        step: suspend () -> Boolean,
    ): Boolean =
        disk.operation(false) {
            if (!mayRelease(force)) return@operation false
            val release = now.release?.copy(verified = false) ?: RightsRelease(settings.mode)
            if (release.from == settings.mode) {
                if (!disk.save(record.copy(status = now.copy(release = release))) || !step()) return@operation false
            }
            val result =
                if (force) {
                    LockStatus(turn = now.turn + 1, paused = now.paused, leaving = now.leaving)
                } else {
                    now
                }
            disk.save(record.copy(status = result.copy(release = release.copy(verified = true))))
        }

    private fun mayRelease(force: Boolean): Boolean =
        when {
            now.leaving == null || record.future -> false
            force -> now.leaving == Leaving.RESET
            record.damaged || pending.isNotEmpty() || now.mustReturn -> false
            else -> true
        }

    internal fun hasAccess(mode: Mode?): Boolean {
        val session = ready
        return when (mode) {
            null -> false
            Mode.FULL -> android?.isOwner == true
            else -> session?.mode == mode && session.ability == DaemonAbility.FULL
        }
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

internal fun validName(name: String): Boolean = name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "._" }
