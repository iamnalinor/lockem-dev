package dev.nalinor.lockem.dev

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.nalinor.lockem.core.OriginalValue
import dev.nalinor.lockem.core.OriginalValues
import dev.nalinor.lockem.core.RestoreAt

/** Stands where `FileOriginalValues` of step 7 will. Remove it together with [DriverProvider]. */
internal class DriverOriginals(
    private val saved: SharedPreferences,
) : OriginalValues {
    override suspend fun change(
        key: String,
        current: String?,
        until: RestoreAt,
        apply: suspend () -> Unit,
    ): Boolean {
        if (PREFIX + key !in saved.all) saved.edit(commit = true) { putString(PREFIX + key, current ?: NONE) }
        apply()
        return true
    }

    override suspend fun saved(until: RestoreAt): Map<String, OriginalValue> =
        saved.all
            .filterKeys { it.startsWith(PREFIX) }
            .map { (key, value) -> key.removePrefix(PREFIX) to OriginalValue((value as String).takeIf { it != NONE }) }
            .toMap()

    override suspend fun forget(key: String) = saved.edit(commit = true) { remove(PREFIX + key) }

    suspend fun describe(): String =
        saved(RestoreAt.RESET).entries.joinToString { (key, original) -> "$key=${original.value}" }

    private companion object {
        const val PREFIX = "original."
        const val NONE = "none"
    }
}
