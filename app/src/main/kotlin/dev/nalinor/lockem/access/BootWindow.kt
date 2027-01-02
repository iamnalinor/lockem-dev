package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.PersistentLockEngine
import dev.nalinor.lockem.core.PhoneKey

internal const val BOOT_KEY_WINDOW_MS = 6_000L
internal const val BOOT_KEY_HOLD_MS = 3_000L

internal class BootWindow(
    private val opened: Long,
) {
    var deadline: Long? = null
        private set
    private var used = false

    fun key(change: KeyChange) {
        if (change.key != PhoneKey.VOLUME_DOWN || used) return
        if (!change.down) {
            // Key up and the timer can be queued together. Use the event time to settle the tie.
            if (deadline?.let { change.timeMs < it } == true) deadline = null
        } else if (deadline == null && change.timeMs < opened + BOOT_KEY_WINDOW_MS) {
            deadline = maxOf(opened, change.timeMs) + BOOT_KEY_HOLD_MS
        }
    }

    fun due(now: Long): Boolean {
        if (deadline?.let { now >= it } != true) return false
        used = true
        deadline = null
        return true
    }
}

internal fun offersVolumeRecovery(mode: Mode?): Boolean = mode == Mode.FULL || mode == Mode.LIGHT

/** Consume the first connection even when unlocked. A later rebind is not a reboot. */
internal suspend fun PersistentLockEngine.claimBoot(count: Long): Boolean =
    disk.operation(false) {
        if (count < 0 || record.boot == count || !offersVolumeRecovery(settings.mode)) return@operation false
        // Like an unsaved return, a failed marker write can only survive in this process.
        disk.save(record.copy(boot = count), keepOnFailure = true)
        now.state != LockState.UNLOCKED
    }
