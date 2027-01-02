package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.LogEvent
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** A daemon that is broken, of another version or of another mode, line by line. */
class HostileDaemonTest {
    private val under = ClientUnderTest()
    private val client get() = under.client
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())

    @AfterEach
    fun close() {
        under.close()
        server.close()
    }

    private inner class Peer(
        uid: Int = SHELL,
    ) {
        private val socket = Socket(InetAddress.getLoopbackAddress(), server.localPort)
        private val input = socket.getInputStream().bufferedReader()

        init {
            socket.soTimeout = WAIT_MS
            client.accept(uid, TestSocket(server.accept()))
        }

        fun say(vararg lines: String) = socket.getOutputStream().write(lines.joinToString("") { "$it\n" }.toByteArray())

        /** Null at the end of the session. */
        fun hear(): String? = input.readLine()
    }

    private fun greeted(vararg between: String): Peer =
        Peer().apply {
            say(HELLO, *between, "ready 0 1")
            assertEquals("hello 1 7", hear())
            under.waitFor { it is DaemonConnection.Ready }
        }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "result 1", "result 0 ok", "result 01 ok", "result 1 fine", "result  1 ok", "stay -1",
            "stay 1", "stay 2001",
            "trigger $ID 1 1 1 lock", "trigger $ID 0 1 1 lock combo", "trigger short 1 1 1 lock combo",
            "trigger $ID 1 1 1 hide combo", "key 1 113 1", "key 1 114 2", "keys yes", "held 1app", "held app app",
            "log 1 x started 0", "log 1 i started 1000000", "Key 1 114 1", "", "key 1 114\t1", "bye",
            "key 9223372036854775808 114 1",
        ],
    )
    fun brokenLineEndsTheSession(line: String) {
        val peer = greeted()
        peer.say(line)
        assertEquals("bye protocol", peer.hear())
        assertNull(peer.hear())
        under.waitFor { it is DaemonConnection.Off }
        assertTrue(LogEvent.DAEMON_BROKE_PROTOCOL in under.log.events)
    }

    @Test
    fun longLineEndsTheSession() {
        val peer = greeted()
        peer.say("future " + "x".repeat(LINE_LIMIT - "future ".length - 1))
        peer.say("x".repeat(LINE_LIMIT))
        assertEquals("bye protocol", peer.hear())
    }

    @Test
    fun unknownWordsAndEventsAreSkipped() {
        val peer = greeted()
        // An empty text should have been left out, but nobody is hurt.
        peer.say("future 1 2 3", "log 0 i future 5", "result 1 ok ", "keys 0")
        under.waitFor { it is DaemonConnection.Ready && !it.hasKeys }
        assertTrue(LogEvent.DAEMON_UNKNOWN_EVENT in under.log.events)
    }

    @Test
    fun nobodyIsInChargeBeforeTheWholeGreeting() {
        val peer = Peer()
        peer.say(HELLO, "held app.a")
        peer.say("result 1 ok", "future")
        assertEquals(DaemonConnection.Off(), client.connection.value)
        peer.say("ready 3 0")
        under.waitFor { it is DaemonConnection.Ready && it.held == setOf("app.a") && it.revision == 3L }
    }

    @Test
    fun shellCannotBeTheDaemonOfRoot() {
        under.mode = Mode.ROOT
        val peer = Peer()
        peer.say("hello 1 7 root app $ID", "held app.a", "ready 0 1")
        assertNull(peer.hear())
        assertEquals(DaemonConnection.Off(), client.connection.value)
        assertTrue(LogEvent.DAEMON_BROKE_PROTOCOL in under.log.events)
    }

    @Test
    fun newerDaemonOnlyReturns() =
        runBlocking {
            val peer = Peer()
            peer.say("hello 2 9 light app $ID", "ready 0 1")
            assertEquals("hello 1 7", peer.hear())
            val ready = under.waitFor { it is DaemonConnection.Ready } as DaemonConnection.Ready
            assertEquals(DaemonAbility.RETURN_ONLY, ready.ability)
            assertEquals("arm 0 none", peer.hear())
            client.arm(ready.session, turn = 1, ComboTarget.LOCK)
            client.arm(ready.session, turn = 1, ComboTarget.UNLOCK)
            client.setFeed(KeyFeed.WATCH)
            client.arm(ready.session, turn = 2, ComboTarget.NONE)
            assertEquals("arm 1 unlock", peer.hear())
            assertEquals("arm 2 none", peer.hear())
            assertEquals(HideResult.NoAccess, client.hide("app.a"))
        }

    @Test
    fun daemonOfFullGetsNoAppsAndNamesTheDebtsOfLight() =
        runBlocking {
            under.mode = Mode.FULL
            client.configure(DaemonConfig(5, null, null, true, AutoLock.NEVER, setOf("app.a")))
            val peer = Peer()
            peer.say("hello 1 7 full app $ID", "ready 0 1")
            assertEquals("hello 1 7", peer.hear())
            assertEquals("config 5 - - 1 never 0", peer.hear())
            val stopped = async(Dispatchers.Default) { client.stop(force = false) }
            assertEquals("bye reset", peer.hear())
            peer.say("held app.a", "stay 1")
            assertEquals(StopResult.HoldsApps(Mode.LIGHT, setOf("app.a")), stopped.await())
        }

    @Test
    fun onlyShellAndRootCanBeTheDaemon() {
        val peer = Peer(uid = 10_123)
        peer.say(HELLO, "ready 0 1")
        assertNull(peer.hear())
        assertEquals(DaemonConnection.Off(), client.connection.value)
    }

    @Test
    fun newSessionOfTheSameModeReplacesTheOldOne() {
        val first = greeted()
        val second = greeted()
        assertEquals("bye replaced", first.hear())
        assertNull(first.hear())
        second.say("keys 0")
        under.waitFor { it is DaemonConnection.Ready && !it.hasKeys }
    }

    @Test
    fun daemonOfAnotherModeIsSentAwayUnlessItHoldsApps() {
        under.mode = Mode.ROOT
        val empty = Peer()
        empty.say(HELLO, "ready 0 1")
        assertEquals("bye mode", empty.hear())
        val holding = greeted("held app.a")
        val wanted = Peer(uid = 0)
        wanted.say("hello 1 7 root app $ID", "ready 0 1")
        assertEquals("bye busy", wanted.hear())
        runBlocking {
            val show = Thread { runBlocking { client.show(Mode.LIGHT, "app.a") } }.apply { start() }
            assertEquals("arm 0 none", holding.hear())
            assertEquals("show 1 app.a", holding.hear())
            holding.say("result 1 ok")
            show.join()
        }
        assertEquals("bye mode", holding.hear())
    }

    @Test
    fun appKnowsAboutADebtThatTheDaemonHasForgotten() {
        under.mode = Mode.ROOT
        under.debts[Mode.LIGHT] = setOf("app.a")
        val peer = greeted()
        val ready = client.connection.value as DaemonConnection.Ready
        assertEquals(DaemonAbility.RETURN_ONLY, ready.ability)
        assertEquals(Mode.LIGHT, ready.mode)
        assertEquals("arm 0 none", peer.hear())
        assertEquals(HideResult.NoAccess, runBlocking { client.show(Mode.ROOT, "app.a") })
    }

    @Test
    fun previousModeWaitsWhileThisOneHasSomethingToReturn() {
        under.debts[Mode.LIGHT] = setOf("app.a")
        val first = greeted()
        val other = Peer(uid = 0)
        other.say("hello 1 7 root app $ID", "held app.b", "ready 0 1")
        assertEquals("bye busy", other.hear())
        runBlocking {
            val show = Thread { runBlocking { client.show(Mode.LIGHT, "app.a") } }.apply { start() }
            assertEquals("show 1 app.a", first.hear())
            first.say("result 1 ok")
            show.join()
        }
        val again = Peer(uid = 0)
        again.say("hello 1 7 root app $ID", "held app.b", "ready 0 1")
        assertEquals("hello 1 7", again.hear())
        assertEquals("bye busy", first.hear())
    }

    private companion object {
        const val SHELL = 2000
        const val WAIT_MS = 10_000
        const val LINE_LIMIT = 1024
        const val ID = "00000000000000d1"
        const val HELLO = "hello 1 7 light app $ID"
    }
}
