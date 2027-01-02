package dev.nalinor.lockem.daemon

data class ShellResult(
    val exitCode: Int,
    val output: String,
)

/** Commands with the rights of ADB or root. */
interface PrivilegedShell {
    /** Every element reaches the command as one argument: the implementation does the quoting. */
    suspend fun run(command: List<String>): ShellResult
}

/** Starts the daemon through ADB or root. */
interface DaemonStarter {
    /**
     * Returns null when the command ran, or the reason why it did not. Only
     * [DaemonConnection.Ready] means success, so the caller waits for it. With [replace] a daemon
     * that is already running is stopped first.
     */
    suspend fun start(replace: Boolean): AccessProblem?
}
