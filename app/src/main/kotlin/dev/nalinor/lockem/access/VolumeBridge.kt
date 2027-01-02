package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.PhoneKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal data class KeySignal(
    val key: PhoneKey,
    val down: Boolean,
    val repeatCount: Int,
    val eventTime: Long,
    val canceled: Boolean,
    val interactive: Boolean,
)

/** Pure-Kotlin session and key filter behind [VolumeService], testable without Android framework stubs. */
internal class VolumeBridge(
    private val serviceScope: CoroutineScope,
    private val installed: StateFlow<VolumeInput?>,
    private val scheduleAt: (Long?) -> Unit,
) {
    private var binding: Job? = null
    private var input: VolumeInput? = null

    val isBound get() = binding != null

    fun connected(
        boot: Long,
        at: Long,
    ) {
        binding?.cancel()
        binding =
            serviceScope.launch {
                installed.collectLatest { current ->
                    input = current ?: return@collectLatest
                    try {
                        current.connect(boot, at)
                        scheduleAt(current.deadline)
                        awaitCancellation()
                    } finally {
                        scheduleAt(null)
                        input = null
                        current.disconnect()
                    }
                }
            }
    }

    fun onKey(signal: KeySignal): Boolean {
        val current = input ?: return false
        current.refresh()
        return if (!signal.interactive || signal.canceled) {
            onScreenOff()
            false
        } else {
            val grab = current.grabbing
            if (signal.repeatCount == 0) {
                val change = KeyChange(signal.eventTime, signal.key, signal.down)
                if (current.volume(change) != null) serviceScope.launch { current.performCombo() }
                scheduleAt(current.deadline)
            }
            grab
        }
    }

    fun onScreenOff() {
        scheduleAt(null)
        input?.interrupt()
    }

    fun onTimeout(
        now: Long,
        interactive: Boolean,
    ) {
        val current = input
        if (interactive && current != null) serviceScope.launch { current.recover(now) }
    }

    fun detach() {
        scheduleAt(null)
        binding?.cancel()
        binding = null
    }
}
