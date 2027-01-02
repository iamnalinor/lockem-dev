package dev.nalinor.lockem.apps

import android.graphics.drawable.Drawable
import kotlinx.coroutines.flow.StateFlow

enum class Protection {
    NONE,

    /** On the fixed list of packages. */
    BY_NAME,

    /** The current launcher, keyboard, dialer or WebView. */
    BY_ROLE,

    /** Android did not answer. Such an app is not hidden. */
    UNKNOWN,
}

data class AppEntry(
    val packageName: String,
    val label: String,
    /** Preinstalled and never updated from a store. */
    val system: Boolean,
    val protection: Protection,
) {
    /** App names must not reach logs. */
    override fun toString(): String = "AppEntry"
}

interface AppCatalog {
    /** Installed apps, hidden ones included, without Lockem. Null until the first load. */
    val apps: StateFlow<List<AppEntry>?>

    /**
     * Asks Android again. Runs right before every command that hides an app, because roles change.
     * Does not throw: any error is [Protection.UNKNOWN].
     */
    suspend fun protection(packageName: String): Protection

    suspend fun icon(packageName: String): Drawable?
}
