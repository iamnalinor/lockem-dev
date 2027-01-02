package dev.nalinor.lockem.adb

import dev.nalinor.lockem.core.OriginalValue
import dev.nalinor.lockem.core.OriginalValues
import dev.nalinor.lockem.core.RestoreAt
import dev.nalinor.lockem.daemon.ShellResult
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException
import java.net.InetSocketAddress

/** A phone with wireless debugging, where any step can go wrong. Port numbers stand for what happens on them. */
internal class FakePhone : AdbPhone {
    override var hasWifi = true
    override var mayChangeSettings = true
    val settings = mutableMapOf<String, String?>("adb_enabled" to "1", "adb_wifi_enabled" to "1")

    /** In the order Android announces them. */
    var announced = listOf(OPEN)
    var wire = FakeWire(this)
    val wires = mutableListOf<FakeWire>()

    /** What was done, in order. */
    val done = mutableListOf<String>()
    var onChange: (String) -> Unit = {}
    var rightCode = "123456"
    var pairing: suspend () -> Unit = {}

    override fun setting(name: String): String? = settings[name]

    override fun change(
        name: String,
        value: String,
    ) {
        done += "$name=$value"
        settings[name] = value
        onChange(name)
    }

    override fun ports(service: String): Flow<InetSocketAddress> =
        flow {
            announced.forEach { emit(InetSocketAddress("127.0.0.1", it)) }
            awaitCancellation()
        }

    override suspend fun pair(
        address: InetSocketAddress,
        code: String,
    ) {
        pairing()
        if (address.port == BROKEN) throw IOException("broken")
        if (code != rightCode) throw WrongCode()
        done += "pair"
    }

    override suspend fun open(address: InetSocketAddress): AdbWire =
        when (address.port) {
            BROKEN -> {
                throw IOException("broken")
            }

            STRANGER -> {
                throw UnknownKey()
            }

            else -> {
                done += "open"
                FakeWire(this).also {
                    it.answer = wire.answer
                    wires += it
                }
            }
        }

    companion object {
        const val OPEN = 1
        const val BROKEN = 2

        /** Android has forgotten our key. */
        const val STRANGER = 3
    }
}

internal class FakeWire(
    private val phone: FakePhone,
) : AdbWire {
    override var isOpen = true
    var answer: suspend (String) -> ShellResult = { ShellResult(0, "") }

    override suspend fun run(
        line: String,
        timeoutMs: Long,
    ): ShellResult {
        if (!isOpen) throw IOException("closed")
        phone.done += line
        return answer(line)
    }

    override fun close() {
        if (isOpen) phone.done += "close"
        isOpen = false
    }
}

internal class FakeOriginals : OriginalValues {
    val saved = mutableMapOf<String, String?>()
    var diskIsFull = false

    override suspend fun change(
        key: String,
        current: String?,
        until: RestoreAt,
        apply: suspend () -> Unit,
    ): Boolean {
        if (diskIsFull) return false
        if (key !in saved) saved[key] = current
        apply()
        return true
    }

    override suspend fun saved(until: RestoreAt): Map<String, OriginalValue> =
        saved.mapValues { OriginalValue(it.value) }

    override suspend fun forget(key: String) {
        saved -= key
    }
}
