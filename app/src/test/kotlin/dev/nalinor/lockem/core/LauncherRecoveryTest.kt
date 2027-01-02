package dev.nalinor.lockem.core

import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LauncherRecoveryTest : LogOwner {
    @TempDir
    override lateinit var files: File

    private val rig by lazy { FileRig(files) }
    private val engine get() = rig.engine

    @Test
    fun deathAfterTheFinalWriteKeepsTheLauncherVisibleAndReportsInterruption() =
        runBlocking<Unit> {
            rig.hidden += APP
            rig.restart(locked.copy(lastReport = LockReport.Completed))
            assertEquals(LockReport.Interrupted, engine.resumeInterrupted())
            assertFalse(engine.now.selfHidden)
            assertEquals(1L, engine.now.turn)
            assertEquals(setOf(APP), engine.now.held)
            assertTrue(rig.phone.commands.isEmpty())
            rig.restart()
            engine.resumeInterrupted()
            assertEquals(1L, engine.now.turn)
            assertEquals(LockReport.Interrupted, engine.now.unread)
        }

    @Test
    fun launcherComesBackAfterTheDurableAnswerAndBeforeAnyOtherApp() =
        runBlocking<Unit> {
            rig.hidden += APP
            rig.catalog.visible = false
            rig.restart(locked)
            var answered = false
            val request =
                Request(RequestId("00000000000000d1", 1), null) {
                    assertFalse(rig.catalog.visible)
                    val state = files.resolve("lock").readLines()
                    assertTrue("state UNLOCKING" in state)
                    assertTrue("answered 00000000000000d1 1" in state)
                    answered = true
                }
            rig.phone.afterMove = { name, presence ->
                assertTrue(answered)
                assertTrue(rig.catalog.visible)
                assertEquals(APP, name)
                assertEquals(Presence.VISIBLE, presence)
            }
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON, request))
            assertTrue(rig.hidden.isEmpty())
            assertFalse(engine.now.mustReturn)
        }

    @Test
    fun failedLauncherReturnDoesNotOverwriteAnUnreadLockFailureOnRestart() =
        runBlocking<Unit> {
            val original = LockReport.Partial(mapOf("app.b" to HideResult.NoAccess))
            rig.hidden += APP
            rig.catalog.visible = false
            rig.catalog.restoreFails = true
            rig.restart(locked.copy(unread = original))
            val failure = LockReport.Partial(mapOf("app.lockem" to HideResult.Unknown))
            assertEquals(failure, engine.unlock(UnlockReason.BUTTON))
            assertTrue(rig.hidden.isEmpty())
            assertTrue(engine.now.mustReturn)
            rig.catalog.visible = true
            rig.catalog.restoreFails = false
            rig.restart()
            engine.resumeInterrupted()
            engine.adopt(DaemonFindings(Mode.LIGHT, emptySet(), null))
            assertEquals(original, engine.now.unread)
            assertFalse(engine.now.mustReturn)
        }

    @Test
    fun earlierSuccessCannotMaskAFailedLauncherCheckDuringReconciliation() =
        runBlocking<Unit> {
            rig.restart(locked.copy(selfHidden = false, lastReport = LockReport.Completed))
            rig.catalog.restoreFails = true
            val failure = LockReport.Partial(mapOf("app.lockem" to HideResult.Unknown))
            assertEquals(failure, engine.adopt(DaemonFindings(Mode.LIGHT, emptySet(), null)))
            rig.restart()
            assertEquals(failure, engine.now.lastReport)
            assertEquals(LockState.LOCKED, engine.now.state)
            rig.catalog.restoreFails = false
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertFalse(engine.now.mustReturn)
        }

    private companion object {
        const val APP = "app.a"
        val locked =
            LockStatus(
                state = LockState.LOCKED,
                heldByMode = mapOf(Mode.LIGHT to setOf(APP)),
                selfHidden = true,
            )
    }
}
