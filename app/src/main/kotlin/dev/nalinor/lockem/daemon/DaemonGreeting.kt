package dev.nalinor.lockem.daemon

import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.RequestId

internal const val SEQUENCE_MAX = 4_294_967_295L

internal val CAUSES =
    mapOf(
        "combo" to TriggerCause.COMBO,
        "auto" to TriggerCause.AUTO,
        "boot-key" to TriggerCause.BOOT_KEY,
        "computer" to TriggerCause.COMPUTER,
    )

private val MODES = mapOf("full" to Mode.FULL, "light" to Mode.LIGHT, "root" to Mode.ROOT)
private val STARTS = mapOf("app" to DaemonStart.APP, "boot" to DaemonStart.BOOT, "computer" to DaemonStart.COMPUTER)

/** Everything the daemon says before it listens: `hello`, `held` for every app, `alone`, `ready`. */
internal data class DaemonGreeting(
    val protocol: Int,
    val versionCode: Int,
    val mode: Mode,
    val start: DaemonStart,
    val held: Set<String>,
    val alone: StandaloneReturn?,
    val revision: Long,
    val hasKeys: Boolean,
) {
    override fun toString(): String = "DaemonGreeting($mode, held=${held.size})"
}

/** Returns null when the stream ends first. */
@Suppress("ReturnCount") // The stream may end at any line.
internal fun LineReader.greeting(): DaemonGreeting? {
    val hello = next()?.let(::Message) ?: return null
    if (hello.word != "hello") throw BadLine()
    hello.count(expected = 5).daemon(index = 4)
    val held = mutableSetOf<String>()
    var alone: StandaloneReturn? = null
    while (true) {
        val message = next()?.let(::Message) ?: return null
        when (message.word) {
            "held" -> held += message.count(expected = 1).packageName(0)
            "alone" -> alone = message.count(expected = 3).standaloneReturn()
            "ready" -> return greeting(hello, message.count(expected = 2), held, alone)
        }
    }
}

private fun Message.standaloneReturn() =
    StandaloneReturn(
        id = RequestId(daemon(0), number(1, 1..SEQUENCE_MAX)),
        cause = oneOf(2, CAUSES),
    )

@Suppress("MagicNumber") // Positions of the fields in `hello`.
private fun greeting(
    hello: Message,
    ready: Message,
    held: Set<String>,
    alone: StandaloneReturn?,
) = DaemonGreeting(
    protocol = hello.number(0, 0L..Int.MAX_VALUE).toInt(),
    versionCode = hello.number(1, 0L..Int.MAX_VALUE).toInt(),
    mode = hello.oneOf(2, MODES),
    start = hello.oneOf(3, STARTS),
    held = held,
    alone = alone,
    revision = ready.number(0, 0..Long.MAX_VALUE),
    hasKeys = ready.flag(1),
)
