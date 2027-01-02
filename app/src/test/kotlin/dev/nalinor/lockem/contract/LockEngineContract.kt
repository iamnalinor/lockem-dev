package dev.nalinor.lockem.contract

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.core.AloneUnlock
import dev.nalinor.lockem.core.DaemonFindings
import dev.nalinor.lockem.core.Leaving
import dev.nalinor.lockem.core.LockEngine
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LockStatus
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.Request
import dev.nalinor.lockem.core.RequestId
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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

    /** What is hidden on the phone now, whoever hid it. */
    val hidden: MutableSet<String>

    /** Apps that answer a command with something else than [HideResult.Done], and do not change. */
    val failures: MutableMap<String, HideResult>
    val protection: MutableMap<String, Protection>
    var hasAccess: Boolean
    var diskWorks: Boolean

    /** The process died and started again with [onDisk], or with what the engine itself saved. */
    fun restart(onDisk: LockStatus? = null)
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
        return engine.adopt(DaemonFindings(held, alone))
    }

    @Test
    fun unfinishedReturnOnAFullDiskIsNotUndoneByARestart() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += setOf(A, B)
            rig.restart(LockStatus(state = LockState.LOCKING, held = setOf(A, B)))
            rig.diskWorks = false
            rig.failures[B] = HideResult.Failed(null)
            engine.unlock(UnlockReason.COMBO)
            assertEquals(setOf(B), rig.hidden)
            rig.restart()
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
            rig.restart(LockStatus(state = LockState.LOCKING, held = setOf(A, B)))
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
            rig.restart(LockStatus(state = LockState.LOCKING, held = setOf(A, B)))
            start()
            assertEquals(LockState.UNLOCKED, status.state)
            assertEquals(LockReport.Interrupted, status.lastReport)
            assertEquals(emptySet<String>(), status.held)
        }

    @Test
    fun returnByADaemonThatDiedIsNotUndone() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += B
            rig.restart(LockStatus(state = LockState.LOCKING, held = setOf(A, B)))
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
            assertTrue(engine.stay())
            assertEquals(LockReport.Completed, engine.lock(LockReason.BUTTON))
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
    fun appDisabledByThePersonComesBackOnlyOnRequest() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.hidden += A
            rig.restart(LockStatus(strays = setOf(A)))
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
    fun aloneIsFinishedEvenWhenItsTriggerWasAnswered() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            engine.lock(LockReason.COMBO)
            val late = Request(ID, turn = 0) { }
            assertEquals(LockReport.Refused(Refusal.STALE), engine.unlock(UnlockReason.COMBO, late))
            rig.hidden -= A
            val alone = AloneUnlock(UnlockReason.COMBO, Request(ID.copy(sequence = 2), turn = null) { })
            assertEquals(LockReport.Completed, engine.adopt(DaemonFindings(setOf(B), alone)))
            assertEquals(emptySet<String>(), rig.hidden)
        }

    @Test
    fun lostAccessLeavesTheRestInView() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.failures[A] = HideResult.Unknown
            rig.failures[B] = HideResult.NoAccess
            engine.lock(LockReason.COMBO)
            rig.failures.clear()
            rig.hidden += A
            assertEquals(LockReport.Completed, engine.adopt(DaemonFindings(setOf(A), alone = null)))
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
            assertEquals(LockReport.Completed, engine.adopt(DaemonFindings(emptySet(), alone = null)))
            assertEquals(emptySet<String>(), rig.hidden)
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
        const val OTHER = "app.other"
        val ID = RequestId("00000000000000d1", 1)
    }
}
