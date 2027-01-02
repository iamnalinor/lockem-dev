package dev.nalinor.lockem.adb

import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.PrivilegedShell

enum class PairResult {
    PAIRED,
    WRONG_CODE,

    /** Android's window with the code is closed, or its port was not found. */
    NO_PAIRING_WINDOW,

    NO_WIFI,
}

sealed interface AdbResult<out T> {
    data class Success<T>(
        val value: T,
    ) : AdbResult<T>

    data class Failure(
        val problem: AccessProblem,
    ) : AdbResult<Nothing>
}

/** Wireless debugging of this phone, from this phone. */
interface AdbLink {
    /** Finds the port of the pairing window itself. */
    suspend fun pair(code: String): PairResult

    /**
     * Turns wireless debugging on if it is off, connects, runs [block] and disconnects, also when
     * [block] fails. Android shows its debugging notification for exactly that long.
     */
    suspend fun <T> connected(block: suspend (PrivilegedShell) -> T): AdbResult<T>
}
