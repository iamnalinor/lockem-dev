package dev.nalinor.lockem.access

import android.os.SystemClock
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.PersistentLockEngine
import dev.nalinor.lockem.core.muteCombos

internal const val GRAB_LEASE_MS = 5_000L
private const val NANOS_PER_MS = 1_000_000L

internal interface FeedClock {
    fun now(): Long

    suspend fun delay(ms: Long)
}

internal object SystemFeedClock : FeedClock {
    override fun now(): Long = SystemClock.uptimeMillis()

    override suspend fun delay(ms: Long) {
        kotlinx.coroutines.delay(ms)
    }
}

internal object MonotonicFeedClock : FeedClock {
    override fun now(): Long = System.nanoTime() / NANOS_PER_MS

    override suspend fun delay(ms: Long) {
        kotlinx.coroutines.delay(ms)
    }
}

internal class FeedLease(
    private val engine: PersistentLockEngine,
    private val clock: FeedClock,
) {
    var feed = KeyFeed.OFF
        private set
    var muted = false
        private set
    var lastUpdatedAt: Long? = null
        private set

    suspend fun set(
        feed: KeyFeed,
        mute: Boolean,
        onChanged: () -> Unit,
    ) {
        this.feed = feed
        val changed = muted != mute
        muted = mute
        lastUpdatedAt = clock.now()
        onChanged()
        if (changed && mute) engine.muteCombos(true)
        engine.daemon.setFeed(feed)
        if (changed && !mute) engine.muteCombos(false)
    }

    fun close() = Unit
}
