package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.Hider
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

/** Accessed only inside files/operation. Reopen the files each time the lock changes hands. */
internal class LockStorage(
    private val files: File,
    private val hiders: Map<Mode, Hider>,
    val log: EventLog,
    private val platform: RecoveryPlatform,
) : SettingsStore {
    private val stateFile = StateFile(files, "lock")
    private val preferences = StateFile(files, "settings")
    private val choices = MutableStateFlow(Settings())
    private val current = MutableStateFlow(LockStatus())
    private var previous: LockRecord? = null
    var reconciledSession: Long? = null
    var ownerChecked = false
    override val settings = choices.asStateFlow()
    val status = current.asStateFlow()
    var record = LockRecord()
        private set
    var hasSettings = false
        private set
    var unsaved = false
        private set

    suspend fun <T> operation(
        unavailable: T,
        block: suspend () -> T,
    ): T =
        try {
            files.exclusive {
                reload()
                block()
            }
        } catch (_: IOException) {
            log.write(LogLevel.ERROR, LogPart.LOCK, LogEvent.STATE_NOT_SAVED)
            unavailable
        }

    private suspend fun reload() {
        val saved =
            try {
                preferences.load(::readSettings)
            } catch (_: IOException) {
                log.write(LogLevel.ERROR, LogPart.LOCK, LogEvent.STATE_FILE_DAMAGED)
                null
            }
        hasSettings = saved != null
        val values = saved ?: Settings()
        choices.value = if (values.mode == null && platform.isOwner) values.copy(mode = Mode.FULL) else values
        val disk = loadRecord()
        // A failed return write is authoritative in this process only until another writer commits.
        val next = if (disk == previous) record else disk
        if (next === disk && disk.status.damaged) {
            reconciledSession = null
            ownerChecked = false
        }
        previous = disk
        if (next === disk) unsaved = false
        val now = next.status
        val strays = if (now.state == LockState.UNLOCKED) strays() else now.strays
        publish(next.copy(status = now.copy(strays = strays)))
    }

    private fun loadRecord(): LockRecord {
        if (!stateFile.exists) return LockRecord()
        return try {
            val text = stateFile.read()
            parseOrNull(text, LockRecord::decode) ?: damagedRecord(text)
        } catch (_: UnsafeStatePath) {
            log.write(LogLevel.ERROR, LogPart.LOCK, LogEvent.STATE_FILE_DAMAGED)
            LockRecord(status = LockStatus(damaged = true))
        }
    }

    private fun damagedRecord(text: String?): LockRecord {
        log.write(LogLevel.ERROR, LogPart.LOCK, LogEvent.STATE_FILE_DAMAGED)
        val old = parseOrNull(stateFile.read(backup = true), LockRecord::decode) ?: LockRecord()
        val now = old.status
        val state =
            when {
                now.state == LockState.UNLOCKING -> LockState.UNLOCKING
                now.held.isNotEmpty() || now.selfHidden -> LockState.LOCKED
                else -> LockState.UNLOCKED
            }
        val future = old.future || (text != null && !text.startsWith("lockem-lock 1\n"))
        val recovered = old.copy(status = now.transition(state).copy(damaged = true), future = future)
        if (!future) stateFile.write(recovered.encode())
        return recovered
    }

    suspend fun strays(): Set<String> {
        val mode = choices.value.mode
        if (mode == null || mode == Mode.FULL) return emptySet()
        val hider = hiders[mode]
        return choices.value.apps.filterTo(mutableSetOf()) {
            val state = hider?.presence(it) ?: Presence.UNKNOWN
            state == Presence.HIDDEN || state == Presence.UNKNOWN
        }
    }

    fun save(
        next: LockRecord,
        keepOnFailure: Boolean = false,
        fallback: LockRecord = next,
    ): Boolean {
        val updated = next.copy(generation = record.generation + 1)
        val written = !record.future && stateFile.write(updated.encode())
        if (!written) log.write(LogLevel.ERROR, LogPart.LOCK, LogEvent.STATE_NOT_SAVED)
        if (written || keepOnFailure) {
            unsaved = !written
            if (written) {
                previous = updated.durable()
                reserve()
            }
            publish(if (written) updated else fallback)
        }
        return written
    }

    private fun publish(next: LockRecord) {
        record = next
        current.value = next.status
    }

    fun reserve() = stateFile.reserve()

    override suspend fun update(change: (Settings) -> Settings): SettingsUpdate =
        operation(SettingsUpdate.NOT_SAVED) {
            val old = choices.value
            val new = change(old)
            val now = current.value
            val switches = old.mode != new.mode && (old.mode != null || now.leaving != null)
            val frozen = now.mustReturn || now.leaving != null || now.damaged || record.future
            when {
                switches && !canSwitch(old, now) -> SettingsUpdate.MUST_LEAVE_FIRST
                frozen && !new.apps.containsAll(old.apps) -> SettingsUpdate.MUST_RETURN_FIRST
                new.apps.size > Settings.MAX_APPS -> SettingsUpdate.TOO_MANY_APPS
                !new.apps.all(::validName) -> SettingsUpdate.NOT_SAVED
                else -> writeSettings(new)
            }
        }

    override suspend fun forgetGone(packageName: String): SettingsUpdate =
        files.exclusive {
            val old = choices.value
            if (packageName !in old.apps) return@exclusive SettingsUpdate.SAVED
            writeSettings(old.copy(apps = old.apps - packageName))
        }

    private fun writeSettings(value: Settings): SettingsUpdate {
        val next = value.copy(revision = choices.value.revision + 1, apps = value.apps.toList())
        if (!preferences.write(next.encode())) return SettingsUpdate.NOT_SAVED
        choices.value = next
        hasSettings = true
        return SettingsUpdate.SAVED
    }
}

internal fun LockStatus.transition(
    next: LockState,
    hidden: Boolean = selfHidden,
): LockStatus {
    val changed = next != state || hidden != selfHidden
    return copy(state = next, selfHidden = hidden, turn = if (changed) turn + 1 else turn)
}

internal fun LockStatus.withHeld(
    mode: Mode,
    apps: Set<String>,
): LockStatus = copy(heldByMode = if (apps.isEmpty()) heldByMode - mode else heldByMode + (mode to apps))

private fun LockRecord.durable(): LockRecord =
    copy(status = status.copy(strays = emptySet(), release = status.release?.copy(verified = false)))

private fun canSwitch(
    old: Settings,
    now: LockStatus,
): Boolean =
    now.leaving == Leaving.MODE_CHANGE &&
        now.release?.verified == true &&
        (old.mode == null || now.release.from == old.mode) &&
        !now.mustReturn
