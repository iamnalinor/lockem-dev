package dev.nalinor.lockem.fake

import dev.nalinor.lockem.adb.AdbLink
import dev.nalinor.lockem.adb.AdbResult
import dev.nalinor.lockem.adb.PairResult
import dev.nalinor.lockem.contract.DaemonRig
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.KeyInput
import dev.nalinor.lockem.core.KeySource
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.RequestId
import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonClient
import dev.nalinor.lockem.daemon.DaemonConfig
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.DaemonEvent
import dev.nalinor.lockem.daemon.DaemonStart
import dev.nalinor.lockem.daemon.PrivilegedShell
import dev.nalinor.lockem.daemon.ShellLost
import dev.nalinor.lockem.daemon.ShellResult
import dev.nalinor.lockem.daemon.StandaloneReturn
import dev.nalinor.lockem.daemon.StopResult
import dev.nalinor.lockem.daemon.TriggerAction
import dev.nalinor.lockem.daemon.TriggerCause
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Plays both the session and the daemon behind it. [connect] starts a session, [trigger] is a combo.
 * Calls that need a session do nothing or fail without one, as in the app.
 */
class FakeDaemonClient :
    DaemonClient,
    DaemonRig {
    override val client get() = this
    private val channel = Channel<DaemonEvent>(Channel.UNLIMITED)
    private var sequence = 0L
    private var turn = 0L
    private var lastSession = 0L
    private var lastMode = Mode.LIGHT
    private var armedSession = 0L
    private var configured: DaemonConfig? = null

    override val connection = MutableStateFlow<DaemonConnection>(DaemonConnection.Off())
    override val events = channel.receiveAsFlow()

    /** What the daemon would return without Lockem. It is on the daemon's disk. */
    override val held = mutableSetOf<String>()

    /** Answers other than [HideResult.Done], by app. */
    override val failures = mutableMapOf<String, HideResult>()
    val acknowledged = mutableListOf<RequestId>()
    var daemon = "00000000000000d1"
    override var config: DaemonConfig? = null
    var armed = ComboTarget.NONE
    var feed = KeyFeed.OFF

    override fun connect(ability: DaemonAbility) = connect(ability, hasKeys = true)

    override fun disconnect() = disconnect(problem = null)

    override fun fires(
        action: TriggerAction,
        cause: TriggerCause,
    ): Boolean = trigger(action, cause) != null

    fun connect(
        ability: DaemonAbility = DaemonAbility.FULL,
        hasKeys: Boolean,
        alone: StandaloneReturn? = null,
        mode: Mode = Mode.LIGHT,
    ) {
        lastSession += 1
        lastMode = mode
        if (ability == DaemonAbility.FULL) config = configured
        if (ability == DaemonAbility.RETURN_ONLY) armed = ComboTarget.NONE
        connection.value =
            DaemonConnection.Ready(
                session = lastSession,
                mode = mode,
                ability = ability,
                versionCode = 1,
                startedBy = DaemonStart.APP,
                revision = config?.revision ?: 0,
                hasKeys = hasKeys,
                held = held.toSet(),
                alone = alone,
            )
    }

    fun disconnect(problem: AccessProblem?) {
        connection.value = DaemonConnection.Off(problem)
    }

    /** A new daemon process, which finds the list of the previous one unless [losesList]. */
    fun replaceDaemon(
        id: String,
        losesList: Boolean = false,
    ) {
        disconnect()
        daemon = id
        if (losesList) held.clear()
        armed = ComboTarget.NONE
        sequence = 0
    }

    /** The daemon wants something. Returns null when it was not listening to it. */
    fun trigger(
        action: TriggerAction,
        cause: TriggerCause = TriggerCause.COMBO,
    ): DaemonEvent.Trigger? {
        if (!listensTo(action, cause)) return null
        armed = ComboTarget.NONE
        sequence += 1
        val trigger =
            DaemonEvent.Trigger(
                session = lastSession,
                mode = lastMode,
                id = RequestId(daemon, sequence),
                turn = turn,
                timeMs = sequence,
                action = action,
                cause = cause,
            )
        repeat(trigger)
        return trigger
    }

    /** What the daemon does while there is no answer to [trigger], also in a later session. */
    fun repeat(trigger: DaemonEvent.Trigger) {
        channel.trySend(trigger.copy(session = lastSession, mode = lastMode))
    }

    fun press(change: KeyChange) {
        channel.trySend(DaemonEvent.Key(change))
    }

    override suspend fun configure(config: DaemonConfig) {
        configured = config
        if (ready?.ability == DaemonAbility.FULL) this.config = config
    }

    override suspend fun keep(
        session: Long,
        held: Set<String>,
    ) {
        if (ready?.session == session) this.held += held
    }

    override suspend fun arm(
        session: Long,
        turn: Long,
        target: ComboTarget,
    ) {
        if (ready?.session != session) return
        if (ready?.ability == DaemonAbility.RETURN_ONLY && target != ComboTarget.UNLOCK && target != ComboTarget.NONE) {
            return
        }
        armedSession = session
        this.turn = turn
        armed = target
    }

    override suspend fun acknowledge(id: RequestId) {
        if (ready != null) acknowledged += id
    }

    override suspend fun setFeed(feed: KeyFeed) {
        if (ready != null) this.feed = feed
    }

    override suspend fun hide(packageName: String): HideResult {
        val now = ready
        if (now?.ability != DaemonAbility.FULL || now.session != armedSession) return HideResult.NoAccess
        held += packageName
        return answer(packageName, leaves = setOf(HideResult.Gone))
    }

    override suspend fun show(
        mode: Mode,
        packageName: String,
    ): HideResult {
        if (ready?.mode != mode) return HideResult.NoAccess
        return answer(packageName, leaves = setOf(HideResult.Gone, HideResult.Done))
    }

    override suspend fun stop(force: Boolean): StopResult {
        val mode = ready?.mode ?: return StopResult.NoAnswer
        held.toList().forEach { show(mode, it) }
        if (held.isNotEmpty() && !force) return StopResult.HoldsApps(mode, held.toSet())
        held.clear()
        armed = ComboTarget.NONE
        disconnect()
        return StopResult.Stopped
    }

    private fun listensTo(
        action: TriggerAction,
        cause: TriggerCause,
    ): Boolean =
        when (cause) {
            TriggerCause.BOOT_KEY, TriggerCause.COMPUTER -> action == TriggerAction.UNLOCK
            TriggerCause.AUTO -> action == TriggerAction.LOCK && armed == ComboTarget.LOCK
            TriggerCause.COMBO -> armed == ComboTarget.BOTH || armed.name == action.name
        }

    private val ready get() = connection.value as? DaemonConnection.Ready

    private fun answer(
        packageName: String,
        leaves: Set<HideResult>,
    ): HideResult {
        val result = failures[packageName] ?: HideResult.Done
        if (result in leaves) held -= packageName
        return result
    }
}

