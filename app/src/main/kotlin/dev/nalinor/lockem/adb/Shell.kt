package dev.nalinor.lockem.adb

import dev.nalinor.lockem.daemon.PrivilegedShell
import dev.nalinor.lockem.daemon.ShellLost
import dev.nalinor.lockem.daemon.ShellResult
import java.io.IOException

/** [PrivilegedShell] over one connection, which ends together with it. */
internal class Shell(
    private val wire: AdbWire,
) : PrivilegedShell {
    override suspend fun run(command: List<String>): ShellResult =
        try {
            wire.run(command.joinToString(" ", transform = ::quote), COMMAND_MS)
        } catch (error: IOException) {
            throw ShellLost(error)
        }

    private fun quote(argument: String) = "'" + argument.replace("'", "'\\''") + "'"

    private companion object {
        /** Returning a thousand apps takes this long on a slow phone. */
        const val COMMAND_MS = 300_000L
    }
}

private const val ENDING = "the-end="
private val finished = Regex("(.*)$ENDING(\\d+)\n", RegexOption.DOT_MATCHES_ALL)

/** The command, then a mark of our own with its exit code. It gets no input, or it could wait forever. */
internal fun withEnding(line: String): String = "$line </dev/null 2>&1; echo \"$ENDING$?\""

/** Null while the mark has not come. */
internal fun parseEnding(output: String): ShellResult? =
    finished.matchEntire(output)?.destructured?.let { (text, code) -> ShellResult(code.toInt(), text) }
