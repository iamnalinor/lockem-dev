package dev.nalinor.lockem.contract

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.core.AloneUnlock
import dev.nalinor.lockem.core.DaemonFindings
import dev.nalinor.lockem.core.Leaving
import dev.nalinor.lockem.core.LockEngine
import dev.nalinor.lockem.core.LockExtra
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LockStatus
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.Request
import dev.nalinor.lockem.core.RequestId
import dev.nalinor.lockem.core.RightsRelease
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A phone in Light around a [LockEngine]. Everything can be changed in the middle of a test. */
interface LockRig {
    /** Another object after [restart]. */
    val engine: LockEngine

    /** The chosen apps. All of them are installed. */
    var apps: Set<String>

    /** The saved mode, for a test that switches it. The daemon that answers is of this mode too. */
    var mode: Mode

    /** What is hidden on the phone now, whoever hid it. */
    val hidden: MutableSet<String>

    /** Apps that answer a command with something else than [HideResult.Done], and do not change. */
    val failures: MutableMap<String, HideResult>
    val protection: MutableMap<String, Protection>
    var hasAccess: Boolean
    var diskWorks: Boolean

    /** The process died and started again with [onDisk], or with what the engine itself saved. */
    fun restart(onDisk: LockStatus? = null)

    /** The settings cannot be read any more, and [apps] with them. What [engine] saved is intact. */
    fun loseSettings()

    val extras: MutableList<LockExtra>

    fun unknownPresence(app: String)

    fun configure(
        hideSelf: Boolean = true,
        sameCombos: Boolean = false,
    )
}

/**
 * What every [LockEngine] does, the fake one and the real one of step 7. Each of them runs it by
 * extending this class.
 */
abstract class LockEngineContract {
    protected abstract val rig: LockRig
    private val engine get() = rig.engine
    private val status get() = engine.status.value

    /** What the glue does after a start: the daemon greets and has nothing to say. */
    private suspend fun start(
        held: Set<String> = emptySet(),
        alone: AloneUnlock? = null,
    ): LockReport {
        engine.resumeInterrupted()
        return engine.adopt(DaemonFindings(Mode.LIGHT, held, alone))
    }

