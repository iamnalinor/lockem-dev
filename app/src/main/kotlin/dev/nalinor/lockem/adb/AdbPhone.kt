package dev.nalinor.lockem.adb

import dev.nalinor.lockem.daemon.ShellResult
import kotlinx.coroutines.flow.Flow
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress

/** Android does not know our key: it was never paired, or it was forgotten. */
internal class UnknownKey : IOException()

/** The other side refused the code. */
internal class WrongCode : IOException()

/**
 * What [WirelessAdb] needs from Android and the ADB library. Tests put their own in its place, because
 * an emulator cannot break a connection at a chosen moment.
 */
internal interface AdbPhone {
    val hasWifi: Boolean

    /** Android gives the permission only to ADB, so it is missing until the first connection. */
    val mayChangeSettings: Boolean

    /** A global setting. Null when there is none. */
    fun setting(name: String): String?

    fun change(
        name: String,
        value: String,
    )

    /** Ports of this phone that accept a connection, as they are found. Ends only when it is cancelled. */
    fun ports(service: String): Flow<InetSocketAddress>

    /** Throws [WrongCode], or another [IOException] when the connection breaks. */
    suspend fun pair(
        address: InetSocketAddress,
        code: String,
    )

    /** Throws [UnknownKey], or another [IOException] when the connection breaks. */
    suspend fun open(address: InetSocketAddress): AdbWire
}

/** One connection to ADB. */
internal interface AdbWire : Closeable {
    val isOpen: Boolean

    /** A line for the shell. Throws [IOException] when the connection breaks or time is up. */
    suspend fun run(
        line: String,
        timeoutMs: Long,
    ): ShellResult
}
