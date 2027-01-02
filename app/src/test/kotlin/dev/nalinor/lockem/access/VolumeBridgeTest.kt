package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.FileRig
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LogOwner
import dev.nalinor.lockem.core.PhoneKey
import dev.nalinor.lockem.core.PhoneKey.VOLUME_DOWN
import dev.nalinor.lockem.core.PhoneKey.VOLUME_UP
import dev.nalinor.lockem.core.exclusive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class VolumeBridgeTest : LogOwner {
    @TempDir
    override lateinit var files: File

    private val rig by lazy { FileRig(files) }

    @Test
    fun pressBeforeInstallStillRecoversAfterThreeSeconds() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            val installed = MutableStateFlow<VolumeInput?>(null)
            val schedules = Channel<Long?>(Channel.UNLIMITED)
            val serviceScope = CoroutineScope(coroutineContext + SupervisorJob())
            val bridge = VolumeBridge(serviceScope, installed) { schedules.trySend(it) }
            var buzzes = 0
            try {
                bridge.connected(boot = 12, at = 1_000)
                yield()
                assertFalse(bridge.onKey(signal(VOLUME_DOWN, down = true, time = 1_200)))
                VolumeInput(rig.engine, this, { buzzes++ }).use { input ->
                    installed.value = input
                    assertEquals(4_200L, withTimeout(2_000L) { schedules.receive() })
                    bridge.onTimeout(4_200L, interactive = true)
                    assertNotNull(withTimeoutOrNull(1_000L) { rig.engine.status.first { it.paused } })
                    assertTrue(rig.engine.status.value.paused)
                    assertTrue(rig.engine.status.value.waitingForAccess)
                    assertEquals(1, buzzes)
                    bridge.detach()
                }
            } finally {
                serviceScope.cancel()
            }
        }

    @Test
    fun grabBetweenDownAndUpStillDeliversUpToAndroid() =
        runBlocking {
            rig.hasAccess = false
            val installed = MutableStateFlow<VolumeInput?>(null)
            val schedules = Channel<Long?>(Channel.UNLIMITED)
            val serviceScope = CoroutineScope(coroutineContext + SupervisorJob())
            val bridge = VolumeBridge(serviceScope, installed) { schedules.trySend(it) }
            try {
                VolumeInput(rig.engine, this, {}).use { input ->
                    installed.value = input
                    bridge.connected(boot = 13, at = 0)
                    withTimeout(2_000L) { schedules.receive() }
                    assertFalse(bridge.onKey(signal(VOLUME_DOWN, down = true, time = 100)))
                    input.setFeed(KeyFeed.GRAB, mute = true)
                    assertFalse(bridge.onKey(signal(VOLUME_DOWN, down = true, repeat = 1, time = 200)))
                    assertFalse(bridge.onKey(signal(VOLUME_DOWN, down = false, time = 300)))
                    assertTrue(bridge.onKey(signal(VOLUME_UP, down = true, time = 400)))
                    assertTrue(bridge.onKey(signal(VOLUME_UP, down = false, time = 500)))
                    bridge.detach()
                }
            } finally {
                serviceScope.cancel()
            }
        }

    @Test
    fun offBetweenDownAndUpStillConsumesRepeatsAndUp() =
        runBlocking {
            rig.hasAccess = false
            val installed = MutableStateFlow<VolumeInput?>(null)
            val schedules = Channel<Long?>(Channel.UNLIMITED)
            val serviceScope = CoroutineScope(coroutineContext + SupervisorJob())
            val bridge = VolumeBridge(serviceScope, installed) { schedules.trySend(it) }
            try {
                VolumeInput(rig.engine, this, {}).use { input ->
                    installed.value = input
                    bridge.connected(boot = 14, at = 0)
                    withTimeout(2_000L) { schedules.receive() }
                    input.setFeed(KeyFeed.GRAB, mute = true)
                    assertTrue(bridge.onKey(signal(VOLUME_DOWN, down = true, time = 100)))
                    input.setFeed(KeyFeed.OFF, mute = false)
                    assertTrue(bridge.onKey(signal(VOLUME_DOWN, down = true, repeat = 1, time = 200)))
                    assertTrue(bridge.onKey(signal(VOLUME_DOWN, down = false, time = 300)))
                    assertFalse(bridge.onKey(signal(VOLUME_DOWN, down = true, time = 400)))
                    assertFalse(bridge.onKey(signal(VOLUME_DOWN, down = false, time = 500)))
                    bridge.detach()
                }
            } finally {
                serviceScope.cancel()
            }
        }

    @Test
    fun destroyingServiceMidOperationFinishesItAndAllowsNextCombo() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            val installed = MutableStateFlow<VolumeInput?>(null)
            var buzzes = 0
            VolumeInput(rig.engine, this, { buzzes++ }).use { input ->
                installed.value = input
                val firstSchedules = Channel<Long?>(Channel.UNLIMITED)
                val firstScope = CoroutineScope(coroutineContext + SupervisorJob())
                val first = VolumeBridge(firstScope, installed) { firstSchedules.trySend(it) }
                first.connected(boot = 15, at = 0)
                withTimeout(2_000L) { firstSchedules.receive() }

                val acquired = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val blocker =
                    launch {
                        files.exclusive {
                            acquired.complete(Unit)
                            release.await()
                        }
                    }
                acquired.await()

                var t = 100L
                repeat(3) {
                    first.onKey(signal(VOLUME_DOWN, down = true, time = t))
                    first.onKey(signal(VOLUME_DOWN, down = false, time = t + 100))
                    t += 300
                }
                // Destroy the service while files/operation is held.
                first.detach()
                firstScope.cancel()
                release.complete(Unit)
                blocker.join()

                // The pending unlock completed in the app scope instead of being aborted.
                assertNotNull(withTimeoutOrNull(1_000L) { rig.engine.status.first { it.waitingForAccess } })
                assertTrue(rig.engine.status.value.waitingForAccess)

                // Rebind a fresh service instance: combos must still work (busy was cleared).
                rig.hasAccess = true
                rig.engine.resumeInterrupted()
                assertEquals(LockState.UNLOCKED, rig.engine.status.value.state)
                rig.engine.lock(LockReason.BUTTON)
                rig.hasAccess = false

                val secondSchedules = Channel<Long?>(Channel.UNLIMITED)
                val secondScope = CoroutineScope(coroutineContext + SupervisorJob())
                val second = VolumeBridge(secondScope, installed) { secondSchedules.trySend(it) }
                try {
                    second.connected(boot = 15, at = 10_000)
                    withTimeout(2_000L) { secondSchedules.receive() }
                    repeat(3) {
                        second.onKey(signal(VOLUME_DOWN, down = true, time = t))
                        second.onKey(signal(VOLUME_DOWN, down = false, time = t + 100))
                        t += 300
                    }
                    assertNotNull(withTimeoutOrNull(1_000L) { rig.engine.status.first { it.waitingForAccess } })
                    assertTrue(rig.engine.status.value.waitingForAccess)
                    assertEquals(2, buzzes)
                    second.detach()
                } finally {
                    secondScope.cancel()
                }
            }
        }

    @Test
    fun canceledEventResetsCurrentHoldWithoutClosingWindow() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            val installed = MutableStateFlow<VolumeInput?>(null)
            val schedules = Channel<Long?>(Channel.UNLIMITED)
            var latest: Long? = null
            val serviceScope = CoroutineScope(coroutineContext + SupervisorJob())
            val bridge =
                VolumeBridge(serviceScope, installed) {
                    latest = it
                    schedules.trySend(it)
                }
            try {
                VolumeInput(rig.engine, this, {}).use { input ->
                    installed.value = input
                    bridge.connected(boot = 16, at = 0)
                    withTimeout(2_000L) { schedules.receive() }
                    bridge.onKey(signal(VOLUME_DOWN, down = true, time = 1_000))
                    assertEquals(4_000L, latest)
                    bridge.onKey(signal(VOLUME_DOWN, down = false, time = 2_000, canceled = true))
                    assertNull(latest)
                    bridge.onKey(signal(VOLUME_DOWN, down = true, time = 3_000))
                    assertEquals(6_000L, latest)
                    bridge.onTimeout(6_000L, interactive = true)
                    assertNotNull(withTimeoutOrNull(1_000L) { rig.engine.status.first { it.paused } })
                    assertTrue(rig.engine.status.value.paused)
                    bridge.detach()
                }
            } finally {
                serviceScope.cancel()
            }
        }

    private fun signal(
        key: PhoneKey,
        down: Boolean,
        time: Long,
        repeat: Int = 0,
        canceled: Boolean = false,
        interactive: Boolean = true,
    ) = KeySignal(key, down, repeat, time, canceled, interactive)
}
