package dev.nalinor.lockem.core

/** When a phone setting changed by Lockem goes back to what it was. */
enum class RestoreAt { UNLOCK, RESET }

/** What was there before Lockem. Null means that the setting did not exist. */
data class OriginalValue(
    val value: String?,
)

/**
 * Phone settings as they were before Lockem touched them. Calls run one at a time. Cancelling the
 * caller does not interrupt a write to disk.
 */
interface OriginalValues {
    /**
     * Saves [current] to disk and only then runs [apply], which changes the setting. When saving
     * fails, returns false and the setting is not touched. A value already saved for [key] stays: the
     * second one is Lockem's own. If [apply] throws, the saved value stays and the exception goes to
     * the caller.
     */
    suspend fun change(
        key: String,
        current: String?,
        until: RestoreAt,
        apply: suspend () -> Unit,
    ): Boolean

    /** Null when the file is damaged beyond recovery: then nothing is restored by guesswork. */
    suspend fun saved(until: RestoreAt): Map<String, OriginalValue>?

    /** Call it after reading the setting back and seeing the old value. Safe to repeat. */
    suspend fun forget(key: String)
}
