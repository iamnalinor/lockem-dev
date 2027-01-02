package dev.nalinor.lockem.core

import dev.nalinor.lockem.contract.LockEngineContract
import dev.nalinor.lockem.contract.LockRig
import dev.nalinor.lockem.fake.FakeLockEngine
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PersistentLockEngineTest : LockEngineContract() {
    @TempDir
    lateinit var files: File

    // Step 4 baseline until the file-backed implementation replaces it.
    override val rig: LockRig = FakeLockEngine()
    private val engine get() = rig.engine
    private val status get() = engine.status.value

    @Test
    fun returnIsDurableBeforeAcknowledgementAndResumesWithoutAnotherRequest() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            engine.lock(LockReason.BUTTON)
            val request =
                Request(ID, status.turn) {
                    assertEquals(setOf(A, B), rig.hidden)
                    assertTrue(files.resolve("lock").isFile)
                    val lines = files.resolve("lock").readLines()
                    assertTrue("state UNLOCKING" in lines)
                    assertTrue("answered 00000000000000d1 1" in lines)
                    throw ProcessDeath()
                }
            try {
                engine.unlock(UnlockReason.COMBO, request)
                error("Did not reach acknowledgement")
            } catch (_: ProcessDeath) {
                rig.restart()
            }
            engine.resumeInterrupted()
            engine.adopt(DaemonFindings(Mode.LIGHT, setOf(A, B), null))
            assertTrue(rig.hidden.isEmpty())
            assertFalse(status.mustReturn)
        }

    @Test
    fun standaloneBootReturnWinsInEveryState() =
        runBlocking<Unit> {
            for (state in LockState.entries) {
                rig.hidden += A
                rig.restart(LockStatus(state = state))
                var answers = 0
                val alone = AloneUnlock(UnlockReason.BOOT_KEY, Request(ID, null) { answers++ })
                engine.adopt(DaemonFindings(Mode.LIGHT, setOf(A), alone))
                assertEquals(1, answers)
                assertTrue(rig.hidden.isEmpty())
                assertEquals(LockState.UNLOCKED, status.state)
                assertTrue(status.paused)
            }
        }

    @Test
    fun losingTheSessionAfterAcknowledgementCannotStartAnyCommand() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            val request = Request(ID, 0) { rig.hasAccess = false }
            val failures = mapOf(A to HideResult.NoAccess, B to HideResult.NoAccess)
            assertEquals(LockReport.Partial(failures), engine.lock(LockReason.COMBO, request))
            assertEquals(setOf(A, B), status.held)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun unknownFirstCommandStopsTheBatchUntilReconciliation() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.failures[A] = HideResult.Unknown
            val failures = mapOf(A to HideResult.Unknown, B to HideResult.NoAccess)
            assertEquals(LockReport.Partial(failures), engine.lock(LockReason.BUTTON))
            assertEquals(setOf(A, B), status.held)
            assertTrue(rig.hidden.isEmpty())
        }

    private class ProcessDeath : Error()

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
        val ID = RequestId("00000000000000d1", 1)
    }
}
