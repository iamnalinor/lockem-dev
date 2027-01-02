package dev.nalinor.lockem.daemon

import java.io.IOException

data class ShellResult(
    val exitCode: Int,
    /** Everything the command printed, errors too, in the order it came. */
    val output: String,
) {
    /** The output may name apps. */
    override fun toString(): String = "ShellResult($exitCode)"
}

/** The connection is gone in the middle of a command, which may have run. */
class ShellLost(
    cause: Throwable? = null,
) : IOException(cause)

/** Commands with the rights of ADB or root. */
interface PrivilegedShell {
    /**
     * Every element reaches the command as one argument: the implementation does the quoting. Throws
     * [ShellLost] when the connection is lost.
     */
    suspend fun run(command: List<String>): ShellResult
}

/** Starts the daemon through ADB or root. */
interface DaemonStarter {
    /**
     * Returns null when the command ran, or the reason why it did not. Only [DaemonConnection.Ready]
     * with [DaemonAbility.FULL] means success, so the caller waits for it. With [replace] a running
     * daemon of the same mode is stopped first, which takes up to 20 seconds when it is busy.
     * Never displace a different mode that still has to finish a return.
     */
    suspend fun start(replace: Boolean): AccessProblem?

    /**
     * Makes this installation of Lockem the one the daemon trusts, by its signing certificate. Only the
     * setup calls it, after the person has just paired ADB or granted root. Never replace trust
     * or discard the old state until all apps held by the previous installation are back.
     */
    suspend fun trust(): AccessProblem?
}
