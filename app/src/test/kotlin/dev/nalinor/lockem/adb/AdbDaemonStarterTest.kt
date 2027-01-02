package dev.nalinor.lockem.adb

import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.ShellResult
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class AdbDaemonStarterTest {
    private val phone = FakePhone()
    private var mode: Mode? = Mode.LIGHT
    private val starter =
        AdbDaemonStarter(WirelessAdb(phone, FakeOriginals(), "the.app"), { "/lib/program" }, "the.app") { mode }

    private fun exitCode(code: Int) {
        phone.wire.answer = { ShellResult(code, "") }
    }

    @Test
    fun startsTheDaemonOfTheMode() =
        runTest {
            assertEquals(null, starter.start(replace = false))
            mode = Mode.FULL
            assertEquals(null, starter.start(replace = true))
            val commands = phone.done.filter { "program" in it }
            assertEquals(
                listOf(
                    "'/lib/program' 'daemon' 'light' 'the.app' 'app'",
                    "'/lib/program' 'daemon' 'full' 'the.app' 'app' 'replace'",
                ),
                commands,
            )
        }

    @Test
    fun trusts() =
        runTest {
            assertEquals(null, starter.trust())
            assertEquals(listOf("'/lib/program' 'trust' 'the.app'"), phone.done.filter { "program" in it })
        }

    @Test
    fun saysWhyItDidNotStart() =
        runTest {
            exitCode(1)
            assertEquals(AccessProblem.DAEMON_FAILED, starter.start(replace = false))
            exitCode(3)
            assertEquals(AccessProblem.DAEMON_UNTRUSTED, starter.start(replace = false))
            phone.hasWifi = false
            assertEquals(AccessProblem.NO_WIFI, starter.start(replace = false))
        }

    @Test
    fun adbIsNotForRoot() =
        runTest {
            mode = Mode.ROOT
            assertThrows<IllegalArgumentException> { starter.start(replace = false) }
        }
}
