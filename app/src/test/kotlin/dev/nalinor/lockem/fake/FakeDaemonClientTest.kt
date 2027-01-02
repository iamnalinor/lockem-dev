package dev.nalinor.lockem.fake

import dev.nalinor.lockem.adb.AdbResult
import dev.nalinor.lockem.contract.DaemonClientContract
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.DaemonEvent
import dev.nalinor.lockem.daemon.ShellLost
import dev.nalinor.lockem.daemon.StopResult
import dev.nalinor.lockem.daemon.TriggerAction
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FakeDaemonClientTest : DaemonClientContract() {
    override val rig = FakeDaemonClient()
    private val client = FakeDaemonClient()
    private val session get() = (client.connection.value as DaemonConnection.Ready).session

    @Test
    fun nothingWorksWithoutASession() =
        runBlocking {
            assertEquals(HideResult.NoAccess, client.hide(A))
            assertEquals(HideResult.NoAccess, client.show(Mode.LIGHT, A))
            assertEquals(StopResult.NoAnswer, client.stop(force = true))
            client.arm(session = 1, turn = 1, ComboTarget.LOCK)
            assertNull(client.trigger(TriggerAction.LOCK))
        }

    @Test
    fun stopKeepsTheDaemonWhileAnAppIsHidden() =
        runBlocking {
            client.connect()
            client.arm(session, turn = 1, ComboTarget.LOCK)
            client.hide(A)
            client.failures[A] = HideResult.Failed(null)
            assertEquals(StopResult.HoldsApps(Mode.LIGHT, setOf(A)), client.stop(force = false))
            assertInstanceOf(DaemonConnection.Ready::class.java, client.connection.value)
            assertEquals(StopResult.Stopped, client.stop(force = true))
            assertEquals(DaemonConnection.Off(), client.connection.value)
        }

    @Test
    fun uncertainResultsStayWithTheDaemon() =
        runBlocking {
            client.connect()
            client.arm(session, turn = 1, ComboTarget.LOCK)
            client.failures[A] = HideResult.Unknown
            client.hide(A)
            client.show(Mode.LIGHT, A)
            assertEquals(setOf(A), client.held)
            client.failures.clear()
            client.show(Mode.LIGHT, A)
            assertEquals(emptySet<String>(), client.held)
        }

    @Test
    fun daemonOfAnotherVersionOnlyReturns() =
        runBlocking {
            client.connect(DaemonAbility.RETURN_ONLY)
            assertEquals(HideResult.NoAccess, client.hide(A))
            assertEquals(HideResult.Done, client.show(Mode.LIGHT, A))
        }

    @Test
    fun newDaemonWithoutAListGetsItFromTheApp() =
        runBlocking {
            client.connect()
            client.arm(session, turn = 1, ComboTarget.LOCK)
            client.hide(A)
            client.replaceDaemon("00000000000000d2", losesList = true)
            client.connect()
            assertEquals(emptySet<String>(), client.held)
            client.keep(session, setOf(A))
            assertEquals(setOf(A), client.held)
        }

    @Test
    fun eventsWaitForTheCollectorAndATriggerDisarms() =
        runBlocking {
            client.connect()
            client.arm(session, turn = 7, ComboTarget.BOTH)
            val trigger = checkNotNull(client.trigger(TriggerAction.UNLOCK))
            assertNull(client.trigger(TriggerAction.LOCK))
            client.repeat(trigger)
            assertEquals(listOf(trigger, trigger), client.events.take(2).toList())
            assertEquals(7L, trigger.turn)
            client.arm(session, turn = 8, ComboTarget.LOCK)
            assertNotNull(client.trigger(TriggerAction.LOCK))
            client.acknowledge(trigger.id)
            assertEquals(listOf(trigger.id), client.acknowledged)
        }

    @Test
    fun anEventKeepsTheModeOfItsSession() =
        runBlocking {
            client.connect(hasKeys = true, mode = Mode.ROOT)
            client.arm(session, turn = 1, ComboTarget.UNLOCK)
            client.trigger(TriggerAction.UNLOCK)
            client.connect(hasKeys = true, mode = Mode.LIGHT)
            val trigger = client.events.first() as DaemonEvent.Trigger
            assertEquals(Mode.ROOT, trigger.mode)
        }

    @Test
    fun lostConnectionIsAResultAndNotAnException() =
        runBlocking<Unit> {
            val link = FakeAdbLink()
            val lost = AdbResult.Failure(AccessProblem.CONNECTION_LOST)
            assertEquals(lost, link.connected { throw ShellLost() })
        }

    private companion object {
        const val A = "app.a"
    }
}
