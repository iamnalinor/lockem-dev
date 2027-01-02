package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.KeyInput
import dev.nalinor.lockem.core.KeySource
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.PersistentLockEngine
import dev.nalinor.lockem.core.PhoneKey
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.core.muteCombos
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.TriggerAction
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable

private const val FEED_CAPACITY = 64

/** All callbacks run on the main thread. The session owner remains the sole daemon event collector. */
class VolumeInput internal constructor(
    private val engine: PersistentLockEngine,
    private val buzz: () -> Unit,
) : KeyInput,
    Closeable {
    private val current = MutableStateFlow(KeySource.NONE)
    private val changes = MutableSharedFlow<KeyChange>(extraBufferCapacity = FEED_CAPACITY)
    override val source = current.asStateFlow()
    override val keys = changes.asSharedFlow()
    private val pair = ComboPair()
    private var bound = false
    private var closed = false
    private var muted = false
    private var feed = KeyFeed.OFF
    private var checking: BootWindow? = null
    private var window: BootWindow? = null
    private var armed: Arm? = null
    private var match: Match? = null
    private var busy = false
    internal var observer: Job? = null
    internal val grabbing get() = feed == KeyFeed.GRAB && current.value == KeySource.ACCESSIBILITY
    internal val deadline get() = window?.deadline

    internal suspend fun connect(
        boot: Long,
        at: Long,
    ) {
        bound = true
        refresh()
        // A key can arrive while another operation holds the file lock. Keep its uptime,
        // but do not expose a timer until the engine confirms this is the first bind.
        val candidate = BootWindow(at)
        window = null
        checking = candidate
        val granted = engine.claimBoot(boot)
        if (checking === candidate) {
            checking = null
            if (granted) window = candidate
        }
    }

    internal fun disconnect() {
        bound = false
        checking = null
        window = null
        refresh()
    }

    internal fun refresh() {
        if (closed) return
        val next =
            when {
                engine.ready?.hasKeys == true -> KeySource.DAEMON
                bound && offersVolumeRecovery(engine.settings.mode) -> KeySource.ACCESSIBILITY
                else -> KeySource.NONE
            }
        if (next != current.value) {
            interrupt()
            current.value = next
        }
        if (engine.now.state == LockState.UNLOCKED) window = null
        val listen = next == KeySource.ACCESSIBILITY && !muted && !busy
        val target = if (listen) engine.volumeTarget() else ComboTarget.NONE
        val arm = Arm(engine.now.turn, engine.settings.revision, target)
        if (armed != arm) {
            armed = arm
            pair.arm(arm.target, engine.settings.lockCombo, engine.settings.unlockCombo)
        }
    }

    internal fun interrupt() {
        checking = null
        window = null
        if (!closed) pair.reset()
    }

    override suspend fun setFeed(
        feed: KeyFeed,
        mute: Boolean,
    ) {
        this.feed = feed
        val changed = muted != mute
        muted = mute
        refresh()
        if (changed && mute) engine.muteCombos(true)
        engine.daemon.setFeed(feed)
        if (changed && !mute) engine.muteCombos(false)
    }

    /** Forward only DaemonEvent.Key here. A daemon key is already recognised at its source. */
    fun daemonKey(change: KeyChange) {
        refresh()
        if (current.value == KeySource.DAEMON && feed != KeyFeed.OFF) changes.tryEmit(change)
    }

    internal fun volume(change: KeyChange): TriggerAction? {
        refresh()
        if (current.value != KeySource.ACCESSIBILITY || change.key == PhoneKey.POWER) return null
        if (feed != KeyFeed.OFF) changes.tryEmit(change)
        (window ?: checking)?.key(change)
        return pair.feed(change)?.also { action ->
            match = Match(action, checkNotNull(armed).turn)
            busy = true
            if (engine.settings.vibrate) buzz()
        }
    }

    internal suspend fun performCombo(): LockReport? {
        val recognized = match ?: return null
        match = null
        val report = engine.volumeCombo(recognized.action, recognized.turn)
        busy = false
        armed = null
        refresh()
        return report
    }

    internal suspend fun recover(now: Long): LockReport? {
        refresh()
        if (current.value != KeySource.ACCESSIBILITY || window?.due(now) != true) return null
        window = null
        if (!closed) pair.reset()
        if (engine.settings.vibrate) buzz()
        return engine.unlock(UnlockReason.BOOT_KEY)
    }

    override fun close() {
        closed = true
        current.value = KeySource.NONE
        checking = null
        window = null
        observer?.cancel()
        pair.close()
    }

    private data class Match(
        val action: TriggerAction,
        val turn: Long,
    )

    private data class Arm(
        val turn: Long,
        val revision: Long,
        val target: ComboTarget,
    )
}
