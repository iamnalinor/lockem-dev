package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption

class RecoveryTest : LogOwner {
    @TempDir
    override lateinit var files: File

    private val rig by lazy { FileRig(files) }
    private val engine get() = rig.engine
    private val status get() = engine.status.value
    private val greeting = DaemonFindings(Mode.LIGHT, emptySet(), null)

    @Test
    fun disconnectBetweenCommandsStopsTheSecondEvenIfAnotherSessionAppears() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.phone.afterMove = { _, _ ->
                rig.daemon.disconnect()
                rig.daemon.connect()
            }
            val result = engine.lock(LockReason.BUTTON)
            assertEquals(LockReport.Partial(mapOf(B to HideResult.NoAccess)), result)
            assertEquals(listOf(A), rig.phone.commands)
            assertEquals(setOf(A, B), status.held)
            rig.restart()
            engine.resumeInterrupted()
            engine.adopt(greeting)
            assertEquals(setOf(A), rig.hidden)
            assertEquals(result, engine.status.value.unread)
        }

    @Test
    fun roleChangesAfterTheListWasChecked() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B)
            rig.phone.afterMove = { _, _ -> rig.protection[B] = Protection.BY_ROLE }
            val skipped = HideResult.Skipped(Protection.BY_ROLE)
            assertEquals(LockReport.Partial(mapOf(B to skipped)), engine.lock(LockReason.BUTTON))
            assertEquals(listOf(A), rig.phone.commands)
            assertEquals(setOf(A, B), rig.apps)
        }

    @Test
    fun lossAfterEitherCommandNeverHidesAnotherAppAndAlwaysResumesShowing() =
        runBlocking<Unit> {
            for (stop in listOf(A, B)) {
                rig.apps = setOf(A, B)
                dieAfter(stop) { engine.lock(LockReason.BUTTON) }
                assertEquals(if (stop == A) setOf(A) else setOf(A, B), rig.hidden)
                assertEquals(LockReport.Interrupted, engine.status.value.unread)
                dieAfter(stop) { engine.unlock(UnlockReason.BUTTON) }
                assertTrue(rig.hidden.isEmpty())
                assertFalse(status.mustReturn)
                assertEquals(LockReport.Interrupted, engine.status.value.unread)
                assertTrue(engine.dismissReport(LockReport.Interrupted))
                rig.restart()
                assertNull(engine.status.value.unread)
                engine.adopt(greeting)
            }
        }

    private suspend fun dieAfter(
        stop: String,
        action: suspend () -> Unit,
    ) {
        rig.phone.afterMove = { name, _ -> if (name == stop) throw ProcessDeath() }
        try {
            action()
            error("Command was not sent")
        } catch (_: ProcessDeath) {
            rig.phone.afterMove = null
            rig.restart()
        }
        engine.resumeInterrupted()
        engine.adopt(greeting)
    }

    @Test
    fun uninstallUpdateAndReinstallDoNotBlockTheOtherReturns() =
        runBlocking<Unit> {
            rig.apps = setOf(A, B, C)
            engine.lock(LockReason.BUTTON)
            rig.phone.apps.remove(A)
            rig.phone.apps[B] = Presence.HIDDEN
            rig.phone.apps[C] = Presence.VISIBLE
            rig.restart()
            engine.resumeInterrupted()
            engine.adopt(greeting)
            assertEquals(setOf(B), rig.hidden)
            assertEquals(LockReport.Completed, engine.unlock(UnlockReason.BUTTON))
            assertTrue(rig.hidden.isEmpty())
            assertEquals(setOf(B, C), rig.apps)
        }

    @Test
    fun visibleLauncherAfterFinalWriteChangesTurnAndPreservesDetailsUntilShown() =
        runBlocking<Unit> {
            val partial = LockReport.Partial(mapOf(A to HideResult.Failed("denied\nby Android")))
            rig.hidden += B
            rig.restart(
                LockStatus(
                    state = LockState.LOCKED,
                    selfHidden = true,
                    heldByMode = mapOf(Mode.LIGHT to setOf(B)),
                    lastReport = partial,
                ),
            )
            engine.resumeInterrupted()
            engine.adopt(greeting)
            assertFalse(status.selfHidden)
            assertEquals(1L, status.turn)
            engine.unlock(UnlockReason.BUTTON)
            rig.restart()
            assertEquals(partial, engine.status.value.unread)
        }

    @Test
    fun releaseDoesNotAuthorizeChangingModesTwiceOrStayingWithoutNewAccess() =
        runBlocking<Unit> {
            val store = engine.store
            engine.leave(Leaving.MODE_CHANGE)
            assertTrue(engine.giveUpRights(false) { true })
            assertEquals(SettingsUpdate.SAVED, store.update { it.copy(mode = Mode.ROOT) })
            assertEquals(SettingsUpdate.MUST_LEAVE_FIRST, store.update { it.copy(mode = Mode.FULL) })
            assertFalse(engine.stay())
            rig.daemon.connect(DaemonAbility.RETURN_ONLY, hasKeys = true, mode = Mode.ROOT)
            assertFalse(engine.stay())
            rig.daemon.connect(hasKeys = true, mode = Mode.ROOT)
            assertTrue(engine.stay())
        }

    @Test
    fun anotherInstanceWaitsForTheFileLockAndRereadsBeforeRemoving() =
        runBlocking<Unit> {
            rig.apps = setOf(A)
            val second = rig.open()
            val request =
                Request(RequestId("00000000000000d1", 1), null) {
                    FileChannel.open(files.resolve("operation").toPath(), StandardOpenOption.WRITE).use {
                        try {
                            it.tryLock()?.release()
                            error("Operation file was not locked")
                        } catch (_: OverlappingFileLockException) {
                            // The JVM has already locked this inode.
                        }
                    }
                }
            val lock = async { engine.lock(LockReason.BUTTON, request) }
            val remove = async { second.store.update { it.copy(apps = emptyList()) } }
            assertEquals(LockReport.Completed, lock.await())
            assertEquals(SettingsUpdate.MUST_RETURN_FIRST, remove.await())
        }

    private class ProcessDeath : Error()

    private companion object {
        const val A = "app.a"
        const val B = "app.b"
        const val C = "app.c"
    }
}
