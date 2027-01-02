package dev.nalinor.lockem.fake

import dev.nalinor.lockem.adb.AdbLink
import dev.nalinor.lockem.adb.AdbResult
import dev.nalinor.lockem.adb.PairResult
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.core.KeyFeed
import dev.nalinor.lockem.core.KeyInput
import dev.nalinor.lockem.core.KeySource
import dev.nalinor.lockem.daemon.AccessProblem
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.DaemonClient
import dev.nalinor.lockem.daemon.DaemonConfig
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.daemon.DaemonEvent
import dev.nalinor.lockem.daemon.PrivilegedShell
import dev.nalinor.lockem.daemon.ShellResult
import dev.nalinor.lockem.hide.HideResult
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** Keeps the last call of each kind. Emit into [events] to play the daemon. */
class FakeDaemonClient(
    initial: DaemonConnection = DaemonConnection.Off(),
) : DaemonClient {
    override val connection = MutableStateFlow(initial)
    override val events = MutableSharedFlow<DaemonEvent>(extraBufferCapacity = 64)
    var config: DaemonConfig? = null
    var armed = ComboTarget.NONE
    var feed = KeyFeed.OFF
    var acknowledged: DaemonEvent.Trigger? = null
    var nextResult: HideResult = HideResult.Done

    override suspend fun configure(config: DaemonConfig) {
        this.config = config
    }

    override suspend fun arm(target: ComboTarget) {
        armed = target
    }

    override suspend fun acknowledge(trigger: DaemonEvent.Trigger) {
        acknowledged = trigger
    }

    override suspend fun setFeed(feed: KeyFeed) {
        this.feed = feed
    }

    override suspend fun hide(packageName: String): HideResult = nextResult

    override suspend fun show(packageName: String): HideResult = nextResult

    override suspend fun stop(force: Boolean): Boolean {
        connection.value = DaemonConnection.Off()
        return true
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
        problem?.let { AdbResult.Failure(it) } ?: AdbResult.Success(block(shell))
}

class FakeShell : PrivilegedShell {
    val commands = mutableListOf<List<String>>()
    var nextResult = ShellResult(exitCode = 0, output = "")

    override suspend fun run(command: List<String>): ShellResult {
        commands += command
        return nextResult
    }
}
