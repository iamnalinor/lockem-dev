package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.FileRig
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LockStatus
import dev.nalinor.lockem.core.LogOwner
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.PhoneKey
import dev.nalinor.lockem.core.Settings
import dev.nalinor.lockem.core.StateFile
import dev.nalinor.lockem.core.connected
import dev.nalinor.lockem.core.encode
import dev.nalinor.lockem.core.exclusive
import dev.nalinor.lockem.daemon.DaemonConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class VolumeRecoveryTest : LogOwner {
    @TempDir
    override lateinit var files: File

    private val rig by lazy { FileRig(files) }

    @Test
    fun doNotScheduleRecoveryBeforeTheBootMarkerIsCheckedButKeepAnEarlyPress() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            VolumeInput(rig.engine, this, { error("Unexpected recovery") }).use { input ->
                for (attempt in 1..2) {
                    val acquired = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val other =
                        launch {
                            files.exclusive {
                                acquired.complete(Unit)
                                release.await()
                            }
                        }
                    acquired.await()
                    val connection = async(start = CoroutineStart.UNDISPATCHED) { input.connect(77, 0) }
                    try {
                        input.volume(down(100))
                        assertNull(input.deadline)
                    } finally {
                        release.complete(Unit)
                    }
                    other.join()
                    connection.await()
                    if (attempt == 1) {
                        assertEquals(3_100L, input.deadline)
                    } else {
                        assertNull(input.deadline)
                        assertNull(input.recover(3_100))
                    }
                    input.disconnect()
                }
            }
        }

    @Test
    fun aReleaseAtThreeSecondsStillCountsIfDeliveryBeatsTheTimer() {
        val window = BootWindow(0)
        window.key(down(5_000))
        window.key(down(8_000).copy(down = false))
        assertTrue(window.due(8_001))
        val boundary = BootWindow(0)
        boundary.key(down(6_000))
        assertTrue(boundary.due(9_000))
        val after = BootWindow(0)
        after.key(down(6_001))
        assertFalse(after.due(9_001))
    }

    @Test
    fun timingConstantsMatchProtocolHeader() {
        val path = listOf("daemon/src/protocol.h", "../daemon/src/protocol.h").map(Path::of).first(Files::exists)
        val defined =
            Regex("""^#define (\w+) (\d+)""", RegexOption.MULTILINE)
                .findAll(Files.readString(path))
                .associate { it.groupValues[1] to it.groupValues[2].toLong() }
        assertEquals(defined["BOOT_KEY_WINDOW_MS"], BOOT_KEY_WINDOW_MS)
        assertEquals(defined["BOOT_KEY_HOLD_MS"], BOOT_KEY_HOLD_MS)
        assertEquals(defined["GRAB_LEASE_MS"], GRAB_LEASE_MS)
    }

    @Test
    fun fullReturnsImmediatelyWithoutAdbAndBuzzesBeforeShowingAnything() =
        runBlocking {
            rig.hasAccess = false
            val apps = setOf("app.a", "app.b")
            rig.hidden.addAll(apps)
            val settings = Settings(mode = Mode.FULL, setupDone = true, apps = apps.toList())
            assertTrue(StateFile(files, "settings").write(settings.encode()))
            rig.restart(LockStatus(state = LockState.LOCKED, heldByMode = mapOf(Mode.FULL to apps)))
            val feedback = mutableListOf<Set<String>>()
            VolumeInput(rig.engine, this, { feedback += rig.hidden.toSet() }).use { input ->
                input.connect(7, 0)
                input.volume(down(5_000))
                assertNull(input.recover(7_999))
                assertEquals(LockReport.Completed, input.recover(8_000))
                assertEquals(listOf(setOf("app.a", "app.b")), feedback)
                assertTrue(rig.hidden.isEmpty())
                assertEquals(LockState.UNLOCKED, rig.engine.status.value.state)
                assertTrue(rig.engine.status.value.paused)
            }
        }

    @Test
    fun lostSettingsStillAllowsBootRecoveryWhileLocked() =
        runBlocking {
            rig.apps = setOf("app.a")
            assertEquals(LockReport.Completed, rig.engine.lock(LockReason.BUTTON))
            files.resolve("settings").delete()
            files.resolve("settings.old").delete()
            rig.restart()
            assertNull(rig.engine.store.settings.value.mode)
            assertEquals(LockState.LOCKED, rig.engine.status.value.state)
            rig.hasAccess = false
            var buzzes = 0
            VolumeInput(rig.engine, this, { buzzes++ }).use { input ->
                input.connect(55, 0)
                input.volume(down(5_000))
                assertEquals(LockReport.Pending(true), input.recover(8_000))
                assertTrue(rig.engine.status.value.paused)
                assertTrue(rig.engine.status.value.waitingForAccess)
                assertEquals(1, buzzes)
            }
            reconnect()
        }

    @Test
    fun failedBootMarkerWriteDoesNotBlockFutureLocks() =
        runBlocking {
            rig.apps = setOf("app.a")
            rig.diskWorks = false
            assertFalse(rig.engine.claimBoot(41))
            rig.diskWorks = true
            assertEquals(LockReport.Completed, rig.engine.lock(LockReason.BUTTON))
            assertFalse(rig.engine.claimBoot(41))
        }

    @Test
    fun onlyTheStartOfTheHoldHasToFitInTheWindow() {
        val window = BootWindow(10_000)
        window.key(down(15_000))
        assertEquals(18_000L, window.deadline)
        assertFalse(window.due(17_999))
        assertTrue(window.due(18_000))
        assertFalse(window.due(18_001))
        window.key(down(18_002))
        assertNull(window.deadline)
    }

    @Test
    fun latePressShortHoldAndNoPressDoNotTriggerRecovery() {
        val late = BootWindow(0)
        late.key(down(7_000))
        assertFalse(late.due(10_000))
        val early = BootWindow(0)
        early.key(down(4_000))
        early.key(down(6_999).copy(down = false))
        assertFalse(early.due(7_000))
        assertFalse(BootWindow(0).due(10_000))
    }

    @Test
    fun aSecondAttemptCanStartInTheWindowAndVolumeUpCannotCancelIt() {
        val window = BootWindow(0)
        window.key(down(100))
        window.key(down(150).copy(down = false))
        window.key(down(5_999))
        window.key(KeyChange(6_100, PhoneKey.VOLUME_UP, true))
        assertTrue(window.due(8_999))
    }

    @Test
    fun unlockedBootDoesNotBecomeARecoveryWindowOnRebind() =
        runBlocking {
            assertFalse(rig.engine.claimBoot(30))
            rig.engine.lock(LockReason.BUTTON)
            rig.restart()
            assertFalse(rig.engine.claimBoot(30))
            assertTrue(rig.engine.claimBoot(31))
            rig.restart()
            assertFalse(rig.engine.claimBoot(31))
        }

    @Test
    fun rootDoesNotOpenTheAccessibilityWindow() {
        assertFalse(offersVolumeRecovery(Mode.ROOT))
        assertTrue(offersVolumeRecovery(Mode.FULL))
        assertTrue(offersVolumeRecovery(Mode.LIGHT))
    }

    @Test
    fun holdBeforeTheCutoffPausesAndReturnsEveryAppAfterProcessDeathAndReconnect() =
        runBlocking {
            holdWithNoAccess(true)
            rig.restart()
            assertTrue(rig.engine.status.value.paused)
            reconnect()
        }

    @Test
    fun failedWriteKeepsTheReturnInMemoryAndReportsUnsaved() =
        runBlocking {
            holdWithNoAccess(false)
            rig.diskWorks = true
            reconnect()
        }

    private suspend fun holdWithNoAccess(diskWorks: Boolean) =
        coroutineScope {
            rig.apps = setOf("app.a", "app.b")
            assertEquals(LockReport.Completed, rig.engine.lock(LockReason.BUTTON))
            rig.hasAccess = false
            rig.diskWorks = diskWorks
            val feedback = mutableListOf<LockState>()
            val input = VolumeInput(rig.engine, this, { feedback += rig.engine.status.value.state })
            input.use {
                it.connect(33, 100)
                it.volume(down(5_100))
                assertEquals(LockReport.Pending(diskWorks), it.recover(8_100))
                assertEquals(listOf(LockState.LOCKED), feedback)
                assertTrue(rig.engine.status.value.paused)
                assertTrue(rig.engine.status.value.waitingForAccess)
                assertNull(it.recover(8_200))
            }
        }

    private suspend fun reconnect() {
        rig.hasAccess = true
        rig.engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
        assertTrue(rig.hidden.isEmpty())
        assertTrue(rig.engine.status.value.paused)
        assertEquals(LockState.UNLOCKED, rig.engine.status.value.state)
    }

    private fun down(time: Long) = KeyChange(time, PhoneKey.VOLUME_DOWN, true)
}
