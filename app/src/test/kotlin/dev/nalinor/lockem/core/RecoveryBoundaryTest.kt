package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDate

class RecoveryBoundaryTest : LogOwner {
    @TempDir
    override lateinit var files: File

    @Test
    fun lostSettingsCannotStandInForAForcedResetStep() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.apps = setOf(A)
            rig.engine.lock(LockReason.BUTTON)
            rig.failures[A] = HideResult.Unknown
            rig.engine.leave(Leaving.RESET)
            assertFalse(rig.engine.giveUpRights(true) { false })
            rig.loseSettings()
            rig.restart()
            var steps = 0
            val result =
                rig.engine.giveUpRights(true) {
                    steps++
                    false
                }
            assertEquals(1, steps)
            assertFalse(result)
            rig.restart()
            assertEquals(setOf(A), rig.engine.status.value.held)
            assertEquals(RightsRelease(Mode.LIGHT), rig.engine.status.value.release)
        }

    @Test
    fun unsafeLockPathAllowsReturnButNeverImportsOldDebts() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.apps = setOf(A)
            rig.engine.lock(LockReason.BUTTON)
            rig.hidden += B
            val path = files.resolve("lock")
            check(path.delete() && path.mkdir())
            // Isolate .old from the separate list of selected apps disabled by the person.
            rig.loseSettings()
            rig.restart()
            rig.engine.adopt(DaemonFindings(Mode.LIGHT, setOf(B), null))
            assertEquals(setOf(B), rig.engine.now.held)
            rig.engine.unlock(UnlockReason.BUTTON)
            assertEquals(setOf(A), rig.hidden)
            assertTrue(path.isDirectory)
            assertEquals(LockReport.Refused(Refusal.DAMAGED), rig.engine.lock(LockReason.BUTTON))
        }

    @Test
    fun incompleteOwnerScanReturnsKnownAppsAndBlocksRelease() =
        runBlocking<Unit> {
            val rig = FileRig(files, Mode.FULL)
            rig.owner = true
            rig.hidden += A
            rig.phone.apps[B] = Presence.UNKNOWN
            rig.loseSettings()
            files.resolve("lock").writeText("broken")
            rig.restart()
            rig.engine.resumeInterrupted()
            assertEquals(emptySet<String>(), rig.hidden)
            assertTrue(rig.engine.status.value.damaged)
            assertEquals(Mode.FULL, rig.mode)
            rig.engine.leave(Leaving.RESET)
            assertFalse(rig.engine.giveUpRights(false) { error("Scan incomplete") })
            rig.phone.apps[B] = Presence.VISIBLE
            assertTrue(rig.engine.giveUpRights(false) { true })
        }

    @Test
    fun ownerRightsAreNeededEvenWithAConnectedDaemon() =
        runBlocking<Unit> {
            val rig = FileRig(files, Mode.FULL)
            rig.apps = setOf(A)
            assertEquals(LockReport.Refused(Refusal.NO_ACCESS), rig.engine.lock(LockReason.BUTTON))
            rig.owner = true
            assertEquals(LockReport.Completed, rig.engine.lock(LockReason.BUTTON))
            rig.owner = false
            assertEquals(LockReport.Pending(true), rig.engine.unlock(UnlockReason.BUTTON))
            assertEquals(setOf(A), rig.hidden)
            rig.owner = true
            rig.engine.resumeInterrupted()
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun failedFinalWriteDoesNotDisableLockAfterSpaceIsFreed() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.apps = setOf(A)
            rig.engine.lock(LockReason.BUTTON)
            rig.diskWorks = false
            assertEquals(LockReport.Completed, rig.engine.unlock(UnlockReason.BUTTON))
            assertEquals(LockReport.Refused(Refusal.NOT_SAVED), rig.engine.lock(LockReason.BUTTON))
            val spare = files.resolve("lock.spare")
            spare.delete()
            assertFalse(spare.exists())
            rig.diskWorks = true
            assertEquals(LockReport.Completed, rig.engine.lock(LockReason.BUTTON))
            assertEquals(setOf(A), rig.hidden)
            assertTrue(spare.isFile)
        }

    @Test
    fun settledReturnImmediatelyShowsStrays() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.apps = setOf(A)
            rig.engine.lock(LockReason.BUTTON)
            rig.apps = setOf(A, B)
            rig.hidden += B
            assertEquals(emptySet<String>(), rig.engine.now.strays)
            rig.engine.unlock(UnlockReason.BUTTON)
            assertEquals(setOf(B), rig.engine.status.value.strays)
            assertEquals(setOf(B), rig.hidden)
        }

    @Test
    fun lostModeCannotBeReplacedDuringAnExit() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.engine.leave(Leaving.RESET)
            rig.loseSettings()
            val change = rig.engine.store.update { it.copy(mode = Mode.ROOT) }
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, change)
        }

    @Test
    fun missingOptionalFieldsPreserveTheSelection() {
        val old = """{"version":1,"revision":9,"mode":"LIGHT","setupDone":true,"apps":["app.a"],"vibrate":false}"""
        val saved = readSettings(old)
        assertEquals(listOf(A), saved.apps)
        assertEquals(9L, saved.revision)
        assertFalse(saved.vibrate)
        assertTrue(saved.trainingReminders)
    }

    @Test
    fun unsafeOriginalFileNeverAuthorizesAChange() =
        runBlocking<Unit> {
            val values = FileOriginalValues(files)
            files.resolve("original").mkdir()
            assertNull(values.saved(RestoreAt.RESET))
            assertFalse(values.change("key", null, RestoreAt.RESET) { error("Not durable") })
        }

    @Test
    fun movingClockBackDoesNotDeleteLaterLogs() =
        runBlocking<Unit> {
            val log = FileEventLog(files)
            val dir = files.resolve("log").apply { mkdirs() }
            val later = dir.resolve(LocalDate.now().plusDays(1).toString())
            later.writeText("later")
            log.read()
            assertTrue(later.exists())
            log.clear()
            assertFalse(later.exists())
        }

    @Test
    fun duplicateAnswerRefreshesItsPlaceWithoutLoweringTheNumber() =
        runBlocking<Unit> {
            val engine = FileRig(files).engine
            engine.setPaused(true)

            suspend fun refuse(
                number: Int,
                sequence: Long,
            ) {
                val id = RequestId(number.toString().padStart(16, '0'), sequence)
                engine.lock(LockReason.BUTTON, Request(id, null) {})
            }
            for (i in 1..16) refuse(i, 2)
            refuse(1, 1)
            refuse(17, 1)
            val answers = LockRecord.decode(requireNotNull(StateFile(files, "lock").read())).answered
            assertEquals(16, answers.size)
            assertEquals(2L, answers["0000000000000001"])
            assertNull(answers["0000000000000002"])
        }

    @Test
    fun unreadableContentRetainsThePreviousDebtsAndAllowsReturn() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.apps = setOf(A)
            rig.engine.lock(LockReason.BUTTON)
            val path = files.resolve("lock")
            check(path.setReadable(false))
            try {
                rig.restart()
                assertTrue(rig.engine.status.value.damaged)
                assertEquals(setOf(A), rig.engine.status.value.held)
                assertEquals(LockReport.Completed, rig.engine.unlock(UnlockReason.BUTTON))
                assertTrue(rig.hidden.isEmpty())
            } finally {
                check(path.setReadable(true))
            }
        }

    @Test
    fun fullOwnerCannotBeReplacedAfterSettingsLoss() =
        runBlocking<Unit> {
            val rig = FileRig(files, Mode.FULL)
            rig.owner = true
            rig.loseSettings()
            val change = rig.engine.store.update { it.copy(mode = Mode.LIGHT) }
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, change)
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
    }
}
