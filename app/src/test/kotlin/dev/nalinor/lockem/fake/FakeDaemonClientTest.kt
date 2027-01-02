package dev.nalinor.lockem.fake

import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.StopResult
import dev.nalinor.lockem.daemon.TriggerAction
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FakeDaemonClientTest {
    private val client = FakeDaemonClient()

    @Test
    fun nothingWorksWithoutASession() =
        runBlocking {
            assertEquals(HideResult.NoAccess, client.hide(A))
            assertEquals(HideResult.NoAccess, client.show(A))
            assertEquals(StopResult.NO_ANSWER, client.stop(force = true))
            client.arm(1, ComboTarget.LOCK)
            assertNull(client.trigger(TriggerAction.LOCK))
        }

    @Test
    fun stopKeepsTheDaemonWhileAnAppIsHidden() =
        runBlocking {
            client.connect()
            client.hide(A)
            client.failures[A] = HideResult.Failed(null)
            assertEquals(StopResult.HOLDS_APPS, client.stop(force = false))
            assertInstanceOf(DaemonConnection.Ready::class.java, client.connection.value)
            assertEquals(StopResult.STOPPED, client.stop(force = true))
            assertEquals(DaemonConnection.Off(), client.connection.value)
        }

    @Test
    fun uncertainResultsStayWithTheDaemon() =
        runBlocking {
            client.connect()
            client.failures[A] = HideResult.Unknown
            client.hide(A)
            client.show(A)
            assertEquals(setOf(A), client.held)
            client.failures.clear()
            client.show(A)
            assertEquals(emptySet<String>(), client.held)
        }

    @Test
    fun daemonOfAnotherVersionOnlyReturns() =
        runBlocking {
            client.connect(DaemonAbility.RETURN_ONLY)
            assertEquals(HideResult.NoAccess, client.hide(A))
            assertEquals(HideResult.Done, client.show(A))
        }

    @Test
    fun newDaemonGetsTheListFromTheApp() =
        runBlocking {
            client.connect()
            client.hide(A)
            client.replaceDaemon("00000000000000d2")
            client.connect()
            assertEquals(emptySet<String>(), client.held)
            client.keep(setOf(A))
            assertEquals(setOf(A), client.held)
        }

    @Test
    fun eventsWaitForTheCollectorAndATriggerDisarms() =
        runBlocking {
            client.connect()
            client.arm(7, ComboTarget.BOTH)
            val trigger = checkNotNull(client.trigger(TriggerAction.UNLOCK))
            assertNull(client.trigger(TriggerAction.LOCK))
            client.repeat(trigger)
            assertEquals(listOf(trigger, trigger), client.events.take(2).toList())
            assertEquals(7L, trigger.turn)
            client.arm(8, ComboTarget.LOCK)
            assertNotNull(client.trigger(TriggerAction.LOCK))
            client.acknowledge(trigger.id)
            assertEquals(listOf(trigger.id), client.acknowledged)
        }

    private companion object {
        const val A = "app.a"
    }
}
