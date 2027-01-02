package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.Settings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The same numbers and words on both sides. What they mean is checked by [SocketDaemonClientTest]. */
class ProtocolHeaderTest {
    private val defined: Map<String, String> =
        Regex("""^#define (\w+) ("[^"]*"|\d+)""", RegexOption.MULTILINE)
            .findAll(header())
            .associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    private fun header(): String =
        listOf("daemon/src/protocol.h", "../daemon/src/protocol.h")
            .map(Path::of)
            .first(Files::exists)
            .let { Files.readString(it) }

    @Test
    fun numbersAreTheSame() {
        assertEquals(PROTO_VERSION.toString(), defined["PROTO_VERSION"])
        assertEquals(PROTO_LINE_MAX.toString(), defined["PROTO_LINE_MAX"])
        assertEquals(Settings.MAX_APPS.toString(), defined["PROTO_HELD_MAX"])
    }

    @Test
    fun codesOfTheProgramAreTheSame() {
        assertEquals(DaemonProgram.EXIT_STARTED.toString(), defined["EXIT_STARTED"])
        assertEquals(DaemonProgram.EXIT_UNTRUSTED.toString(), defined["EXIT_UNTRUSTED"])
    }

    @Test
    fun wordsOfTheProviderAreTheSame() {
        assertEquals(LinkProvider.AUTHORITY_SUFFIX, defined["LINK_AUTHORITY_SUFFIX"])
        assertEquals(LinkProvider.METHOD_ATTACH, defined["LINK_METHOD_ATTACH"])
        assertEquals(LinkProvider.METHOD_HOLD, defined["LINK_METHOD_HOLD"])
        assertEquals(Courier::class.java.name, defined["COURIER_CLASS"])
    }

    @Test
    fun everyEventOfTheDaemonIsKnown() {
        val events = defined.filterKeys { it.startsWith("LOG_") }.values
        assertEquals(events.toSet(), LOG_EVENTS.keys)
    }

    @Test
    fun everyCauseIsKnown() {
        assertEquals(defined.filterKeys { it.startsWith("CAUSE_") }.values.toSet(), CAUSES.keys)
    }
}
