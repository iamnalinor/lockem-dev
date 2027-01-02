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
)

interface SettingsStore {
    val settings: StateFlow<Settings>

    /**
     * Saves the result of [change] to disk before returning. Returns false and changes nothing when
     * something is hidden and the change would drop an app from the list or switch the mode.
     */
    suspend fun update(change: (Settings) -> Settings): Boolean
}
