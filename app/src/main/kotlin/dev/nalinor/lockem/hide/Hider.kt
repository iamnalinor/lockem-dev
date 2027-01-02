package dev.nalinor.lockem.hide

sealed interface HideResult {
    data object Done : HideResult

    /** The app is not installed any more, so there is nothing to hide or return. */
    data object Gone : HideResult

    /** The app is on the list of protected ones and was not touched. */
    data object Protected : HideResult

    /** The daemon, root or Device Owner is missing. Worth repeating when the access is back. */
    data object NoAccess : HideResult

    data class Failed(
        /** Android's own answer for the error screen. Never log it: it may name the app. */
        val message: String?,
    ) : HideResult
}

enum class Presence { VISIBLE, HIDDEN, GONE }

/** Hides apps through Device Owner or the daemon. Every call is safe to repeat. */
interface Hider {
    /** After [HideResult.Done] the app is not running and has no card in recent apps. */
    suspend fun hide(packageName: String): HideResult

    suspend fun show(packageName: String): HideResult

    /** What Android says now, whoever hid the app. */
    suspend fun presence(packageName: String): Presence
}
