package dev.nalinor.lockem.adb

import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.DaemonProgram
import dev.nalinor.lockem.daemon.DaemonStarter

/** Connects, runs one command of the daemon's program and disconnects. */
class AdbDaemonStarter(
    private val link: AdbLink,
    /** The path. Android unpacks the program to another folder with every installation. */
    private val program: () -> String,
    private val packageName: String,
    private val mode: () -> Mode?,
) : DaemonStarter {
    override suspend fun start(replace: Boolean): AccessProblem? {
        // Lockem has just given up its rights, so nothing is needed any more.
        val mode = mode() ?: return AccessProblem.DAEMON_FAILED
        require(mode == Mode.FULL || mode == Mode.LIGHT) { "ADB starts no daemon in $mode" }
        val options = if (replace) listOf("replace") else emptyList()
        return run(listOf("daemon", mode.name.lowercase(), packageName, "app") + options)
    }

    override suspend fun trust(): AccessProblem? = run(listOf("trust", packageName))

    private suspend fun run(arguments: List<String>): AccessProblem? =
        when (val result = link.connected { it.run(listOf(program()) + arguments).exitCode }) {
            is AdbResult.Failure -> {
                result.problem
            }

            is AdbResult.Success -> {
                when (result.value) {
                    DaemonProgram.EXIT_STARTED -> null
                    DaemonProgram.EXIT_UNTRUSTED -> AccessProblem.DAEMON_UNTRUSTED
                    else -> AccessProblem.DAEMON_FAILED
                }
            }
        }
}
