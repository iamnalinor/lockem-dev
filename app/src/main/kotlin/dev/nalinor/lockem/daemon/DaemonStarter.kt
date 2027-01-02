package dev.nalinor.lockem.daemon

data class ShellResult(
    val exitCode: Int,
    val output: String,
) {
    /** The output may name apps. */
    override fun toString(): String = "ShellResult($exitCode)"
}

/** Commands with the rights of ADB or root. */
interface PrivilegedShell {
    /**
     * Every element reaches the command as one argument: the implementation does the quoting. Throws
     * [java.io.IOException] when the connection is lost; the command may have run.
     */
    suspend fun run(command: List<String>): ShellResult
}

/** Starts the daemon through ADB or root. */
interface DaemonStarter {
    /**
     * Returns null when the command ran, or the reason why it did not. Only [DaemonConnection.Ready]
     * with [DaemonAbility.FULL] means success, so the caller waits for it. With [replace] a daemon that
     * is already running is stopped first, which takes up to 20 seconds when it is busy.
     */
    suspend fun start(replace: Boolean): AccessProblem?

    /**
     * Makes this installation of Lockem the one the daemon trusts, by its signing certificate. Only the
     * setup calls it, after the person has just paired ADB or granted root.
     */
    suspend fun trust(): AccessProblem?
}
