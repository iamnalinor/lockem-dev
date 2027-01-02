package dev.nalinor.lockem.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The keys a combo may use, with their Linux input codes. */
@Suppress("MagicNumber")
enum class PhoneKey(
    val code: Int,
) {
    VOLUME_DOWN(114),
    VOLUME_UP(115),
    POWER(116),
}

data class KeyChange(
    /** CLOCK_MONOTONIC in milliseconds, the clock of `SystemClock.uptimeMillis`. */
    val timeMs: Long,
    val key: PhoneKey,
    val down: Boolean,
)

enum class KeySource {
    NONE,

    /** Volume keys only, and only while the screen is on. */
    ACCESSIBILITY,

    DAEMON,
}

enum class KeyFeed {
    OFF,

    /** Keys are reported and still do their usual job. */
    WATCH,

    /** Keys are reported and do nothing else: no volume change, no screen off. */
    GRAB,
}

/** Live keys for recording, trial and practice, from the daemon or, without it, from Accessibility. */
interface KeyInput {
    val source: StateFlow<KeySource>
    val keys: Flow<KeyChange>

    /**
     * A screen sets [KeyFeed.GRAB] while it is in front and [KeyFeed.OFF] when it stops. With [mute]
     * no combo fires, so that recording and practice never hide anything.
     */
    suspend fun setFeed(
        feed: KeyFeed,
        mute: Boolean,
    )
}