    @Test
    fun unfinishedReturnOnAFullDiskIsNotUndoneByARestart() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += setOf(A, B)
            rig.restart(LockStatus(state = LockState.LOCKING, heldByMode = mapOf(Mode.LIGHT to setOf(A, B))))
            rig.diskWorks = false
            rig.failures[B] = HideResult.Failed(null)
            engine.unlock(UnlockReason.COMBO)
            assertEquals(setOf(B), rig.hidden)
            rig.restart()
            assertEquals(LockState.LOCKING, status.state)
            assertEquals(setOf(A, B), status.held)
            start()
            assertEquals(setOf(B), rig.hidden)
            assertEquals(LockState.LOCKED, status.state)
            assertTrue(B in status.held)
        }

    @Test
    fun interruptedLockingHidesNothingMore() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += B
            rig.restart(LockStatus(state = LockState.LOCKING, heldByMode = mapOf(Mode.LIGHT to setOf(A, B))))
            start()
            assertEquals(setOf(B), rig.hidden)
            assertEquals(LockState.LOCKED, status.state)
            assertEquals(LockReport.Interrupted, status.lastReport)
            assertFalse(status.selfHidden)
            assertEquals(LockReport.Completed, engine.lock(LockReason.COMBO))
            assertEquals(setOf(A, B), rig.hidden)
        }

    @Test
    fun lockingInterruptedBeforeTheFirstAppEndsUnlocked() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.restart(LockStatus(state = LockState.LOCKING, heldByMode = mapOf(Mode.LIGHT to setOf(A, B))))
            start()
            assertEquals(LockState.UNLOCKED, status.state)
            assertEquals(LockReport.Interrupted, status.lastReport)
            assertEquals(emptySet<String>(), status.held)
            assertEquals(LockReport.Completed, engine.lock(LockReason.COMBO))
            assertEquals(LockReport.Interrupted, status.unread)
        }

    @Test
    fun aFailedLockIsRememberedUntilItIsShown() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.failures[B] = HideResult.Failed(null)
            val failed = engine.lock(LockReason.BUTTON)
            rig.failures.clear()
            engine.unlock(UnlockReason.COMBO)
            assertEquals(LockReport.Completed, status.lastReport)
            rig.restart()
            start()
            assertEquals(LockReport.Partial(mapOf(B to HideResult.Failed(null))), failed)
            assertEquals(failed, status.unread)
            assertFalse(engine.dismissReport(LockReport.Interrupted))
            rig.diskWorks = false
            assertFalse(engine.dismissReport(failed))
            assertEquals(failed, status.unread)
            rig.diskWorks = true
            assertTrue(engine.dismissReport(failed))
            rig.restart()
            assertNull(status.unread)
        }

    @Test
    fun returnByADaemonThatDiedIsNotUndone() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += B
            rig.restart(LockStatus(state = LockState.LOCKING, heldByMode = mapOf(Mode.LIGHT to setOf(A, B))))
            // The new daemon does not know that the previous one began to return the apps.
            start(held = setOf(B))
            assertEquals(setOf(B), rig.hidden)
        }

    @Test
    fun appThatBecameProtectedIsReturnedButNotHiddenAgain() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            engine.lock(LockReason.BUTTON)
            rig.failures[A] = HideResult.Unknown
            engine.unlock(UnlockReason.BUTTON)
            rig.failures.clear()
            rig.hidden -= A
            rig.protection[A] = Protection.BY_ROLE
            val report = engine.lock(LockReason.COMBO)
            assertEquals(LockReport.Partial(mapOf(A to HideResult.Skipped(Protection.BY_ROLE))), report)
            assertEquals(setOf(B), rig.hidden)
            assertTrue(A in status.held)
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.COMBO))
            assertEquals(emptySet<String>(), status.held)
        }

    @Test
    fun appWithUnknownProtectionStaysInView() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            rig.protection[A] = Protection.UNKNOWN
            val report = engine.lock(LockReason.COMBO)
            assertEquals(LockReport.Partial(mapOf(A to HideResult.Skipped(Protection.UNKNOWN))), report)
            assertEquals(emptySet<String>(), rig.hidden)
        }

    @Test
    fun nothingLocksBetweenTheReturnAndTheLossOfRights() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            assertEquals(LockReport.Completed, engine.leave(Leaving.RESET))
            assertEquals(LockReport.Refused(Refusal.LEAVING), engine.lock(LockReason.AUTO))
            rig.restart()
            start()
            assertEquals(Leaving.RESET, status.leaving)
            assertEquals(LockReport.Refused(Refusal.LEAVING), engine.lock(LockReason.COMBO))
            assertEquals(LockReport.Refused(Refusal.LEAVING), engine.startTrial(A))
            assertTrue(engine.giveUpRights(force = false) { true })
            assertEquals(emptySet<String>(), rig.hidden)
            rig.restart()
            start()
            assertFalse(engine.stay())
            assertEquals(LockReport.Refused(Refusal.LEAVING), engine.lock(LockReason.BUTTON))
        }

    @Test
    fun aFailedStepMayHaveAlreadyRemovedRights() =
        runBlocking<Unit> {
            engine.leave(Leaving.MODE_CHANGE)
            assertFalse(engine.giveUpRights(force = false) { false })
            rig.restart()
            assertFalse(engine.stay())
            assertEquals(Leaving.MODE_CHANGE, status.leaving)
            assertTrue(engine.giveUpRights(force = false) { true })
        }

    @Test
    fun resetReplacesAnExitThatCannotFinish() =
        runBlocking<Unit> {
            engine.leave(Leaving.MODE_CHANGE)
            assertFalse(engine.giveUpRights(force = false) { false })
            assertEquals(LockReport.Refused(Refusal.LEAVING), engine.leave(Leaving.MODE_CHANGE))
            // The rescue screen begins with the same call, whatever the previous process has done.
            repeat(2) {
                rig.restart()
                assertEquals(LockReport.Completed, engine.leave(Leaving.RESET))
                assertEquals(Leaving.RESET, status.leaving)
                assertEquals(RightsRelease(Mode.LIGHT), status.release)
                assertFalse(engine.stay())
            }
            assertEquals(LockReport.Refused(Refusal.LEAVING), engine.leave(Leaving.MODE_CHANGE))
            assertTrue(engine.giveUpRights(force = false) { true })
        }

    @Test
    fun resetIsOpenWhenTheNewModeNeverStarts() =
        runBlocking<Unit> {
            switchToRoot()
            rig.hasAccess = false
            assertFalse(engine.stay())
            var steps = 0
            assertEquals(LockReport.Completed, engine.leave(Leaving.RESET))
            assertEquals(RightsRelease(Mode.LIGHT), status.release)
            assertTrue(engine.giveUpRights(force = false) { ++steps > 0 })
            assertEquals(1, steps)
        }

    @Test
    fun rightsOfTheNewModeStayAfterTheSwitch() =
        runBlocking<Unit> {
            switchToRoot()
            rig.restart()
            var steps = 0
            assertTrue(engine.giveUpRights(force = false) { ++steps > 0 })
            assertEquals(0, steps)
            assertTrue(engine.stay())
            assertNull(status.leaving)
        }

    @Test
    fun aLostModeIsNotAFinishedSwitch() =
        runBlocking<Unit> {
            switchToRoot()
            rig.loseSettings()
            rig.restart()
            var steps = 0
            assertTrue(engine.giveUpRights(force = false) { ++steps > 0 })
            assertEquals(1, steps)
            assertFalse(engine.stay())
            assertEquals(Leaving.MODE_CHANGE, status.leaving)
        }

    @Test
    fun anUnknownPreviousModeIsNotGuessedLater() =
        runBlocking<Unit> {
            rig.loseSettings()
            engine.leave(Leaving.MODE_CHANGE)
            assertFalse(engine.giveUpRights(force = false) { false })
            assertEquals(RightsRelease(from = null), status.release)
            rig.restart()
            var steps = 0
            assertTrue(engine.giveUpRights(force = false) { ++steps > 0 })
            assertEquals(1, steps)
            assertEquals(RightsRelease(from = null, verified = true), status.release)
        }

    private suspend fun switchToRoot() {
        engine.leave(Leaving.MODE_CHANGE)
        assertTrue(engine.giveUpRights(force = false) { true })
        rig.mode = Mode.ROOT
    }

    @Test
    fun aDamagedFileForbidsLockingUntilEverythingIsBack() =
        runBlocking<Unit> {
            val held = mapOf(Mode.LIGHT to setOf(A))
            rig.apps = setOf(A, B)
            rig.hidden += A
            rig.restart(LockStatus(state = LockState.LOCKED, heldByMode = held, damaged = true))
            start()
            assertEquals(LockReport.Refused(Refusal.DAMAGED), engine.lock(LockReason.COMBO))
            assertEquals(LockReport.Refused(Refusal.DAMAGED), engine.startTrial(B))
            assertFalse(engine.stay())
            assertTrue(status.damaged)
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertFalse(status.damaged)
            assertEquals(LockReport.Completed, engine.lock(LockReason.COMBO))
        }

    @Test
    fun aDamagedFileWithNothingHiddenIsSettledByAConnection() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            rig.restart(LockStatus(damaged = true))
            engine.resumeInterrupted()
            assertEquals(LockReport.Refused(Refusal.DAMAGED), engine.lock(LockReason.COMBO))
            assertEquals(emptySet<String>(), rig.hidden)
            engine.adopt(DaemonFindings(Mode.LIGHT, emptySet(), alone = null))
            assertFalse(status.damaged)
            rig.restart()
            assertFalse(status.damaged)
            start()
            assertEquals(LockReport.Completed, engine.lock(LockReason.COMBO))
        }

    @Test
    fun rightsStayUntilDamageIsReconciled() =
        runBlocking<Unit> {
            rig.restart(LockStatus(damaged = true))
            engine.resumeInterrupted()
            engine.leave(Leaving.MODE_CHANGE)
            var steps = 0
            assertFalse(engine.giveUpRights(force = false) { ++steps > 0 })
            assertEquals(0, steps)
            assertNull(status.release)
            engine.adopt(DaemonFindings(Mode.LIGHT, emptySet(), alone = null))
            assertFalse(engine.stay())
            assertTrue(engine.giveUpRights(force = false) { ++steps > 0 })
        }

    @Test
    fun damageStaysWhileTheModeIsLost() =
        runBlocking<Unit> {
            rig.restart(LockStatus(damaged = true))
            rig.loseSettings()
            start()
            assertTrue(status.damaged)
            engine.leave(Leaving.MODE_CHANGE)
            var steps = 0
            assertFalse(engine.giveUpRights(force = false) { ++steps > 0 })
            assertEquals(0, steps)
        }

    @Test
    fun aPersonCanRepeatTheReconciliation() =
        runBlocking<Unit> {
            rig.restart(LockStatus(damaged = true))
            engine.resumeInterrupted()
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.unlock(UnlockReason.COMBO))
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertEquals(LockState.UNLOCKED, status.state)
            assertTrue(status.damaged)
            engine.adopt(DaemonFindings(Mode.LIGHT, emptySet(), alone = null))
            assertFalse(status.damaged)
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.unlock(UnlockReason.BUTTON))
        }

    @Test
    fun theEndOfATrialSettlesDamageToo() =
        runBlocking<Unit> {
            val held = mapOf(Mode.LIGHT to setOf(A))
            rig.hidden += A
            rig.failures[A] = HideResult.Unknown
            rig.restart(LockStatus(state = LockState.LOCKED, heldByMode = held, trial = A, damaged = true))
            start()
            assertTrue(status.damaged)
            rig.failures.clear()
            assertEquals(LockReport.Completed, engine.endTrial())
            assertNull(status.trial)
            assertFalse(status.damaged)
        }

    @Test
    fun aDamagedFileDoesNotEndAnExit() =
        runBlocking<Unit> {
            val release = RightsRelease(Mode.LIGHT)
            rig.restart(LockStatus(damaged = true, leaving = Leaving.MODE_CHANGE, release = release))
            start()
            assertTrue(status.damaged)
            assertFalse(engine.stay())
            assertEquals(Leaving.MODE_CHANGE, status.leaving)
            assertTrue(engine.giveUpRights(force = false) { true })
            rig.mode = Mode.ROOT
            assertTrue(engine.stay())
            assertFalse(status.damaged)
        }

    @Test
    fun noIrreversibleStepWithoutADurableDecision() =
        runBlocking<Unit> {
            engine.leave(Leaving.RESET)
            rig.diskWorks = false
            var called = false
            assertFalse(
                engine.giveUpRights(force = true) {
                    called = true
                    true
                },
            )
            assertFalse(called)
            rig.diskWorks = true
            assertTrue(engine.stay())
            assertNull(status.leaving)
        }

    @Test
    fun refusedResetWhileWaitingCannotGiveUpRights() =
        runBlocking<Unit> {
            waitForAccess()
            rig.diskWorks = false
            assertEquals(LockReport.Refused(Refusal.NOT_SAVED), engine.leave(Leaving.RESET))
            var called = false
            engine.giveUpRights(force = true) {
                called = true
                true
            }
            assertFalse(called)
            assertNull(status.leaving)
            assertEquals(setOf(A), status.held)
        }

    @Test
    fun failedPauseAndCancellationWhileWaitingLeaveTheStateIntact() =
        runBlocking<Unit> {
            waitForAccess()
            engine.leave(Leaving.RESET)
            val before = status
            rig.hasAccess = true
            rig.diskWorks = false
            assertFalse(engine.stay())
            assertFalse(engine.setPaused(true))
            assertEquals(before, status)
        }

    private suspend fun waitForAccess() {
        rig.apps = setOf(A)
        engine.lock(LockReason.BUTTON)
        rig.hasAccess = false
        assertEquals(LockReport.Pending(saved = true), engine.unlock(UnlockReason.BUTTON))
    }

    @Test
    fun rightsStayWhileAnAppIsHidden() =
        runBlocking<Unit> {
            var steps = 0
            rig.apps = setOf(A)
            assertFalse(engine.giveUpRights(force = true) { ++steps > 0 })
            engine.lock(LockReason.BUTTON)
            rig.failures[A] = HideResult.Failed(null)
            engine.leave(Leaving.MODE_CHANGE)
            assertFalse(engine.giveUpRights(force = false) { ++steps > 0 })
            assertFalse(engine.giveUpRights(force = true) { ++steps > 0 })
            engine.leave(Leaving.RESET)
            assertFalse(engine.giveUpRights(force = false) { ++steps > 0 })
            assertEquals(0, steps)
            assertFalse(engine.giveUpRights(force = true) { false })
            assertEquals(setOf(A), status.held)
            assertTrue(engine.giveUpRights(force = true) { ++steps > 0 })
            assertFalse(status.mustReturn)
        }

    @Test
    fun resetDoesNotBeginWithoutTheDisk() =
        runBlocking<Unit> {
            rig.diskWorks = false
            assertEquals(LockReport.Refused(Refusal.NOT_SAVED), engine.leave(Leaving.RESET))
            assertNull(status.leaving)
        }

    @Test
    fun refusalStaysFinalWhenItsReasonIsGone() =
        runBlocking<Unit> {
            var answers = 0
            rig.apps = setOf(A)
            engine.setPaused(true)
            val request = Request(ID, status.turn) { answers++ }
            assertEquals(LockReport.Refused(Refusal.PAUSED), engine.lock(LockReason.COMBO, request))
            engine.setPaused(false)
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.COMBO, request))
            rig.restart()
            start()
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.COMBO, request))
            assertEquals(emptySet<String>(), rig.hidden)
            assertEquals(3, answers)
        }

    @Test
    fun callsWaitForEachOther() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            val gate = CompletableDeferred<Unit>()
            val lock = async { engine.lock(LockReason.COMBO, Request(ID, turn = null) { gate.await() }) }
            yield()
            val unlock = async { engine.unlock(UnlockReason.BUTTON) }
            yield()
            gate.complete(Unit)
            assertEquals(LockReport.Completed, lock.await())
            assertEquals(LockReport.Completed, unlock.await())
            assertEquals(LockState.UNLOCKED, status.state)
            assertEquals(emptySet<String>(), rig.hidden)
        }

    @Test
    fun trialLocksOnlyWithTheCombo() =
        runBlocking<Unit> {
            engine.startTrial(A)
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.AUTO))
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.BUTTON))
            assertEquals(LockReport.Completed, engine.lock(LockReason.COMBO))
            assertEquals(setOf(A), rig.hidden)
        }

    @Test
    fun aTrialForgetsTheAppOnlyWhenTheOutcomeIsKnown() =
        runBlocking<Unit> {
            engine.startTrial(A)
            rig.failures[A] = HideResult.Failed(null)
            engine.lock(LockReason.COMBO)
            assertEquals(LockState.UNLOCKED, status.state)
            assertEquals(emptySet<String>(), status.held)
            // Still in view, but the command may be running.
            rig.failures[A] = HideResult.Unknown
            engine.lock(LockReason.COMBO)
            assertEquals(LockState.LOCKED, status.state)
            assertEquals(setOf(A), status.held)
        }

    @Test
    fun appDisabledByThePersonComesBackOnlyOnRequest() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += A
            rig.restart(LockStatus(strays = setOf(A)))
            start()
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.unlock(UnlockReason.COMBO))
            engine.lock(LockReason.BUTTON)
            assertEquals(setOf(B), status.held)
            engine.leave(Leaving.RESET)
            assertEquals(setOf(A), rig.hidden)
            assertFalse(engine.giveUpRights(force = false) { true })
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertEquals(emptySet<String>(), rig.hidden)
        }

    @Test
    fun commandFromAComputerReturnsTheWholeList() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += setOf(A, OTHER)
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.COMPUTER))
            assertEquals(setOf(OTHER), rig.hidden)
            assertTrue(status.paused)
            assertEquals(LockState.UNLOCKED, status.state)
        }

    @Test
    fun commandFromAComputerWithoutAListIsLeftToTheDaemon() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            rig.hidden += B
            rig.loseSettings()
            val before = status
            var answers = 0
            val request = Request(ID, turn = null) { answers++ }
            repeat(2) {
                assertEquals(LockReport.Pending(saved = false), engine.unlock(UnlockReason.COMPUTER, request))
                assertEquals(before, status)
            }
            assertEquals(0, answers)
            val alone = AloneUnlock(UnlockReason.COMPUTER, Request(ID.copy(sequence = 2), turn = null) { answers++ })
            val findings = DaemonFindings(Mode.LIGHT, setOf(A, B), alone)
            assertEquals(LockReport.Completed, engine.adopt(findings))
            assertEquals(1, answers)
            assertEquals(emptySet<String>(), rig.hidden)
            assertTrue(status.paused)
        }

    @Test
    fun anEmptyListIsAListToo() =
        runBlocking<Unit> {
            var answers = 0
            val request = Request(ID, turn = null) { answers++ }
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.COMPUTER, request))
            assertEquals(1, answers)
        }

    @Test
    fun aloneIsFinishedEvenWhenItsTriggerWasAnswered() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            engine.lock(LockReason.COMBO)
            val late = Request(ID, turn = 0) { }
            assertEquals(LockReport.Refused(Refusal.STALE), engine.unlock(UnlockReason.COMBO, late))
            rig.hidden -= A
            val alone = AloneUnlock(UnlockReason.COMBO, Request(ID.copy(sequence = 2), turn = null) { })
            assertEquals(LockReport.Completed, engine.adopt(DaemonFindings(Mode.LIGHT, setOf(B), alone)))
            assertEquals(emptySet<String>(), rig.hidden)
        }

    @Test
    fun lostAccessLeavesTheRestInView() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.failures[A] = HideResult.Unknown
            rig.failures[B] = HideResult.NoAccess
            val failed = mapOf(A to HideResult.Unknown, B to HideResult.NoAccess)
            assertEquals(LockReport.Partial(failed), engine.lock(LockReason.COMBO))
            rig.failures.clear()
            rig.hidden += A
            assertEquals(LockReport.Completed, engine.adopt(DaemonFindings(Mode.LIGHT, setOf(A), alone = null)))
            assertEquals(setOf(A), rig.hidden)
            assertEquals(LockState.LOCKED, status.state)
            assertEquals(setOf(A, B), status.held)
        }

    @Test
    fun unsavedUnlockWithoutAccessSaysSo() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            rig.hasAccess = false
            rig.diskWorks = false
            var answers = 0
            val request = Request(ID, turn = null) { answers++ }
            assertEquals(LockReport.Pending(saved = false), engine.unlock(UnlockReason.COMBO, request))
            assertEquals(0, answers)
            rig.hasAccess = true
            assertEquals(LockReport.Completed, engine.adopt(DaemonFindings(Mode.LIGHT, emptySet(), alone = null)))
            assertEquals(emptySet<String>(), rig.hidden)
            assertEquals(1, answers)
        }

    @Test
    fun unsavedRepeatWithTheOriginalTurnWaitsForRecovery() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            engine.lock(LockReason.BUTTON)
            rig.diskWorks = false
            rig.hasAccess = false
            var answers = 0
            val request = Request(ID, status.turn) { answers++ }
            repeat(2) {
                assertEquals(LockReport.Pending(saved = false), engine.unlock(UnlockReason.COMBO, request))
                assertEquals(0, answers)
            }
            assertEquals(LockReport.Pending(saved = false), engine.adopt(DaemonFindings(Mode.LIGHT, setOf(A), null)))
            rig.restart()
            assertEquals(LockState.LOCKED, status.state)
            rig.hasAccess = true
            rig.diskWorks = true
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.COMBO, request))
            assertEquals(1, answers)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun repeatedAloneWaitsUntilTheReturnIsSaved() =
        runBlocking<Unit> {
            rig.hidden += A
            rig.diskWorks = false
            rig.hasAccess = false
            var answers = 0
            val alone = AloneUnlock(UnlockReason.BOOT_KEY, Request(ID, turn = null) { answers++ })
            val findings = DaemonFindings(Mode.LIGHT, setOf(A), alone)
            repeat(2) {
                val result = engine.adopt(findings)
                assertEquals(0, answers)
                assertEquals(LockReport.Pending(saved = false), result)
            }
            rig.diskWorks = true
            assertEquals(LockReport.Pending(saved = true), engine.adopt(findings))
            assertEquals(1, answers)
            rig.restart()
            assertTrue(status.paused)
            rig.hasAccess = true
            start(held = setOf(A), alone = alone)
            assertEquals(2, answers)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun aPartialReturnOnAFullDiskIsNotAnAnswer() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            engine.lock(LockReason.BUTTON)
            rig.diskWorks = false
            rig.failures[B] = HideResult.Unknown
            var answers = 0
            val request = Request(ID, status.turn) { answers++ }
            val partial = LockReport.Partial(mapOf(B to HideResult.Unknown))
            assertEquals(partial, engine.unlock(UnlockReason.COMBO, request))
            assertEquals(setOf(B), rig.hidden)
            assertEquals(0, answers)
            rig.failures.clear()
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.COMBO, request))
            assertEquals(1, answers)
            assertTrue(rig.hidden.isEmpty())
        }

    @Test
    fun aPreviousDaemonKeepsItsOwnDebtAcrossRestart() =
        runBlocking<Unit> {
            rig.hidden += A
            engine.adopt(DaemonFindings(Mode.ROOT, setOf(A), null))
            rig.restart()
            assertEquals(mapOf(Mode.ROOT to setOf(A)), status.heldByMode)
            engine.adopt(DaemonFindings(Mode.LIGHT, setOf(A), null))
            assertEquals(LockReport.Refused(Refusal.NO_ACCESS), engine.lock(LockReason.COMBO))
            assertEquals(LockReport.Pending(saved = true), engine.unlock(UnlockReason.BUTTON))
            assertEquals(mapOf(Mode.ROOT to setOf(A)), status.heldByMode)
            rig.restart()
            val old = DaemonFindings(Mode.ROOT, emptySet(), null)
            assertEquals(LockReport.Completed, engine.adopt(old))
            assertFalse(status.mustReturn)
        }

    @Test
    fun computerAloneWhileUnlockedUsesTheCurrentListOnce() =
        runBlocking<Unit> {
            rig.apps = setOf(B)
            rig.hidden += setOf(A, B)
            var answers = 0
            val alone = AloneUnlock(UnlockReason.COMPUTER, Request(ID, turn = null) { answers++ })
            val findings = DaemonFindings(Mode.LIGHT, emptySet(), alone)
            assertEquals(LockReport.Completed, engine.adopt(findings))
            assertTrue(status.paused)
            assertEquals(setOf(A), rig.hidden)
            engine.setPaused(false)
            rig.hidden += B
            rig.restart()
            engine.adopt(findings)
            assertEquals(2, answers)
            assertFalse(status.paused)
            assertEquals(setOf(A, B), rig.hidden)
        }

    @Test
    fun stayingWithoutLeavingAndForcingAModeChangeAreRefused() =
        runBlocking<Unit> {
            assertFalse(engine.stay())
            engine.leave(Leaving.MODE_CHANGE)
            assertFalse(engine.giveUpRights(true) { error("Only reset may force") })
        }

    @Test
    fun repeatLockNeedsDistinctCombosAndTheOptionEnabled() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            rig.configure(hideSelf = false)
            assertEquals(LockReport.Completed, engine.lock(LockReason.BUTTON))
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.COMBO))
            engine.unlock(UnlockReason.BUTTON)
            rig.configure(sameCombos = true)
            assertEquals(LockReport.Completed, engine.lock(LockReason.BUTTON))
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.COMBO))
        }

    @Test
    fun unknownPresenceNeverAuthorizesAChange() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.unknownPresence(A)
            assertEquals(LockReport.Partial(mapOf(A to HideResult.Unknown)), engine.lock(LockReason.BUTTON))
            assertEquals(setOf(B), rig.hidden)
            assertEquals(setOf(B), status.held)
        }

    @Test
    fun theLimitIncludesDebtsOutsideTheCurrentList() =
        runBlocking<Unit> {
            rig.apps = setOf(B)
            val debts = (1..1000).map { "old.app$it" }.toSet()
            rig.hidden += debts
            rig.restart(LockStatus(state = LockState.LOCKED, heldByMode = mapOf(Mode.LIGHT to debts)))
            start()
            assertEquals(LockReport.Refused(Refusal.TOO_MANY), engine.lock(LockReason.COMBO))
            assertEquals(debts, rig.hidden)
            assertEquals(debts, status.held)
        }

    @Test
    fun failedExtrasAndTimedOutPreparationDoNotStrandApps() =
        runBlocking<Unit> {
            val calls = mutableListOf<Set<String>>()
            rig.apps = setOf(A, B)
            rig.extras +=
                object : LockExtra {
                    override suspend fun prepare(hiding: Set<String>) {
                        calls += hiding
                        awaitCancellation()
                    }

                    override suspend fun onLock() = error("Unavailable")

                    override suspend fun onUnlock(returned: Set<String>) {
                        calls += returned
                        error("Unavailable")
                    }
                }
            assertEquals(LockReport.Completed, engine.lock(LockReason.BUTTON))
            rig.failures[B] = HideResult.Unknown
            engine.unlock(UnlockReason.BUTTON)
            engine.unlock(UnlockReason.BUTTON)
            assertEquals(listOf(setOf(A, B), setOf(A)), calls)
            assertEquals(setOf(B), status.held)
            rig.failures.clear()
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertEquals(setOf(B), calls.last())
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
        const val OTHER = "app.other"
        val ID = RequestId("00000000000000d1", 1)
    }
}
