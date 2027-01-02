package dev.nalinor.lockem.adb

import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.PrivilegedShell

enum class PairResult {
    PAIRED,
    WRONG_CODE,

    /** Android's window with the code is closed, or its port was not found. */
    NO_PAIRING_WINDOW,

    NO_WIFI,

    /** The window was found, but the connection broke or timed out. The code may still be good. */
    CONNECTION_FAILED,
}

sealed interface AdbResult<out T> {
    data class Success<T>(
        val value: T,
    ) : AdbResult<T>

    data class Failure(
        val problem: AccessProblem,
    ) : AdbResult<Nothing>
}

/**
 * Wireless debugging of this phone, from this phone. Calls run one at a time. None of them throws for
 * a network failure, and every network operation has a time limit, because the library can wait
 * forever. Cancelling the caller closes the socket.
 */
interface AdbLink {
    /**
     * Finds the port of the pairing window itself. Tries every port that Android announces: after
     * the window was opened twice or Wi-Fi came back, the old closed port is announced too.
     */
    suspend fun pair(code: String): PairResult

    /**
     * Turns wireless debugging on if it is off, connects, turns USB debugging on, runs [block] and
     * disconnects, also when [block] fails. There is no timing guarantee for clearing the notification.
     *
     * USB debugging stays on in Full and Light on every version of Android, because without it the
     * daemon can die together with wireless debugging. Both settings are changed only through
     * [dev.nalinor.lockem.core.OriginalValues.change], so a reset can put them back. USB debugging is
     * on before [block] starts: switching it can restart adbd and kill a running daemon.
     *
     * Calls wait for each other, so never call it while holding a lock that another caller may want from
     * inside its [block].
     *
     * [dev.nalinor.lockem.daemon.ShellLost] from [block] becomes an [AdbResult.Failure] with
     * [AccessProblem.CONNECTION_LOST], and its commands may have run. Any other exception from [block]
     * goes to the caller.
     */
    suspend fun <T> connected(block: suspend (PrivilegedShell) -> T): AdbResult<T>
}
