package dev.nalinor.lockem.daemon

import android.os.Process
import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.EventLog
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.LogEvent
import dev.nalinor.lockem.core.LogLevel
import dev.nalinor.lockem.core.LogPart
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.PhoneKey
import dev.nalinor.lockem.core.RequestId
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * [DaemonClient] over the sockets that the daemon brings through [LinkProvider].
 *
 * [mode] is the mode the person uses now, null before the first choice. [debts] are the apps that the
 * daemon of a mode still has to return as far as the app knows, `LockStatus.heldByMode`. [scope] lives as long as the
 * process. [io] is for reads and writes, which block.
 */
@Suppress("TooManyFunctions") // Both halves of one session, and they share its lock.
class SocketDaemonClient(
    private val versionCode: Int,
    private val mode: () -> Mode?,
    private val debts: (Mode) -> Set<String>,
    private val log: EventLog,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DaemonClient,
    DaemonAcceptor {
    override val connection = MutableStateFlow<DaemonConnection>(DaemonConnection.Off())
    private val channel = Channel<DaemonEvent>(Channel.UNLIMITED)
    override val events = channel.receiveAsFlow()

    /** Guards [current], [config] and [lastSession], and keeps lines in the order of the calls. */
    private val lock = Mutex()
    private var current: DaemonSession? = null
    private var config: DaemonConfig? = null
    private var lastSession = 0L

    /** `hide`, `show` and `stop` run one at a time. */
    private val commands = Mutex()

    override fun accept(
        uid: Int,
        socket: DaemonSocket,
    ) {
        scope.launch(io) {
            try {
                serve(uid, socket)
            } catch (_: BadLine) {
                write(LogLevel.ERROR, LogEvent.DAEMON_BROKE_PROTOCOL)
            } catch (_: IOException) {
                write(LogLevel.WARNING, LogEvent.DAEMON_LOST)
            } finally {
                socket.closeQuietly()
            }
        }
    }

    // A session from the greeting to the end

    private suspend fun serve(
        uid: Int,
        socket: DaemonSocket,
    ) {
        val reader = LineReader(socket.input)
        val greeting = socket.within(HELLO_TIMEOUT_MS) { reader.greeting() } ?: return
        if (uid != if (greeting.mode == Mode.ROOT) Process.ROOT_UID else Process.SHELL_UID) throw BadLine()
        val session = lock.withLock { open(greeting, socket) }
        if (session == null) {
            // Let it read our last line and answer.
            socket.within(RESULT_TIMEOUT_MS) { reader.skipToEnd() }
            return
        }
        var goodbye: String? = null
        try {
            goodbye = read(session, reader)
        } catch (error: BadLine) {
            session.send("bye protocol")
            throw error
        } finally {
            close(session, goodbye)
        }
    }

    /** A read cannot be cancelled, but the socket can be closed. */
    private suspend fun <T> DaemonSocket.within(
        timeoutMs: Long,
        block: () -> T,
    ): T {
        val watchdog =
            scope.launch {
                delay(timeoutMs)
                closeQuietly()
            }
        try {
            return block()
        } finally {
            watchdog.cancel()
        }
    }

    /** Decides who is in charge. Daemons that have something to return go one after another. */
    @Suppress("ReturnCount") // Two refusals and a session.
    private fun open(
        greeting: DaemonGreeting,
        socket: DaemonSocket,
    ): DaemonSession? {
        val isWanted = greeting.mode == mode()
        val session = DaemonSession(lastSession + 1, greeting, isWanted, socket)
        session.held += debts(greeting.mode).filter(::isPackageName)
        val previous = current
        val isSameMode = previous?.greeting?.mode == greeting.mode
        if (!isWanted && session.isDone) {
            session.send("bye mode")
            return null
        }
        // A session of a previous mode leaves by itself as soon as it has returned everything.
        val givesWay = previous == null || isSameMode || (previous.isWanted && previous.isDone)
        if (!givesWay) {
            session.send("bye busy")
            return null
        }
        previous?.end(if (isSameMode) "replaced" else "busy")
        lastSession += 1
        session.send("hello $PROTO_VERSION $versionCode")
        if (session.ability == DaemonAbility.FULL) {
            config?.let { session.send(it.lines(greeting.mode)) }
        } else {
            // It may still listen for the combo that locks, from the time when it was in charge.
            session.send("arm 0 none")
        }
        current = session
        connection.value = session.ready()
        write(LogLevel.INFO, LogEvent.DAEMON_CONNECTED, greeting.versionCode)
        return session
    }

    private fun DaemonSession.end(reason: String) {
        send("bye $reason")
        finish(StopResult.NoAnswer)
        close()
    }

    private fun DaemonSession.ready() =
        DaemonConnection.Ready(
            session = id,
            mode = greeting.mode,
            ability = ability,
            versionCode = greeting.versionCode,
            startedBy = greeting.start,
            revision = greeting.revision,
            hasKeys = greeting.hasKeys,
            held = greeting.held,
            alone = greeting.alone,
        )

    private suspend fun close(
        session: DaemonSession,
        goodbye: String?,
    ) = lock.withLock {
        if (current === session) {
            current = null
            connection.value = DaemonConnection.Off()
        }
        val stopped = goodbye == "reset" || goodbye == "reset-force"
        session.finish(if (stopped) StopResult.Stopped else StopResult.NoAnswer)
    }

    /** Returns the reason from `bye`, or null when the daemon left without it. */
    private suspend fun read(
        session: DaemonSession,
        reader: LineReader,
    ): String? {
        while (true) {
            val message = reader.next()?.let(::Message) ?: return null
            when (message.word) {
                "bye" -> return message.count(expected = 1).text(0)
                "result" -> message.atLeast(expected = 2).result(session)
                "trigger" -> channel.send(message.count(expected = 6).trigger(session))
                "key" -> channel.send(message.count(expected = 3).key())
                "keys" -> keys(session, message.count(expected = 1).flag(0))
                "held" -> session.left += message.count(expected = 1).packageName(0)
                "stay" -> stay(session, message.count(expected = 1))
                "log" -> message.count(expected = 4).log()
            }
        }
    }

    private fun Message.result(session: DaemonSession) {
        val answer =
            when (oneOf(1, RESULTS)) {
                HideResult.Done -> HideResult.Done
                HideResult.Gone -> HideResult.Gone
                HideResult.Unknown -> HideResult.Unknown
                else -> HideResult.Failed(rest(2))
            }
        session.pending.remove(number(0, 1..SEQUENCE_MAX))?.complete(answer)
    }

    @Suppress("MagicNumber") // Positions of the fields.
    private fun Message.trigger(session: DaemonSession) =
        DaemonEvent.Trigger(
            session = session.id,
            mode = session.greeting.mode,
            id = RequestId(daemon(0), number(1, 1..SEQUENCE_MAX)),
            turn = number(2, 0..Long.MAX_VALUE),
            timeMs = number(3, 0..Long.MAX_VALUE),
            action = oneOf(4, ACTIONS),
            cause = oneOf(5, CAUSES),
        )

    private fun Message.key() =
        DaemonEvent.Key(
            KeyChange(
                timeMs = number(0, 0..Long.MAX_VALUE),
                key = oneOf(1, KEYS),
                down = flag(2),
            ),
        )

    private fun keys(
        session: DaemonSession,
        present: Boolean,
    ) = connection.update {
        if (it is DaemonConnection.Ready && it.session == session.id) it.copy(hasKeys = present) else it
    }

    private fun stay(
        session: DaemonSession,
        message: Message,
    ) {
        if (message.number(0, 0..HELD_LIMIT) != session.left.size.toLong()) throw BadLine()
        // Full hides nothing through the daemon: these are in the files that it shares with Light.
        val owner = if (session.returnsApps) session.greeting.mode else Mode.LIGHT
        session.stopped?.complete(StopResult.HoldsApps(owner, session.left.toSet()))
        session.left.clear()
    }

    @Suppress("MagicNumber") // Positions of the fields.
    private fun Message.log() {
        number(0, 0..SEQUENCE_MAX)
        val level = oneOf(1, LEVELS)
        val event = LOG_EVENTS[text(2)] ?: LogEvent.DAEMON_UNKNOWN_EVENT
        write(level, event, number(3, -CODE_MAX..CODE_MAX).toInt())
    }

    // Calls of the app

    /** Runs [block] with the session in charge, or returns null without one. */
    private suspend fun <T> withSession(block: (DaemonSession) -> T): T? =
        withContext(io) { lock.withLock { current?.let(block) } }

    override suspend fun configure(config: DaemonConfig) =
        withContext(io) {
            lock.withLock {
                this@SocketDaemonClient.config = config
                current?.takeIf { it.ability == DaemonAbility.FULL }?.let { it.send(config.lines(it.greeting.mode)) }
            }
            Unit
        }

    override suspend fun keep(
        session: Long,
        held: Set<String>,
    ) {
        withSession {
            val names = held.filter(::isPackageName)
            if (it.id == session && it.returnsApps && names.isNotEmpty()) {
                it.held += names
                it.send(names.joinToString("\n") { name -> "held $name" })
            }
        }
    }

    override suspend fun arm(
        session: Long,
        turn: Long,
        target: ComboTarget,
    ) {
        withSession {
            val canOnlyReturn = it.ability == DaemonAbility.RETURN_ONLY
            val isAllowed = !canOnlyReturn || target == ComboTarget.NONE || target == ComboTarget.UNLOCK
            if (it.id == session && isAllowed) it.isArmed = it.send("arm $turn ${target.name.lowercase()}")
        }
    }

    override suspend fun acknowledge(id: RequestId) {
        withSession {
            it.send("ack ${id.daemon} ${id.sequence}")
            if (it.greeting.alone?.id == id) it.aloneWaits = false
            dismissIfDone(it)
        }
    }

    override suspend fun setFeed(feed: KeyFeed) {
        withSession {
            it.feedRenewal?.cancel()
            it.feedRenewal = null
            if (it.ability == DaemonAbility.RETURN_ONLY) return@withSession
            it.send("feed ${feed.name.lowercase()}")
            if (feed == KeyFeed.GRAB) it.feedRenewal = scope.launch(io) { renewGrab(it) }
        }
    }

    /** The daemon gives the keys back when this stops, whatever happens to the app. */
    private suspend fun renewGrab(session: DaemonSession) {
        while (true) {
            delay(GRAB_RENEW_MS)
            lock.withLock { if (current === session) session.send("feed grab") }
        }
    }

    override suspend fun hide(packageName: String): HideResult = command(packageName, returnFor = null)

    override suspend fun show(
        mode: Mode,
        packageName: String,
    ): HideResult = command(packageName, returnFor = mode)

    /** Runs in [scope], so a caller that gives up does not leave a command without its end. */
    private suspend fun command(
        packageName: String,
        returnFor: Mode?,
    ): HideResult =
        scope
            .async(io) {
                commands.withLock {
                    val hide = returnFor == null
                    val answer = CompletableDeferred<HideResult>()
                    val session =
                        lock.withLock {
                            current
                                ?.takeIf { hide || it.greeting.mode == returnFor }
                                ?.takeIf { it.request(packageName, hide, answer) }
                        }
                    if (session == null) {
                        HideResult.NoAccess
                    } else {
                        val result = withTimeoutOrNull(RESULT_TIMEOUT_MS) { answer.await() } ?: HideResult.Unknown
                        lock.withLock {
                            session.pending.values.remove(answer)
                            settle(session, packageName, hide, result)
                        }
                        result
                    }
                }
            }.await()

    /** False when the daemon may not do it in this session, and nothing was sent. */
    @Suppress("ReturnCount") // Each refusal has its own answer.
    private fun DaemonSession.request(
        packageName: String,
        hide: Boolean,
        answer: CompletableDeferred<HideResult>,
    ): Boolean {
        if (hide && (!isArmed || ability != DaemonAbility.FULL)) return false
        if (!isPackageName(packageName)) return answer.complete(HideResult.Failed(null))
        val id = nextCommand()
        pending[id] = answer
        if (hide) held += packageName
        // Part of the line may have got through, so this is not a refusal.
        if (!send("${if (hide) "hide" else "show"} $id $packageName")) answer.complete(HideResult.Unknown)
        return true
    }

    private fun settle(
        session: DaemonSession,
        packageName: String,
        hide: Boolean,
        result: HideResult,
    ) {
        if (result == HideResult.Gone || (!hide && result == HideResult.Done)) session.held -= packageName
        if (current === session) dismissIfDone(session)
    }

    private val DaemonSession.isDone get() = held.isEmpty() && !aloneWaits

    /** A daemon of another mode stays only while it has something to return. */
    private fun dismissIfDone(session: DaemonSession) {
        if (!session.isWanted && session.isDone) session.send("bye mode")
    }

    override suspend fun stop(force: Boolean): StopResult =
        scope
            .async(io) {
                commands.withLock {
                    val answer = CompletableDeferred<StopResult>()
                    val apps =
                        lock.withLock {
                            current?.let {
                                it.stopped = answer
                                it.send(if (force) "bye reset-force" else "bye reset")
                                if (it.returnsApps) it.held.size else debts(Mode.LIGHT).size
                            }
                        }
                    if (apps == null) {
                        StopResult.NoAnswer
                    } else {
                        // It returns everything first, one app at a time.
                        withTimeoutOrNull(RESULT_TIMEOUT_MS * (apps + 1)) { answer.await() } ?: StopResult.NoAnswer
                    }
                }
            }.await()

    private fun write(
        level: LogLevel,
        event: LogEvent,
        code: Int? = null,
    ) = log.write(level, LogPart.DAEMON, event, code)

    private companion object {
        const val HELLO_TIMEOUT_MS = 5_000L
        const val RESULT_TIMEOUT_MS = 20_000L
        const val GRAB_RENEW_MS = 2_000L
        const val CODE_MAX = 999_999L

        /** `PROTO_HELD_LIMIT` in `daemon/src/protocol.h`. */
        const val HELD_LIMIT = 2_000L

        val RESULTS =
            mapOf(
                "ok" to HideResult.Done,
                "gone" to HideResult.Gone,
                "failed" to HideResult.Failed(null),
                "unknown" to HideResult.Unknown,
            )
        val ACTIONS = mapOf("lock" to TriggerAction.LOCK, "unlock" to TriggerAction.UNLOCK)
        val KEYS = PhoneKey.entries.associateBy { it.code.toString() }
        val LEVELS = mapOf("i" to LogLevel.INFO, "w" to LogLevel.WARNING, "e" to LogLevel.ERROR)
    }
}

/** `LOG_*` of the protocol. */
internal val LOG_EVENTS =
    mapOf(
        "started" to LogEvent.DAEMON_STARTED,
        "acted-alone" to LogEvent.DAEMON_ACTED_ALONE,
        "courier-failed" to LogEvent.DAEMON_COULD_NOT_CALL,
        "grab-failed" to LogEvent.DAEMON_KEYS_TAKEN,
        "held-overflow" to LogEvent.DAEMON_LIST_FULL,
        "pm-timeout" to LogEvent.DAEMON_COMMAND_TIMEOUT,
        "state-damaged" to LogEvent.STATE_FILE_DAMAGED,
        "state-not-saved" to LogEvent.STATE_NOT_SAVED,
        "untrusted" to LogEvent.DAEMON_UNTRUSTED,
    )

/** `config`, and right after it a line for every app. The daemon of Full hides none, so it gets none. */
private fun DaemonConfig.lines(mode: Mode): String {
    val auto =
        when (autoLock) {
            AutoLock.NEVER -> "never"
            AutoLock.SCREEN_OFF -> "screen-off"
            AutoLock.FIVE_MINUTES_OFF -> "five-minutes-off"
        }
    val names = if (mode == Mode.FULL) emptyList() else apps.filter(::isPackageName)
    val first =
        "config $revision ${lockCombo?.value ?: "-"} ${unlockCombo?.value ?: "-"} ${if (vibrate) 1 else 0} $auto ${names.size}"
    return (listOf(first) + names.map { "chosen $it" }).joinToString("\n")
}
