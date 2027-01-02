package dev.nalinor.lockem.adb

import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.ShellLost
import dev.nalinor.lockem.daemon.ShellResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class WirelessAdbTest {
    private val phone = FakePhone()
    private val originals = FakeOriginals()
    private val adb = WirelessAdb(phone, originals, "the.app")

    private suspend fun connect() =
        adb.connected {
            phone.done += "block"
            "value"
        }

    private fun failure(problem: AccessProblem) = AdbResult.Failure(problem)

    // Pairing

    @Test
    fun pairsWithTheRightCode() =
        runTest {
            assertEquals(PairResult.PAIRED, adb.pair("123456"))
        }

    @Test
    fun aWrongCodeIsNotAConnectionFailure() =
        runTest {
            assertEquals(PairResult.WRONG_CODE, adb.pair("000000"))
            phone.announced = listOf(FakePhone.BROKEN)
            assertEquals(PairResult.CONNECTION_FAILED, adb.pair("123456"))
        }

    @Test
    fun saysWhyItCannotPair() =
        runTest {
            phone.announced = emptyList()
            assertEquals(PairResult.NO_PAIRING_WINDOW, adb.pair("123456"))
            assertEquals(15_000, currentTime)
            phone.hasWifi = false
            assertEquals(PairResult.NO_WIFI, adb.pair("123456"))
        }

    // Connecting

    @Test
    fun connectsRunsAndDisconnects() =
        runTest {
            phone.settings["adb_allowed_connection_time"] = "0"
            assertEquals(AdbResult.Success("value"), connect())
            assertEquals(listOf("open", "block", "close"), phone.done)
        }

    @Test
    fun everySwitchIsSetBeforeTheBlockAndRemembered() =
        runTest {
            phone.settings += mapOf("adb_enabled" to "0", "adb_wifi_enabled" to null)
            phone.onChange = { if (it == "adb_enabled") phone.wires.last().isOpen = false }
            assertEquals(AdbResult.Success("value"), connect())
            val expected =
                listOf(
                    "adb_wifi_enabled=1",
                    "open",
                    "adb_allowed_connection_time=0",
                    "adb_enabled=1",
                    "open",
                    "block",
                    "close",
                )
            assertEquals(expected, phone.done)
            assertEquals(
                mapOf("adb_wifi_enabled" to null, "adb_allowed_connection_time" to null, "adb_enabled" to "0"),
                originals.saved,
            )
        }

    @Test
    fun aConnectionThatSurvivedTheSwitchIsKept() =
        runTest {
            phone.settings["adb_enabled"] = "0"
            connect()
            assertEquals(1, phone.wires.size)
        }

    @Test
    fun takesTheRightToChangeSettingsAtTheFirstConnection() =
        runTest {
            phone.mayChangeSettings = false
            phone.wire.answer = {
                phone.mayChangeSettings = true
                ShellResult(0, "")
            }
            assertEquals(AdbResult.Success("value"), connect())
            assertTrue("pm grant the.app android.permission.WRITE_SECURE_SETTINGS" in phone.done)
        }

    @Test
    fun withoutThatRightNothingElseIsDone() =
        runTest {
            phone.mayChangeSettings = false
            assertEquals(failure(AccessProblem.DAEMON_FAILED), connect())
            assertFalse("block" in phone.done)
            assertFalse(phone.wires.single().isOpen)
        }

    @Test
    fun doesNotTouchASettingItCannotRemember() =
        runTest {
            originals.diskIsFull = true
            phone.settings["adb_enabled"] = "0"
            assertEquals(failure(AccessProblem.DAEMON_FAILED), connect())
            assertEquals("0", phone.settings["adb_enabled"])
            assertFalse(phone.wires.single().isOpen)
        }

    @Test
    fun triesEveryPort() =
        runTest {
            phone.announced = listOf(FakePhone.BROKEN, FakePhone.BROKEN, FakePhone.OPEN)
            assertEquals(AdbResult.Success("value"), connect())
        }

    @Test
    fun saysWhyItCannotConnect() =
        runTest {
            phone.announced = listOf(FakePhone.STRANGER)
            assertEquals(failure(AccessProblem.KEY_FORGOTTEN), connect())
            phone.announced = listOf(FakePhone.BROKEN)
            assertEquals(failure(AccessProblem.CONNECTION_LOST), connect())
            phone.announced = emptyList()
            assertEquals(failure(AccessProblem.NETWORK_NOT_ALLOWED), connect())
            phone.hasWifi = false
            assertEquals(failure(AccessProblem.NO_WIFI), connect())
            phone.hasWifi = true
            phone.mayChangeSettings = false
            phone.settings["adb_wifi_enabled"] = "0"
            assertEquals(failure(AccessProblem.DEBUGGING_OFF), connect())
        }

    @Test
    fun wifiLostDuringTheSearchIsTheReason() =
        runTest {
            phone.announced = emptyList()
            launch {
                delay(1_000)
                phone.hasWifi = false
            }
            assertEquals(failure(AccessProblem.NO_WIFI), connect())
        }

    // Breaks

    @Test
    fun aBreakInTheMiddleOfACommandIsAFailure() =
        runTest {
            phone.wire.answer = { throw IOException("broken") }
            val result = adb.connected { it.run(listOf("id")) }
            assertEquals(failure(AccessProblem.CONNECTION_LOST), result)
            assertFalse(phone.wires.single().isOpen)
        }

    @Test
    fun aBreakBeforeTheBlockIsAFailure() =
        runTest {
            phone.mayChangeSettings = false
            phone.wire.answer = { throw IOException("broken") }
            assertEquals(failure(AccessProblem.CONNECTION_LOST), connect())
            assertFalse("block" in phone.done)
        }

    @Test
    fun anotherFailureOfTheBlockGoesToTheCaller() =
        runTest {
            assertThrows<IllegalStateException> { adb.connected { error("a bug") } }
            assertFalse(phone.wires.single().isOpen)
        }

    @Test
    fun cancellingClosesTheConnection() =
        runTest {
            val work = launch { adb.connected { awaitCancellation() } }
            runCurrent()
            assertTrue(phone.wires.single().isOpen)
            work.cancel()
            runCurrent()
            assertFalse(phone.wires.single().isOpen)
        }

    @Test
    fun callsWaitForEachOther() =
        runTest {
            launch { adb.connected { delay(5_000) } }
            runCurrent()
            connect()
            assertEquals(5_000, currentTime)
            assertEquals(
                listOf("open", "close", "open", "block", "close"),
                phone.done - "adb_allowed_connection_time=0",
            )
        }

    // Commands

    @Test
    fun everyArgumentStaysOneArgument() =
        runTest {
            adb.connected { it.run(listOf("echo", "a b", "it's", "\$HOME")) }
            assertTrue("""'echo' 'a b' 'it'\''s' '${'$'}HOME'""" in phone.done)
        }

    @Test
    fun aLostShellKeepsTheCause() =
        runTest {
            val wire = FakeWire(phone).apply { close() }
            assertTrue(assertThrows<ShellLost> { Shell(wire).run(listOf("id")) }.cause is IOException)
        }

    @Test
    fun theOutputEndsWithOurMark() {
        assertEquals("x </dev/null 2>&1; echo \"the-end=\$?\"", withEnding("x"))
        assertEquals(null, parseEnding(""))
        assertEquals(null, parseEnding("text\nthe-end="))
        assertEquals(null, parseEnding("text\nthe-end=1"))
        assertEquals(ShellResult(13, "text\n"), parseEnding("text\nthe-end=13\n"))
        assertEquals(ShellResult(0, "no newline"), parseEnding("no newlinethe-end=0\n"))
    }
}
