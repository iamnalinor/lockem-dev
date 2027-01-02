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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
            VolumeInput(rig.engine) { buzzes++ }.use { input ->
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
            VolumeInput(rig.engine) { buzzes++ }.use { input ->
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
            VolumeInput(rig.engine) { buzzes++ }.use { input ->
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
            VolumeInput(rig.engine) { buzzes++ }.use { input ->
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
                kotlinx.coroutines.yield()
                job.cancel()
                assertEquals(7, seen.size)
                assertEquals(KeyChange(300, VOLUME_UP, true), seen.first())
                assertEquals(power, seen.last())
                assertEquals(0, buzzes)
            }
        }

    @Test
    fun switchingToDaemonCancelsTheHoldAndARepeatedGreetingDoesNotReopenIt() =
        runBlocking {
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            VolumeInput(rig.engine) { buzzes++ }.use { input ->
                input.connect(1, 0)
                input.volume(KeyChange(5_000, VOLUME_DOWN, true))
                rig.hasAccess = true
                input.refresh()
                rig.hasAccess = false
                input.refresh()
                assertNull(input.recover(8_000))
                assertFalse(rig.engine.status.value.paused)
                assertEquals(0, buzzes)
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
}