class FakeKeyInput(
    initial: KeySource = KeySource.DAEMON,
) : KeyInput {
    override val source = MutableStateFlow(initial)
    override val keys = MutableSharedFlow<KeyChange>(extraBufferCapacity = 64)
    var feed = KeyFeed.OFF
    var muted = false

    override suspend fun setFeed(
        feed: KeyFeed,
        mute: Boolean,
    ) {
        this.feed = feed
        muted = mute
    }
}

class FakeAdbLink : AdbLink {
    var nextPair = PairResult.PAIRED
    var problem: AccessProblem? = null
    var shell: PrivilegedShell = FakeShell()

    override suspend fun pair(code: String): PairResult = nextPair

    override suspend fun <T> connected(block: suspend (PrivilegedShell) -> T): AdbResult<T> =
        problem?.let { AdbResult.Failure(it) } ?: runBlock(block)

    private suspend fun <T> runBlock(block: suspend (PrivilegedShell) -> T): AdbResult<T> =
        try {
            AdbResult.Success(block(shell))
        } catch (_: ShellLost) {
            AdbResult.Failure(AccessProblem.CONNECTION_LOST)
        }
}

class FakeShell : PrivilegedShell {
    val commands = mutableListOf<List<String>>()
    var nextResult = ShellResult(exitCode = 0, output = "")

    override suspend fun run(command: List<String>): ShellResult {
        commands += command
        return nextResult
    }
}
