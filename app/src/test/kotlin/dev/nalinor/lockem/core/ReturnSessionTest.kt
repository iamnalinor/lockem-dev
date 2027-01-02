package dev.nalinor.lockem.core

import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.DaemonEvent
import dev.nalinor.lockem.daemon.StandaloneReturn
import dev.nalinor.lockem.daemon.TriggerAction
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

    private val session get() = daemon.connection.value as DaemonConnection.Ready

    private fun event(
        action: TriggerAction = TriggerAction.UNLOCK,
        cause: TriggerCause = TriggerCause.COMBO,
    ) = DaemonEvent.Trigger(
        session.session,
        session.mode,
        RequestId("00000000000000d1", 1),
        engine.now.turn,
        1,
        action,
        cause,
    )

    @Test
    fun computerWithoutSettingsLeavesTheListToTheDaemonThenAcceptsAlone() =
        runBlocking<Unit> {
            rig.hidden += B
            rig.loseSettings()
            val trigger = event(cause = TriggerCause.COMPUTER)
            assertEquals(LockReport.Pending(false), engine.returnRequested(session, trigger))
            assertTrue(daemon.acknowledged.isEmpty())
            assertNull(daemon.config)
            val id = trigger.id.copy(sequence = 2)
            daemon.held += B
            daemon.connect(hasKeys = true, alone = StandaloneReturn(id, TriggerCause.COMPUTER))
            rig.phone.afterMove = { _, _ ->
                assertEquals(listOf(id), daemon.acknowledged)
                assertTrue(files.resolve("lock").isFile)
            }
            engine.connected(session)
            assertTrue(rig.hidden.isEmpty())
            assertNull(daemon.config)
        }

    @Test
    fun incompleteSetupIsNotAnEmptyConfirmedList() =
        runBlocking<Unit> {
            engine.store.update { it.copy(setupDone = false) }
            val trigger = event(cause = TriggerCause.COMPUTER)
            assertEquals(LockReport.Pending(false), engine.returnRequested(session, trigger))
            assertTrue(daemon.acknowledged.isEmpty())
            assertNull(daemon.config)
        }

    @Test
    fun staleLockIsNotAnsweredOnANewerSession() =
        runBlocking<Unit> {
            val trigger = event(TriggerAction.LOCK)
            daemon.connect()
            assertEquals(LockReport.Refused(Refusal.STALE), engine.returnRequested(session, trigger))
            assertTrue(daemon.acknowledged.isEmpty())
            assertEquals(LockState.UNLOCKED, engine.now.state)
        }

    @Test
    fun staleReturnOfTheSameModeWorksOffline() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            val old = session
            val trigger = event()
            daemon.disconnect()
            assertEquals(LockReport.Pending(true), engine.returnRequested(old, trigger))
            assertEquals(LockState.UNLOCKING, engine.now.state)
            daemon.connect()
            engine.connected(session)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun staleReturnOfAnotherModeDoesNotTouchCurrentDebts() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            val trigger = event().copy(mode = Mode.ROOT)
            daemon.connect()
            assertEquals(LockReport.Refused(Refusal.STALE), engine.returnRequested(session, trigger))
            assertEquals(setOf(A), rig.hidden)
            assertTrue(daemon.acknowledged.isEmpty())
        }

    @Test
    fun staleReturnWithLostModeDoesNotGuess() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            val trigger = event()
            rig.loseSettings()
            daemon.connect()
            assertEquals(LockReport.Refused(Refusal.STALE), engine.returnRequested(session, trigger))
            assertEquals(setOf(A), rig.hidden)
        }

    @Test
    fun replacementSessionMustBeReconciledBeforeAnyLock() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            daemon.connect()
            assertEquals(LockReport.Refused(Refusal.NO_ACCESS), engine.lock(LockReason.BUTTON))
            assertTrue(rig.phone.commands.isEmpty())
            engine.connected(session)
            assertEquals(LockReport.Completed, engine.lock(LockReason.BUTTON))
        }

    @Test
    fun aDeferredStandaloneAnswerNeverGoesToAnUnrelatedSession() =
        runBlocking<Unit> {
            rig.hidden += A
            daemon.held += A
            val id = RequestId(daemon.daemon, 1)
            daemon.connect(hasKeys = true, alone = StandaloneReturn(id, TriggerCause.BOOT_KEY))
            rig.diskWorks = false
            rig.failures[A] = HideResult.Unknown
            assertEquals(LockReport.Partial(mapOf(A to HideResult.Unknown)), engine.connected(session))
            assertTrue(daemon.acknowledged.isEmpty())

            daemon.replaceDaemon("00000000000000d2")
            daemon.connect()
            rig.diskWorks = true
            rig.failures.clear()
            assertEquals(LockReport.Completed, engine.connected(session))
            assertTrue(rig.hidden.isEmpty())
            assertTrue(daemon.acknowledged.isEmpty())
        }

    @Test
    fun aStaleAutomaticRequestIsNeitherRecordedNorAnswered() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            val old = event(TriggerAction.LOCK, TriggerCause.AUTO)
            daemon.connect()
            val before = engine.now
            assertEquals(LockReport.Refused(Refusal.STALE), engine.returnRequested(session, old))
            assertEquals(before, engine.now)
            assertFalse(engine.record.answered(old.id))
            assertTrue(daemon.acknowledged.isEmpty())
            assertTrue(rig.phone.commands.isEmpty())
        }

    @Test
    fun aReturnWithTheLiveNumberButWrongModeIsNotAcknowledged() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            daemon.connect(hasKeys = true, mode = Mode.ROOT)
            val invalid = event().copy(mode = Mode.LIGHT)
            assertEquals(LockReport.Refused(Refusal.STALE), engine.returnRequested(session, invalid))
            assertEquals(setOf(A), rig.hidden)
            assertFalse(engine.record.answered(invalid.id))
            assertTrue(daemon.acknowledged.isEmpty())
        }

    @Test
    fun anOfflineOwnerCanFinishAnOldReturnWithoutTheSettingsFile() =
        runBlocking<Unit> {
            val full = FileRig(files, Mode.FULL)
            full.owner = true
            full.hidden += A
            val debts = mapOf(Mode.FULL to setOf(A))
            full.restart(LockStatus(state = LockState.LOCKED, heldByMode = debts))
            val old = full.daemon.connection.value as DaemonConnection.Ready
            val trigger =
                DaemonEvent.Trigger(
                    old.session,
                    Mode.FULL,
                    RequestId("00000000000000d1", 1),
                    0,
                    1,
                    TriggerAction.UNLOCK,
                    TriggerCause.BOOT_KEY,
                )
            full.loseSettings()
            full.daemon.disconnect()
            assertEquals(LockReport.Completed, full.engine.returnRequested(old, trigger))
            assertTrue(full.hidden.isEmpty())
            assertTrue(full.engine.now.paused)
            assertTrue(full.daemon.acknowledged.isEmpty())
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
    }
}
