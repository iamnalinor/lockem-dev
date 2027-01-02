package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class OperationBoundaryTest : LogOwner {
    @TempDir
    override lateinit var files: File

    private val rig by lazy { FileRig(files) }
    private val engine get() = rig.engine

    @Test
    fun anUnprocessedGreetingWithDebtPreventsReleasingRights() =
        runBlocking<Unit> {
            engine.leave(Leaving.RESET)
            rig.daemon.held += A
            rig.hidden += A
            rig.daemon.connect()
            assertFalse(engine.giveUpRights(false) { error("New debt has not been reconciled") })
            engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
            assertEquals(setOf(A), engine.status.value.held)
        }

    @Test
    fun anUnverifiedNewModeCannotDropAnAppAfterRestart() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.leave(Leaving.MODE_CHANGE)
            assertTrue(engine.giveUpRights(false) { true })
            rig.restart()
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, engine.store.update { it.copy(mode = Mode.ROOT) })
            assertEquals(SettingsUpdate.MUST_RETURN_FIRST, engine.store.update { it.copy(apps = emptyList()) })
            assertFalse(engine.stay())
        }

    @Test
    fun losingTheSessionWhileReturningDefersOnlyTheRemainder() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            engine.lock(LockReason.BUTTON)
            rig.phone.commands.clear()
            rig.phone.afterMove = { _, _ -> rig.daemon.disconnect() }
            assertEquals(LockReport.Pending(true), engine.unlock(UnlockReason.BUTTON))
            assertEquals(listOf(A), rig.phone.commands)
            assertEquals(setOf(B), engine.status.value.held)
            rig.phone.afterMove = null
            rig.restart()
            rig.daemon.connect()
            engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun repeatedRequestWithPartialResultIsNotAcceptedByALaterRefusal() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            val first = RequestId("00000000000000d1", 1)
            var answers = 0
            val request = Request(first, engine.status.value.turn) { answers++ }
            rig.diskWorks = false
            rig.failures[A] = HideResult.Unknown
            engine.unlock(UnlockReason.COMBO, request)
            engine.lock(LockReason.COMBO, Request(first.copy(sequence = 2), null) {})
            assertEquals(0, answers)
            rig.diskWorks = true
            rig.failures.clear()
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.COMBO, request))
            assertEquals(1, answers)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun aCorruptSettingsFileCannotHideTheDebtsOrPreventTheirReturn() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            engine.lock(LockReason.BUTTON)
            files.resolve("settings").writeText("broken")
            files.resolve("settings.old").writeText("broken")
            rig.restart()
            assertEquals(setOf(A, B), engine.status.value.held)
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun failedFinalWriteDoesNotAdvertiseACleanLock() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            rig.phone.afterMove = { _, _ -> rig.diskWorks = false }
            assertEquals(LockReport.Interrupted, engine.lock(LockReason.BUTTON))
            assertEquals(LockReport.Interrupted, engine.status.value.unread)
            rig.diskWorks = true
            rig.phone.afterMove = null
            rig.restart()
            engine.resumeInterrupted()
            assertEquals(LockReport.Interrupted, engine.status.value.unread)
            assertEquals(setOf(A), engine.status.value.held)
        }

    @Test
    fun protectionIsCheckedEvenForTheOnlyPackageInATrial() =
        runBlocking<Unit> {
            engine.startTrial(A)
            rig.protection[A] = Protection.BY_ROLE
            val result = engine.lock(LockReason.COMBO)
            assertEquals(LockReport.Partial(mapOf(A to HideResult.Skipped(Protection.BY_ROLE))), result)
            assertEquals(LockState.UNLOCKED, engine.status.value.state)
            assertTrue(rig.phone.commands.isEmpty())
        }

    @Test
    fun interruptedBeforeTheFirstCommandDoesNotProduceAFalseSuccess() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            val request = Request(RequestId("00000000000000d1", 1), null) { throw ProcessDeath() }
            try {
                engine.lock(LockReason.BUTTON, request)
                error("Did not reach acknowledgement")
            } catch (_: ProcessDeath) {
                rig.restart()
            }
            assertEquals(LockState.LOCKING, engine.status.value.state)
            assertTrue(rig.phone.commands.isEmpty())
            engine.resumeInterrupted()
            engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
            assertEquals(LockReport.Interrupted, engine.status.value.unread)
            assertFalse(engine.status.value.mustReturn)
        }

    private class ProcessDeath : Error()

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
    }
}
