package dev.nalinor.lockem.fake

import dev.nalinor.lockem.contract.LockEngineContract
import dev.nalinor.lockem.core.AloneUnlock
import dev.nalinor.lockem.core.DaemonFindings
import dev.nalinor.lockem.core.Leaving
import dev.nalinor.lockem.core.LockReason
import dev.nalinor.lockem.core.LockReport
import dev.nalinor.lockem.core.LockState
import dev.nalinor.lockem.core.LockStatus
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.Refusal
import dev.nalinor.lockem.core.Request
import dev.nalinor.lockem.core.RequestId
import dev.nalinor.lockem.core.Settings
import dev.nalinor.lockem.core.SettingsUpdate
import dev.nalinor.lockem.core.UnlockReason
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The screens are tested against this fake, so it must refuse what the real engine refuses. */
class FakeLockEngineTest : LockEngineContract() {
    override val rig = FakeLockEngine()
    private val engine = FakeLockEngine(apps = setOf(A, B))
    private val status get() = engine.status.value

    @Test
    fun buttonLeavesLockemInViewAndComboHidesIt() =
        runBlocking {
            assertEquals(LockReport.Completed, engine.lock(LockReason.BUTTON))
            assertEquals(LockState.LOCKED, status.state)
            assertFalse(status.selfHidden)
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.BUTTON))
            assertEquals(LockReport.Completed, engine.lock(LockReason.COMBO))
            assertTrue(status.selfHidden)
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.COMBO))
        }

    @Test
    fun lockingAgainKeepsAnAppThatDidNotComeBack() =
        runBlocking {
            engine.lock(LockReason.BUTTON)
            engine.failures[A] = HideResult.Failed(null)
            assertEquals(LockReport.Partial(mapOf(A to HideResult.Failed(null))), engine.unlock(UnlockReason.BUTTON))
            assertEquals(setOf(A), status.held)
            engine.apps = setOf(B)
            engine.lock(LockReason.COMBO)
            assertEquals(setOf(A, B), status.held)
            engine.failures.clear()
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.COMBO))
            assertEquals(emptySet<String>(), status.held)
        }

    @Test
    fun unknownResultIsNotUnlocked() =
        runBlocking {
            engine.failures[A] = HideResult.Unknown
            engine.lock(LockReason.BUTTON)
            engine.unlock(UnlockReason.BUTTON)
            assertEquals(LockState.LOCKED, status.state)
            assertEquals(setOf(A), status.held)
            assertTrue(status.mustReturn)
        }

    @Test
    fun uninstalledAppDoesNotBlockUnlocking() =
        runBlocking {
            engine.lock(LockReason.BUTTON)
            engine.failures[A] = HideResult.Gone
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertFalse(status.mustReturn)
        }

    @Test
    fun daemonThatActedAloneWinsOverInterruptedLocking() =
        runBlocking {
            engine.status.value = LockStatus(state = LockState.LOCKING, heldByMode = mapOf(Mode.LIGHT to setOf(A)))
            assertEquals(LockReport.Interrupted, engine.resumeInterrupted())
            assertEquals(LockState.LOCKED, status.state)
            var answers = 0
            val alone = AloneUnlock(UnlockReason.BOOT_KEY, Request(ID, turn = null) { answers++ })
            engine.adopt(DaemonFindings(Mode.LIGHT, held = setOf(B), alone = alone))
            assertEquals(LockState.UNLOCKED, status.state)
            assertTrue(status.paused)
            assertEquals(1, answers)
            engine.adopt(DaemonFindings(Mode.LIGHT, held = emptySet(), alone = alone))
            assertEquals(2, answers)
        }

    @Test
    fun appsKnownOnlyToTheDaemonBecomeHeld() =
        runBlocking {
            engine.hidden += C
            engine.adopt(DaemonFindings(Mode.LIGHT, held = setOf(C), alone = null))
            assertEquals(LockState.LOCKED, status.state)
            assertEquals(setOf(C), status.held)
        }

    @Test
    fun unlockWithoutAccessWaitsForTheDaemon() =
        runBlocking {
            engine.lock(LockReason.COMBO)
            engine.hasAccess = false
            assertEquals(LockReport.Pending(saved = true), engine.unlock(UnlockReason.COMBO))
            assertTrue(status.waitingForAccess)
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.COMBO))
            engine.hasAccess = true
            assertEquals(LockReport.Completed, engine.adopt(DaemonFindings(Mode.LIGHT, setOf(A, B), null)))
            assertEquals(LockState.UNLOCKED, status.state)
            assertFalse(status.waitingForAccess)
        }

    @Test
    fun everyRequestIsAnsweredAndActsOnce() =
        runBlocking {
            var answers = 0
            val turn = status.turn
            val request = Request(ID, turn) { answers++ }
            engine.lock(LockReason.COMBO, request)
            engine.unlock(UnlockReason.BUTTON)
            assertEquals(LockReport.Refused(Refusal.NOT_NOW), engine.lock(LockReason.COMBO, request))
            assertEquals(LockState.UNLOCKED, status.state)
            val late = Request(ID.copy(sequence = 2), turn) { answers++ }
            assertEquals(LockReport.Refused(Refusal.STALE), engine.lock(LockReason.COMBO, late))
            engine.setPaused(true)
            val paused = Request(ID.copy(sequence = 3), status.turn) { answers++ }
            assertEquals(LockReport.Refused(Refusal.PAUSED), engine.lock(LockReason.COMBO, paused))
            assertEquals(4, answers)
        }

    @Test
    fun trialHidesOneAppAndStaysUntilItIsBack() =
        runBlocking {
            engine.startTrial(C)
            assertEquals(LockState.UNLOCKED, status.state)
            engine.lock(LockReason.COMBO)
            assertEquals(setOf(C), status.held)
            assertFalse(status.selfHidden)
            engine.failures[C] = HideResult.Failed(null)
            engine.endTrial()
            assertEquals(C, status.trial)
            assertEquals(LockState.LOCKED, status.state)
            engine.failures.clear()
            assertEquals(LockReport.Completed, engine.resumeInterrupted())
            assertNull(status.trial)
            assertFalse(status.mustReturn)
        }

    @Test
    fun trialEndedWithoutAccessEndsWhenTheDaemonIsBack() =
        runBlocking {
            engine.startTrial(C)
            engine.lock(LockReason.COMBO)
            engine.hasAccess = false
            assertEquals(LockReport.Pending(saved = true), engine.endTrial())
            assertEquals(C, status.trial)
            engine.hasAccess = true
            engine.adopt(DaemonFindings(Mode.LIGHT, held = setOf(C), alone = null))
            assertNull(status.trial)
        }

    @Test
    fun listAndModeAreFrozenUntilEverythingIsBack() =
        runBlocking {
            val store = FakeSettingsStore(Settings(mode = Mode.LIGHT, apps = listOf(A, B))) { status }
            engine.apps = emptySet()
            engine.lock(LockReason.BUTTON)
            assertEquals(emptySet<String>(), status.held)
            assertEquals(SettingsUpdate.MUST_RETURN_FIRST, store.update { it.copy(apps = listOf(A)) })
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, store.update { it.copy(mode = Mode.FULL) })
            assertEquals(SettingsUpdate.SAVED, store.update { it.copy(apps = it.apps + C) })
            assertEquals(SettingsUpdate.SAVED, store.forgetGone(A))
            assertEquals(listOf(B, C), store.settings.value.apps)
            engine.unlock(UnlockReason.BUTTON)
            assertEquals(SettingsUpdate.SAVED, store.update { it.copy(apps = listOf(C)) })
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, store.update { it.copy(mode = Mode.FULL) })
            engine.leave(Leaving.MODE_CHANGE)
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, store.update { it.copy(mode = Mode.FULL) })
            assertTrue(engine.giveUpRights(force = false) { true })
            assertEquals(SettingsUpdate.SAVED, store.update { it.copy(mode = Mode.FULL) })
            assertFalse(engine.stay())
            engine.mode = Mode.FULL
            engine.hasAccess = false
            assertFalse(engine.stay())
            engine.hasAccess = true
            assertTrue(engine.stay())
        }

    @Test
    fun damageFreezesTheListAndAnExitFreezesALostMode() =
        runBlocking {
            val store = FakeSettingsStore(Settings(apps = listOf(A, B))) { status }
            engine.status.value = LockStatus(damaged = true)
            assertEquals(SettingsUpdate.MUST_RETURN_FIRST, store.update { it.copy(apps = listOf(A)) })
            engine.status.value = LockStatus(leaving = Leaving.MODE_CHANGE)
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, store.update { it.copy(mode = Mode.ROOT) })
            engine.status.value = LockStatus()
            assertEquals(SettingsUpdate.SAVED, store.update { it.copy(mode = Mode.ROOT) })
        }

    @Test
    fun namesStayOutOfDefaultTexts() =
        runBlocking {
            engine.failures[A] = HideResult.Failed(A)
            val report = engine.lock(LockReason.BUTTON)
            assertFalse("$report $status ${HideResult.Failed(A)} ${Settings(apps = listOf(A))}".contains(A))
        }

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
        const val C = "app.c"
        val ID = RequestId("00000000000000d1", 1)
    }
}
