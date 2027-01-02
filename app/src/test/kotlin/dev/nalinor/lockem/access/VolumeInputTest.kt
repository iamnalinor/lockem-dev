package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.FileRig
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.KeySource
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LogOwner
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.PhoneKey
import dev.nalinor.lockem.core.PhoneKey.VOLUME_DOWN
import dev.nalinor.lockem.core.PhoneKey.VOLUME_UP
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.core.connected
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.TriggerAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class VolumeInputTest : LogOwner {
    @TempDir
    override lateinit var files: File

    private val rig by lazy { FileRig(files) }
    private var time = 0L
    private var buzzes = 0

    @Test
    fun aLocalMatchCannotApplyToANewTurnAfterTheOtherSourceReturnedTheApps() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            VolumeInput(rig.engine, this, { buzzes++ }, VirtualClock()).use { input ->
                input.connect(3, 0)
                repeat(2) { input.click(VOLUME_DOWN) }
                assertEquals(TriggerAction.UNLOCK, input.click(VOLUME_DOWN))
                rig.hasAccess = true
                assertEquals(LockReport.Completed, rig.engine.unlock(UnlockReason.COMBO))
                input.refresh()
                assertEquals(LockReport.Refused(Refusal.STALE), input.performCombo())
                assertEquals(listOf("app.a", "app.a"), rig.phone.commands)
                assertEquals(LockState.UNLOCKED, rig.engine.status.value.state)
            }
        }

    @Test
    fun practiceAlsoMutesAnAlreadyArmedDaemonAndRestoresReturnWhenItEnds() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.engine.setPaused(true)
            rig.engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
            VolumeInput(rig.engine, this, { buzzes++ }, VirtualClock()).use { input ->
                input.setFeed(KeyFeed.GRAB, mute = true)
                assertNull(rig.daemon.trigger(TriggerAction.UNLOCK))
                rig.daemon.disconnect()
                rig.daemon.connect()
                rig.engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
                assertNull(rig.daemon.trigger(TriggerAction.UNLOCK))
                input.setFeed(KeyFeed.OFF, mute = false)
                assertEquals(TriggerAction.UNLOCK, rig.daemon.trigger(TriggerAction.UNLOCK)?.action)
            }
        }

    @Test
    fun noKeysAndEofRestoreAccessibilityButNeitherPrefixSurvivesAHandoff() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            VolumeInput(rig.engine, this, { buzzes++ }, VirtualClock()).use { input ->
                assertEquals(KeySource.NONE, input.source.value)
                input.connect(1, 0)
                assertEquals(KeySource.ACCESSIBILITY, input.source.value)
                assertNull(input.click(VOLUME_DOWN))
                assertNull(input.click(VOLUME_DOWN))
                rig.daemon.connect(hasKeys = true)
                input.refresh()
                assertEquals(KeySource.DAEMON, input.source.value)
                repeat(3) { assertNull(input.click(VOLUME_DOWN)) }
                assertEquals(0, buzzes)
                val session = rig.daemon.connection.value as DaemonConnection.Ready
                rig.daemon.connection.value = session.copy(hasKeys = false)
                input.refresh()
                assertEquals(KeySource.ACCESSIBILITY, input.source.value)
                assertNull(input.click(VOLUME_DOWN))
                assertNull(input.click(VOLUME_DOWN))
                assertEquals(TriggerAction.UNLOCK, input.click(VOLUME_DOWN))
                assertEquals(LockReport.Completed, input.performCombo())
                assertEquals(1, buzzes)
                assertEquals(LockState.UNLOCKED, rig.engine.status.value.state)
                rig.hasAccess = false
                input.refresh()
                assertEquals(KeySource.ACCESSIBILITY, input.source.value)
                input.disconnect()
                assertEquals(KeySource.NONE, input.source.value)
            }
        }

    @Test
    fun sameEndingChoosesLongerAndEqualTargetsPreferReturn() =
        runBlocking {
            ComboPair().use { pair ->
                val short = ComboText("114c,114c,114c")
                val long = ComboText("115c,114c,114c,114c")
                pair.arm(ComboTarget.BOTH, short, long)
                assertEquals(TriggerAction.UNLOCK, pair.enter())
                pair.arm(ComboTarget.BOTH, long, short)
                assertEquals(TriggerAction.LOCK, pair.enter())
                pair.arm(ComboTarget.BOTH, long, long)
                assertEquals(TriggerAction.UNLOCK, pair.enter())
                assertNull(pair.enter())
            }
        }

    @Test
    fun muteAndGrabOnlyReportVolumeAndDaemonEventsNeverFeedTheLocalRecognizer() =
        runBlocking {
            rig.hasAccess = false
            VolumeInput(rig.engine, this, { buzzes++ }, VirtualClock()).use { input ->
                input.connect(2, 0)
                input.setFeed(KeyFeed.GRAB, mute = true)
                val seen = mutableListOf<KeyChange>()
                val job = launch(start = CoroutineStart.UNDISPATCHED) { input.keys.collect { seen += it } }
                assertNull(input.click(PhoneKey.POWER))
                repeat(3) { assertNull(input.click(VOLUME_UP)) }
                val power = KeyChange(900, PhoneKey.POWER, true)
                input.daemonKey(power)
                rig.hasAccess = true
                input.refresh()
                input.daemonKey(power)
                input.setFeed(KeyFeed.OFF, mute = false)
                input.daemonKey(power.copy(down = false))
                yield()
                job.cancel()
                assertEquals(7, seen.size)
                assertEquals(KeyChange(300, VOLUME_UP, true), seen.first())
                assertEquals(power, seen.last())
                assertEquals(0, buzzes)
            }
        }

    @Test
    fun switchingToDaemonResetsComboPrefixButKeepsRecoveryHold() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            VolumeInput(rig.engine, this, { buzzes++ }, VirtualClock()).use { input ->
                input.connect(1, 0)
                assertNull(input.click(VOLUME_DOWN))
                assertNull(input.click(VOLUME_DOWN))
                input.volume(KeyChange(5_000, VOLUME_DOWN, true))
                rig.hasAccess = true
                input.refresh()
                assertEquals(KeySource.DAEMON, input.source.value)
                assertEquals(8_000L, input.deadline)
                rig.hasAccess = false
                input.refresh()
                // The combo prefix did not survive the source handoff.
                assertNull(input.volume(KeyChange(5_500, VOLUME_UP, true)))
                assertNull(input.volume(KeyChange(5_600, VOLUME_UP, false)))
                assertEquals(LockReport.Pending(true), input.recover(8_000))
                assertTrue(rig.engine.status.value.paused)
                assertEquals(1, buzzes)
                assertNull(input.recover(8_001))
            }
        }

    @Test
    fun daemonReadyBeforePressStillAllowsBootRecovery() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            VolumeInput(rig.engine, this, { buzzes++ }, VirtualClock()).use { input ->
                input.connect(1, 0)
                rig.hasAccess = true
                input.refresh()
                assertEquals(KeySource.DAEMON, input.source.value)
                input.volume(KeyChange(5_000, VOLUME_DOWN, true))
                assertEquals(8_000L, input.deadline)
                assertEquals(LockReport.Completed, input.recover(8_000))
                assertTrue(rig.engine.status.value.paused)
                assertEquals(LockState.UNLOCKED, rig.engine.status.value.state)
                assertEquals(1, buzzes)
            }
        }

    @Test
    fun grabAndMuteExpireAtFiveSecondsAndCanBeRenewed() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            val clock = VirtualClock()
            VolumeInput(rig.engine, this, { buzzes++ }, clock).use { input ->
                input.connect(10, 0)
                input.setFeed(KeyFeed.GRAB, mute = true)
                clock.advanceTo(4_999)
                assertTrue(input.grabbing)
                repeat(3) { assertNull(input.click(VOLUME_DOWN)) }
                clock.advanceTo(5_000)
                withTimeoutOrNull(1_000L) {
                    while (input.grabbing) delay(10)
                }
                assertFalse(input.grabbing)
                repeat(2) { assertNull(input.click(VOLUME_DOWN)) }
                assertEquals(TriggerAction.UNLOCK, input.click(VOLUME_DOWN))
                assertEquals(LockReport.Pending(true), input.performCombo())
            }
        }

    @Test
    fun renewingGrabExtendsTheLeaseAndDaemonMuteReArmsOnExpiry() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
            val clock = VirtualClock()
            VolumeInput(rig.engine, this, { buzzes++ }, clock).use { input ->
                input.setFeed(KeyFeed.GRAB, mute = true)
                clock.advanceTo(2_000)
                input.setFeed(KeyFeed.GRAB, mute = true)
                clock.advanceTo(6_999)
                assertEquals(KeyFeed.GRAB, rig.daemon.feed)
                assertNull(rig.daemon.trigger(TriggerAction.UNLOCK))
                clock.advanceTo(7_000)
                withTimeoutOrNull(1_000L) {
                    while (rig.daemon.feed != KeyFeed.OFF || rig.daemon.armed != ComboTarget.UNLOCK) delay(10)
                }
                assertEquals(KeyFeed.OFF, rig.daemon.feed)
                assertEquals(TriggerAction.UNLOCK, rig.daemon.trigger(TriggerAction.UNLOCK)?.action)
            }
        }

    @Test
    fun powerWarningIsSpecificToUnlockWithoutAdb() {
        val power = ComboText("115c,116h,114c")
        assertTrue(powerAdvice(Mode.LIGHT, power).usesPower)
        assertTrue(powerAdvice(Mode.FULL, null).recommended)
        assertFalse(powerAdvice(Mode.FULL, ComboText("114c,115h,114c")).usesPower)
        assertFalse(powerAdvice(Mode.ROOT, power).recommended)
        assertFalse(powerAdvice(Mode.ROOT, power).usesPower)
    }

    private fun ComboPair.enter(): TriggerAction? {
        for (key in listOf(VOLUME_UP, VOLUME_DOWN, VOLUME_DOWN, VOLUME_DOWN)) {
            feed(KeyChange(time, key, true))
            val action = feed(KeyChange(time + 100, key, false))
            time += 300
            if (action != null) return action
        }
        return null
    }

    private fun VolumeInput.click(key: PhoneKey): TriggerAction? {
        volume(KeyChange(time, key, true))
        time += 300
        return volume(KeyChange(time - 200, key, false))
    }

    private class VirtualClock(
        private var current: Long = 0L,
    ) : FeedClock {
        private val waiters = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()

        override fun now(): Long = current

        override suspend fun delay(ms: Long) {
            val gate = CompletableDeferred<Unit>()
            waiters += (current + ms) to gate
            try {
                gate.await()
            } finally {
                waiters.removeAll { it.second === gate }
            }
        }

        suspend fun advanceTo(target: Long) {
            current = target
            while (true) {
                val due = waiters.filter { it.first <= current }
                if (due.isEmpty()) break
                waiters.removeAll(due.toSet())
                due.forEach { it.second.complete(Unit) }
                yield()
            }
        }
    }
}
