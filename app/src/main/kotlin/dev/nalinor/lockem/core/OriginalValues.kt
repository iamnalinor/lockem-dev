package dev.nalinor.lockem.core

/** When a phone setting changed by Lockem goes back to what it was. */
enum class RestoreAt { UNLOCK, RESET }

/** Phone settings as they were before Lockem touched them. */
interface OriginalValues {
    /**
     * Saves [value] to disk. Call it before changing the setting. A value already saved for [key]
     * stays: the second one is Lockem's own. Null means that the setting did not exist.
     */
    suspend fun remember(
        key: String,
        value: String?,
        until: RestoreAt,
    )

    suspend fun saved(until: RestoreAt): Map<String, String?>

    /** Call it after the setting is back. */
    suspend fun forget(key: String)
}
