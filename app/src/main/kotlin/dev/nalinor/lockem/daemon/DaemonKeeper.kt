package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.Mode
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Gets the daemon back whenever the app lives without one. It tries in series of three attempts and
 * then rests until [wakeUp], [settle] or the next loss of the daemon.
 *
 * [mode] is the mode that needs a daemon now, null when none does: before the setup, or while Lockem
 * gives up its rights. It is a plain function, so a change of it is noticed at the next wake-up.
 */
class DaemonKeeper(
    private val client: DaemonClient,
    private val starter: DaemonStarter,
    private val mode: () -> Mode?,
) {
    private val lastFailure = MutableStateFlow<AccessProblem?>(null)

    /** Why there is no daemon, for the main screen. Null while it works, and before the first attempt ends. */
    val problem: StateFlow<AccessProblem?> = lastFailure.asStateFlow()

    // Conflated, so several calls are one and a call before run() waits for it.
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)
    private val settleRequests = Channel<Unit>(Channel.CONFLATED)

    /** False from the start, because run() begins with a series. */
    private val isResting = MutableStateFlow(false)

    /** Wi-Fi came back or the person opened Lockem: try now, from the beginning of the series. */
    fun wakeUp() {
        wakeUps.trySend(Unit)
    }

    /** Runs as long as the process. */
    suspend fun run() {
        coroutineScope {
            // The daemon may also come by itself after the keeper has given up.
            launch { client.connection.collect { if (isReady(it)) lastFailure.value = null } }
            var firstMs = FIRST_ATTEMPT_MS
            while (true) {
                isResting.value = false
                // This series is what the request asked for.
                settleRequests.tryReceive()
                val end = series(firstMs)
                firstMs =
                    if (end == End.WOKEN) {
                        0
                    } else {
                        isResting.value = true
                        rest(wasReady = end == End.READY)
                    }
            }
        }
    }

    /**
     * Returns when the daemon is ready or the current series has given up. For a background job that keeps
     * the process awake. Starts a series if none is going and the daemon is missing.
     */
    suspend fun settle() {
        if (mode() == null || isReady()) return
        if (isResting.compareAndSet(expect = true, update = false)) settleRequests.trySend(Unit)
        combine(isResting, client.connection) { resting, now -> resting || isReady(now) }.first { it }
    }

    private suspend fun series(firstMs: Long): End =
        coroutineScope {
            // Counted from here. An attempt that takes longer is followed by the next one at once.
            val timers = listOf(firstMs, SECOND_ATTEMPT_MS, THIRD_ATTEMPT_MS).map { launch { delay(it) } }
            // Remembers a daemon that came at any time, also one that is gone again.
            val ready = launch { client.connection.first(::isReady) }
            var end: End? = null
            val left = timers.iterator()
            while (end == null && left.hasNext()) end = step(left.next(), ready)
            coroutineContext.cancelChildren()
            end ?: End.GAVE_UP
        }

    /** Waits for [timer] and makes one attempt. Null when the series goes on. */
    private suspend fun step(
        timer: Job,
        ready: Job,
    ): End? {
        val isWoken =
            select {
                wakeUps.onReceive { true }
                ready.onJoin { false }
                timer.onJoin { false }
            }
        return when {
            isWoken -> End.WOKEN
            ready.isCompleted || isReady() -> End.READY
            isNeeded() -> judge(attempt(ready), ready)
            else -> null
        }
    }

    private fun judge(
        failure: AccessProblem?,
        ready: Job,
    ): End? {
        if (ready.isCompleted || isReady()) return End.READY
        if (failure != null) lastFailure.value = failure
        val isTransient = failure == AccessProblem.CONNECTION_LOST || failure == AccessProblem.DAEMON_FAILED
        // Anything else only the person can fix, and asking again would only bother them.
        return if (failure == null || isTransient) null else End.GAVE_UP
    }

    /** Null when the daemon came, or when it is not needed any more. */
    private suspend fun attempt(ready: Job): AccessProblem? {
        // A daemon of this mode that only returns is of another version: nothing but a replacement helps.
        val now = client.connection.value as? DaemonConnection.Ready
        var isReplacing = now?.ability == DaemonAbility.RETURN_ONLY && now.mode == mode()
        var failure: AccessProblem? = null
        if (!isReplacing) {
            failure = starter.start(replace = false)
            isReplacing = failure == null && withTimeoutOrNull(START_WAIT_MS) { ready.join() } == null && isNeeded()
        }
        if (isReplacing) {
            failure = starter.start(replace = true)
            if (failure == null && withTimeoutOrNull(REPLACE_WAIT_MS) { ready.join() } == null) {
                failure = AccessProblem.DAEMON_FAILED
            }
        }
        return failure
    }

    /** Waits for a reason to begin a series and returns the time until its first attempt. */
    private suspend fun rest(wasReady: Boolean): Long =
        coroutineScope {
            val loss =
                launch {
                    if (!wasReady) client.connection.first { it is DaemonConnection.Ready }
                    client.connection.first { it is DaemonConnection.Off }
                }
            val firstMs =
                select {
                    wakeUps.onReceive { 0L }
                    loss.onJoin { AFTER_LOSS_MS }
                    settleRequests.onReceive { FIRST_ATTEMPT_MS }
                }
            loss.cancel()
            firstMs
        }

    private fun isReady(now: DaemonConnection = client.connection.value): Boolean =
        now is DaemonConnection.Ready && now.ability == DaemonAbility.FULL && now.mode == mode()

    /** A daemon that returns the apps of another mode must not be displaced. */
    private fun isNeeded(): Boolean {
        val wanted = mode()
        val now = client.connection.value as? DaemonConnection.Ready
        val isReturningOtherMode = now?.ability == DaemonAbility.RETURN_ONLY && now.mode != wanted
        return wanted != null && !isReturningOtherMode
    }

    private enum class End { READY, GAVE_UP, WOKEN }

    private companion object {
        const val FIRST_ATTEMPT_MS = 5_000L

        /** More than at the start, because a daemon comes back by itself at first. */
        const val AFTER_LOSS_MS = 15_000L
        const val SECOND_ATTEMPT_MS = 30_000L
        const val THIRD_ATTEMPT_MS = 120_000L
        const val START_WAIT_MS = 10_000L
        const val REPLACE_WAIT_MS = 30_000L
    }
}
