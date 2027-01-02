package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.contract.DaemonRig
import dev.nalinor.lockem.core.AutoLock
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.EventLog
import dev.nalinor.lockem.core.LogEvent
import dev.nalinor.lockem.core.LogLevel
import dev.nalinor.lockem.core.LogPart
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val WAIT_MS = 10_000L
private const val SHELL = 2000

class RecordingLog : EventLog {
    val events = CopyOnWriteArrayList<LogEvent>()

    override fun write(
        level: LogLevel,
        part: LogPart,
        event: LogEvent,
        code: Int?,
    ) {
        events += event
    }
}

class TestSocket(
    private val socket: Socket,
) : DaemonSocket {
    init {
        // Otherwise a line may wait for the previous one, and a command on stdin overtakes it.
        socket.tcpNoDelay = true
    }

    override val input = socket.getInputStream()
    override val output = socket.getOutputStream()

    override fun close() = socket.close()
}

/** A real [SocketDaemonClient] on the scope of one test. */
class ClientUnderTest : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    var mode: Mode? = Mode.LIGHT
    val log = RecordingLog()

    /** What the app still has to return, by the mode that has hidden it. */
    val debts = ConcurrentHashMap<Mode, Set<String>>()
    val client =
        SocketDaemonClient(
            versionCode = 7,
            mode = { mode },
            debts = { debts[it].orEmpty() },
            log = log,
            scope = scope,
        )

    fun waitFor(predicate: (DaemonConnection) -> Boolean) =
        runBlocking { withTimeout(WAIT_MS) { client.connection.first(predicate) } }

    override fun close() = scope.cancel()
}

/** The client against the real C core of the daemon, which runs in `daemon/tests/rig.c`. */
class CoreRig :
    DaemonRig,
    AutoCloseable {
    private val under = ClientUnderTest()
    private val process =
        ProcessBuilder(requireNotNull(System.getProperty("lockem.daemonRig")) { "build daemon/tests/rig.c first" })
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
    private val answers = LinkedBlockingQueue<String>()
    private val writer = process.outputStream.writer()
    private val port: Int
    override val client get() = under.client
    val log get() = under.log
    override val failures = ConcurrentHashMap<String, HideResult>()

    /** Commands for Android, such as `hide app.a`. */
    val ran = CopyOnWriteArrayList<String>()
    private val started = Semaphore(0)

    /** Android does not answer any more. */
    @Volatile
    var hangs = false

    init {
        thread(isDaemon = true) {
            process.inputStream.bufferedReader().forEachLine {
                if (it.startsWith("run ")) run(it.removePrefix("run ")) else answers += it
            }
        }
        port = answer("port ").toInt()
    }

    private fun run(command: String) {
        ran += command
        started.release()
        if (hangs) return
        val result =
            when (val wanted = failures[command.substringAfter(' ')]) {
                null, HideResult.Done -> "ok"
                HideResult.Gone -> "gone"
                is HideResult.Failed -> "failed ${wanted.message.orEmpty()}".trim()
                else -> "unknown"
            }
        say("ran $result")
    }

    @Synchronized
    private fun say(line: String) {
        writer.write("$line\n")
        writer.flush()
    }

    private fun answer(prefix: String): String {
        val line = checkNotNull(answers.poll(WAIT_MS, TimeUnit.MILLISECONDS)) { "no answer: $prefix" }
        check(line.startsWith(prefix.trim())) { line }
        return line.removePrefix(prefix.trim()).trim()
    }

    private fun ask(line: String): String {
        say(line)
        return answer(line.substringBefore(' '))
    }

    override val held get() = ask("held").split(' ').filter { it.isNotEmpty() }.toSet()

    @Suppress("MagicNumber") // Positions in the answer.
    override val config: DaemonConfig?
        get() {
            val fields = ask("config").split(' ').filter { it.isNotEmpty() }
            if (fields.isEmpty()) return null
            return DaemonConfig(
                revision = fields[0].toLong(),
                lockCombo = fields[1].takeIf { it != "-" }?.let(::ComboText),
                unlockCombo = fields[2].takeIf { it != "-" }?.let(::ComboText),
                vibrate = fields[3] == "1",
                autoLock = AutoLock.entries[fields[4].toInt()],
                apps = fields.drop(5).toSet(),
            )
        }

    /** The daemon is always the one of Light. It may only return when the person uses another mode. */
    override fun connect(ability: DaemonAbility) {
        under.mode = if (ability == DaemonAbility.FULL) Mode.LIGHT else Mode.ROOT
        // A daemon of another mode gets a session only while it has something to return.
        if (ability == DaemonAbility.RETURN_ONLY) say("hold app.held")
        val before = (client.connection.value as? DaemonConnection.Ready)?.session ?: 0
        say("call")
        client.accept(SHELL, TestSocket(Socket(InetAddress.getLoopbackAddress(), port)))
        under.waitFor { it is DaemonConnection.Ready && it.session > before }
    }

    override fun disconnect() {
        say("drop")
        under.waitFor { it is DaemonConnection.Off }
    }

    override fun fires(
        action: TriggerAction,
        cause: TriggerCause,
    ): Boolean {
        val word = CAUSES.entries.first { it.value == cause }.key
        return ask("request ${action.name.lowercase()} $word") == "1"
    }

    /** Returns when Android has been asked once more. */
    fun waitForCommand() = check(started.tryAcquire(WAIT_MS, TimeUnit.MILLISECONDS)) { "no command" }

    fun waitForExit() = check(process.waitFor(WAIT_MS, TimeUnit.MILLISECONDS)) { "the daemon still runs" }

    override fun close() {
        process.destroyForcibly()
        under.close()
    }
}
