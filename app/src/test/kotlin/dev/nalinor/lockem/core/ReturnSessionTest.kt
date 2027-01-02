package dev.nalinor.lockem.core

import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.StandaloneReturn
import dev.nalinor.lockem.daemon.TriggerCause
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ReturnSessionTest : LogOwner {
    @TempDir
    override lateinit var files: File

    private val rig by lazy { FileRig(files) }
    private val daemon get() = rig.daemon
    private val engine get() = rig.engine

    @Test
    fun returnOnlyGreetingKeepsItsOwnModeAndDoesNotReceiveTheSelection() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            rig.hidden += B
            daemon.held += B
            daemon.connect(DaemonAbility.RETURN_ONLY, hasKeys = true, mode = Mode.ROOT)
            engine.connected(daemon.connection.value as DaemonConnection.Ready)
            assertEquals(mapOf(Mode.ROOT to setOf(B)), engine.status.value.heldByMode)
            assertNull(daemon.config)
            assertEquals(setOf(B), daemon.held)
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun computerUsesTheNewSelectionEvenIfTheOlderOneWasNotEmpty() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.connected(daemon.connection.value as DaemonConnection.Ready)
            daemon.disconnect()
            rig.apps = setOf(B)
            rig.hidden += setOf(A, B)
            val id = RequestId("00000000000000d1", 1)
            daemon.connect(hasKeys = true, alone = StandaloneReturn(id, TriggerCause.COMPUTER))
            rig.phone.afterMove = { _, _ ->
                assertEquals(listOf(id), daemon.acknowledged)
                assertEquals(setOf(B), daemon.config?.apps)
                assertEquals(setOf(B), daemon.held)
            }
            engine.connected(daemon.connection.value as DaemonConnection.Ready)
            assertEquals(setOf(A), rig.hidden)
            assertTrue(engine.status.value.paused)
        }

    @Test
    fun aTrialDoesNotEndAtReconnectButDoesAtRestart() =
        runBlocking<Unit> {
            engine.setPaused(true)
            engine.startTrial(A)
            engine.lock(LockReason.COMBO)
            engine.connected(daemon.connection.value as DaemonConnection.Ready)
            assertEquals(setOf(A), rig.hidden)
            rig.restart()
            engine.resumeInterrupted()
            assertFalse(engine.status.value.mustReturn)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun aFailedTrialRemainsRecoverableAndDoesNotDropItsDebt() =
        runBlocking<Unit> {
            engine.startTrial(A)
            engine.lock(LockReason.COMBO)
            rig.failures[A] = HideResult.Unknown
            assertEquals(LockReport.Partial(mapOf(A to HideResult.Unknown)), engine.endTrial())
            rig.restart()
            assertEquals(A, engine.status.value.trial)
            assertEquals(setOf(A), engine.status.value.held)
            rig.failures.clear()
            engine.resumeInterrupted()
            assertFalse(engine.status.value.mustReturn)
        }

    @Test
    fun aFailedWriteNeverPermitsALock() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            rig.diskWorks = false
            assertEquals(LockReport.Refused(Refusal.NOT_SAVED), engine.lock(LockReason.BUTTON))
            assertTrue(rig.phone.commands.isEmpty())
            assertFalse(engine.status.value.mustReturn)
        }

    @Test
    fun socketDebtCallbackSeesOnlyItsOwnUnconfirmedAppsAcrossRestarts() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            rig.hidden += B
            engine.adopt(DaemonFindings(Mode.ROOT, setOf(A, B), null))
            rig.restart()
            val debts: (Mode) -> Set<String> = engine::debts
            assertEquals(setOf(A), debts(Mode.LIGHT))
            assertEquals(setOf(A, B), debts(Mode.ROOT))
            assertTrue(debts(Mode.FULL).isEmpty())
            assertEquals(LockReport.Pending(true), engine.unlock(UnlockReason.BUTTON))
            assertTrue(debts(Mode.LIGHT).isEmpty())
            assertEquals(setOf(A, B), debts(Mode.ROOT))
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
    }
}
