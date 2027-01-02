package dev.nalinor.lockem.core

import kotlinx.coroutines.flow.StateFlow

enum class Mode { FULL, LIGHT, ROOT }

enum class AutoLock { NEVER, SCREEN_OFF, FIVE_MINUTES_OFF }

/**
 * A combo as it is stored and sent: the canonical text of the C recognizer, for example
 * `115h(114c),114c+115c`. Equal combos have equal texts.
 */
@JvmInline
value class ComboText(
    val value: String,
) {
    /** Combos must not reach logs, so the default string form hides the text. */
    override fun toString(): String = "ComboText"
}

/** What the person chose. What is hidden right now lives in [LockEngine]. */
data class Settings(
    /** Grows by one on every saved change. The daemon reports the revision it runs with. */
    val revision: Long = 0,
    val mode: Mode? = null,
    val setupDone: Boolean = false,
    /** Package names in the order the person sees them, without Lockem itself. */
    val apps: List<String> = emptyList(),
    val hideSelf: Boolean = true,
    val lockCombo: ComboText? = null,
    val unlockCombo: ComboText? = null,
    val vibrate: Boolean = true,
    val autoLock: AutoLock = AutoLock.NEVER,
    val closePrivateSpace: Boolean = true,
    val requirePin: Boolean = false,
    val hideDeveloperOptions: Boolean = true,
    val restoreIcons: Boolean = true,
    val protectEntry: Boolean = false,
    val trainingReminders: Boolean = true,
) {
    /** App names and combos must not reach logs. */
    override fun toString(): String = "Settings(revision=$revision, mode=$mode, apps=${apps.size})"

    companion object {
        /** The same as `PROTO_HELD_MAX` in `daemon/src/protocol.h`. */
        const val MAX_APPS: Int = 1000
    }
}

enum class SettingsUpdate {
    SAVED,

    /** [LockStatus.mustReturn], and the change would drop an app from the list. */
    MUST_RETURN_FIRST,

    /**
     * The mode can be switched only between [LockEngine.leave] and [LockEngine.stay], when nothing must
     * return. The first choice of a mode is free.
     */
    MUST_LEAVE_FIRST,

    /** More than [Settings.MAX_APPS] apps. */
    TOO_MANY_APPS,

    /** The disk is full or broken. */
    NOT_SAVED,
}

/**
 * Shares one lock with [LockEngine], held only for a check and a write, never while apps are being
 * hidden. The engine takes it to read the list and write [LockState.LOCKING], this store to read
 * [LockStatus.mustReturn] and write the settings. So an app cannot leave the list between the two.
 */
interface SettingsStore {
    val settings: StateFlow<Settings>

    /**
     * Saves the result of [change] to disk before returning [SettingsUpdate.SAVED]. Any other answer
     * means that nothing changed. [change] must be quick and must not call the store or the engine.
     */
    suspend fun update(change: (Settings) -> Settings): SettingsUpdate

    /**
     * Drops an app that is not installed any more, in any state. Only [LockEngine] calls it, after
     * [dev.nalinor.lockem.hide.Presence.GONE].
     */
    suspend fun forgetGone(packageName: String): SettingsUpdate
}
