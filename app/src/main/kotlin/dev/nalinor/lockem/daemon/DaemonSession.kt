package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * What is known about one live session. [SocketDaemonClient] changes it only under its lock, except
 * for [pending] and [left], which belong to the reader.
 */
internal class DaemonSession(
    val id: Long,
    val greeting: DaemonGreeting,
    /** Started for the mode the person uses now. Another one only finishes its work. */
    val isWanted: Boolean,
    private val socket: DaemonSocket,
) {
    val ability =
        if (isWanted && greeting.protocol == PROTO_VERSION) DaemonAbility.FULL else DaemonAbility.RETURN_ONLY
    val returnsApps = greeting.mode != Mode.FULL

    /** What the daemon has to return, as far as we know. */
    val held: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(greeting.held) }
    var aloneWaits = greeting.alone != null
    var isArmed = false
    var feedRenewal: Job? = null

    val pending = ConcurrentHashMap<Long, CompletableDeferred<HideResult>>()
    private var lastCommand = 0L

    /** Set by `stop`. */
    var stopped: CompletableDeferred<StopResult>? = null

    /** The apps a daemon that refuses to leave has named. */
    val left = mutableSetOf<String>()

    fun nextCommand(): Long {
        lastCommand += 1
        return lastCommand
    }

    /** False when the daemon will not get it. Then the session is over. */
    fun send(lines: String): Boolean =
        try {
            socket.output.write((lines + "\n").toByteArray())
            socket.output.flush()
            true
        } catch (_: IOException) {
            close()
            false
        }

    fun close() = socket.closeQuietly()

    /** Nobody will answer any more. */
    fun finish(answer: StopResult) {
        feedRenewal?.cancel()
        pending.values.forEach { it.complete(HideResult.Unknown) }
        stopped?.complete(answer)
    }
}

internal fun DaemonSocket.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
        // There is nothing left to close.
    }
}
