package dev.nalinor.lockem.adb

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import dev.nalinor.lockem.daemon.ShellResult
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbConnection
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.PairingConnectionCtx
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/** [AdbPhone] on a real phone, through libadb. */
internal class AndroidAdbPhone(
    private val context: Context,
    /** How Android calls this key in the list of paired devices. */
    private val deviceName: String,
) : AdbPhone {
    /** Loaded once: the library keeps the first key it gets for as long as the process lives. */
    private val key by lazy { AdbKeyFile(File(context.filesDir, "adb")).load() }

    private val ports = PortFinder(context)

    override val hasWifi: Boolean
        @Suppress("DEPRECATION") // There is no other way to ask about all networks without waiting for an answer.
        get() {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            return manager.allNetworks.any {
                manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }

    override val mayChangeSettings: Boolean
        get() =
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED

    override fun setting(name: String): String? = Settings.Global.getString(context.contentResolver, name)

    override fun change(
        name: String,
        value: String,
    ) {
        Settings.Global.putString(context.contentResolver, name, value)
    }

    override fun ports(service: String): Flow<InetSocketAddress> = ports.find(service)

    override suspend fun pair(
        address: InetSocketAddress,
        code: String,
    ) {
        val pairing =
            PairingConnectionCtx(
                address.address.hostAddress.orEmpty(),
                address.port,
                code.toByteArray(),
                key.private,
                key.certificate,
                deviceName,
            )
        blocking(PAIR_MS, pairing::closeAnyway) {
            try {
                pairing.start()
            } catch (error: IOException) {
                // Nothing else tells a wrong code: Android hangs up when it cannot read our answer.
                throw if (error.meansWrongCode()) WrongCode() else error
            } finally {
                pairing.closeAnyway()
            }
        }
    }

    override suspend fun open(address: InetSocketAddress): AdbWire {
        val connection =
            blocking(CONNECT_MS, {}) {
                AdbConnection.create(
                    address.address.hostAddress.orEmpty(),
                    address.port,
                    key.private,
                    key.certificate,
                    Build.VERSION.SDK_INT,
                )
            }
        connection.setDeviceName(deviceName)
        var connected = false
        try {
            connected = blocking(CONNECT_MS + SPARE_MS, connection::close) { connection.start() }
        } finally {
            if (!connected) connection.close()
        }
        if (!connected) throw IOException("no answer")
        return LibAdbWire(connection)
    }

    private fun AdbConnection.start(): Boolean =
        try {
            connect(CONNECT_MS, TimeUnit.MILLISECONDS, true)
        } catch (_: AdbPairingRequiredException) {
            throw UnknownKey()
        } catch (_: AdbAuthenticationFailedException) {
            throw UnknownKey()
        }

    private companion object {
        const val PAIR_MS = 15_000L
        const val CONNECT_MS = 10_000L
        const val SPARE_MS = 1_000L
    }
}

private class LibAdbWire(
    private val connection: AdbConnection,
) : AdbWire {
    override val isOpen: Boolean get() = connection.isConnectionEstablished

    override suspend fun run(
        line: String,
        timeoutMs: Long,
    ): ShellResult =
        blocking(timeoutMs, connection::close) {
            val stream =
                try {
                    connection.open("shell:" + withEnding(line))
                } catch (error: AdbPairingRequiredException) {
                    throw IOException(error)
                }
            val output = ByteArrayOutputStream()
            val part = ByteArray(connection.maxData)
            var result: ShellResult? = null
            // Only the ending is trusted: the library waits forever for the end of a stream that Android
            // has closed before the last part was read.
            while (result == null) {
                val size = stream.read(part, 0, part.size)
                if (size < 0) throw IOException("no ending")
                output.write(part, 0, size)
                result = parseEnding(output.toString(Charsets.UTF_8.name()))
            }
            result
        }

    override fun close() = connection.close()
}

private val threads = threadsOn()

private fun threadsOn(io: CoroutineDispatcher = Dispatchers.IO) = CoroutineScope(SupervisorJob() + io)

/**
 * Runs code of the library, which does not listen to cancellation. When time is up or the caller is
 * cancelled, [close] breaks the connection, and the thread ends by itself a little later.
 */
private suspend fun <T : Any> blocking(
    timeoutMs: Long,
    close: () -> Unit,
    code: () -> T,
): T {
    val work = threads.async { code() }
    var done = false
    try {
        val result = withTimeoutOrNull(timeoutMs.milliseconds) { work.await() } ?: throw IOException("time is up")
        done = true
        return result
    } finally {
        if (!done) {
            work.cancel()
            threads.launch { close() }
        }
    }
}

private fun IOException.meansWrongCode(): Boolean =
    this is EOFException || (this is SocketException && this !is ConnectException) || message == PEER_INFO

/** What the library says when the answer of Android cannot be read with our code. */
private const val PEER_INFO = "Could not exchange peer info."

@Suppress("TooGenericExceptionCaught") // The library fails on what it has not opened yet.
private fun PairingConnectionCtx.closeAnyway() =
    try {
        close()
    } catch (_: NullPointerException) {
        // Nothing was open.
    }
