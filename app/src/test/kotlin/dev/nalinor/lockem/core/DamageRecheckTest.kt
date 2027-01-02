package dev.nalinor.lockem.core

import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DamageRecheckTest : LogOwner {
    @TempDir
    override lateinit var files: File

    @Test
    fun fullButtonRescansUntilAllAnswersAreKnown() =
        runBlocking<Unit> {
            val rig = FileRig(files, Mode.FULL)
            rig.owner = true
            rig.phone.apps["app.a"] = Presence.UNKNOWN
            rig.restart(LockStatus(damaged = true))
            rig.engine.resumeInterrupted()
            assertTrue(rig.engine.now.damaged)
            rig.hidden += "app.b"
            rig.engine.unlock(UnlockReason.BUTTON)
            assertTrue(rig.hidden.isEmpty())
            assertTrue(rig.engine.now.damaged)
            rig.phone.apps["app.a"] = Presence.VISIBLE
            assertEquals(LockReport.Completed, rig.engine.unlock(UnlockReason.BUTTON))
            assertFalse(rig.engine.now.damaged)
            rig.restart()
            assertFalse(rig.engine.now.damaged)
        }

    @Test
    fun aReturnOnlyGreetingCannotResolveDamage() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.restart(LockStatus(damaged = true))
            rig.daemon.connect(DaemonAbility.RETURN_ONLY)
            rig.engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
            rig.engine.unlock(UnlockReason.BUTTON)
            assertTrue(rig.engine.now.damaged)
            rig.daemon.connect()
            rig.engine.connected(rig.daemon.connection.value as DaemonConnection.Ready)
            assertFalse(rig.engine.now.damaged)
        }

    @Test
    fun aGreetingBeforeTheDamageCannotClearIt() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            val greeting = DaemonFindings(Mode.LIGHT, emptySet(), null)
            rig.engine.adopt(greeting)
            files.resolve("lock").writeText("broken")
            val result = rig.engine.unlock(UnlockReason.BUTTON)
            assertFalse(result is LockReport.Refused)
            assertTrue(rig.engine.now.damaged)
            rig.engine.adopt(greeting)
            assertFalse(rig.engine.now.damaged)
        }

    @Test
    fun aLostModeCannotAuthorizeOrdinaryReleaseAfterDamage() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.loseSettings()
            rig.restart(LockStatus(damaged = true))
            rig.engine.adopt(DaemonFindings(Mode.LIGHT, emptySet(), null))
            rig.engine.leave(Leaving.RESET)
            assertFalse(rig.engine.giveUpRights(false) { error("No verified mode") })
            assertTrue(rig.engine.giveUpRights(true) { true })
        }
}
