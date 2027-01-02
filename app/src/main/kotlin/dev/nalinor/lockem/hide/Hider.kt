package dev.nalinor.lockem.hide

import dev.nalinor.lockem.apps.Protection

/** What is known after a command. Only [Done] and [Gone] let an app leave the list of held ones. */
sealed interface HideResult {
    /** Android confirms the requested state. */
    data object Done : HideResult

    /** Android confirms that the app is not installed, so there is nothing to hide or return. */
    data object Gone : HideResult

    /**
     * The daemon, root or Device Owner is missing and the command was not sent, so nothing changed.
     * Worth repeating when the access is back.
     */
    data object NoAccess : HideResult

    /** Android refused and confirms that the app is as it was before the command. */
    data class Failed(
        /** Android's own answer for the error screen. It may name the app. */
        val message: String?,
    ) : HideResult {
        override fun toString(): String = "Failed"
    }

    /**
     * The command was sent, or may have been, and its outcome is not known: the connection broke, time
     * ran out, or Android's answer and the state of the app disagree. The app counts as hidden until
     * [Hider.show] is [Done].
     */
    data object Unknown : HideResult

    /**
     * Nothing was sent, because the app is protected now or Android did not say whether it is. Comes
     * only from `LockEngine`: a [Hider] does not know about protection.
     */
    data class Skipped(
        val protection: Protection,
    ) : HideResult
}

enum class Presence {
    VISIBLE,
    HIDDEN,

    /** Not installed. A hidden app is not [GONE], although Android does not list it by default. */
    GONE,

    /** Android did not answer. Never treat it as [VISIBLE] or [GONE]. */
    UNKNOWN,
}

/**
 * Hides apps through Device Owner or the daemon. Decides and remembers nothing, and does not look at
 * the list of protected apps. Every call is safe to repeat and does not throw. Commands run one at a
 * time. When the caller is cancelled, the command still ends, and its result is lost.
 */
interface Hider {
    /** After [HideResult.Done] the app is not running and has no card in recent apps. */
    suspend fun hide(packageName: String): HideResult

    suspend fun show(packageName: String): HideResult

    /** What Android says now, whoever hid the app. */
    suspend fun presence(packageName: String): Presence
}
