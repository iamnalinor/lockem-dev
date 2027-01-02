package dev.nalinor.lockem.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.coroutines.resume

/** Looks for the ports of wireless debugging in what this phone announces to the network. */
internal class PortFinder(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val manager = context.getSystemService(NsdManager::class.java)

    private sealed interface Resolved {
        /** Before Android 14 only one question at a time is allowed in the whole phone. */
        data object Busy : Resolved

        data object Failed : Resolved

        data class Found(
            val address: InetSocketAddress,
        ) : Resolved
    }

    /** Each port that is open now, possibly more than once. Never ends by itself. */
    fun find(service: String): Flow<InetSocketAddress> =
        channelFlow {
            while (true) {
                // A search sometimes stays silent while the port is announced. A new one finds it.
                withTimeoutOrNull(ROUND_MS) {
                    announced(service).mapNotNull(::resolve).collect { if (it.isOurs() && it.answers()) send(it) }
                    // The search did not start. Wait for the next round.
                    awaitCancellation()
                }
            }
        }.flowOn(io)

    private fun announced(service: String): Flow<NsdServiceInfo> =
        callbackFlow {
            var failed = false
            val listener =
                object : NsdManager.DiscoveryListener {
                    override fun onServiceFound(info: NsdServiceInfo) {
                        trySend(info)
                    }

                    override fun onServiceLost(info: NsdServiceInfo) = Unit

                    override fun onDiscoveryStarted(type: String) = Unit

                    override fun onDiscoveryStopped(type: String) = Unit

                    override fun onStartDiscoveryFailed(
                        type: String,
                        code: Int,
                    ) {
                        failed = true
                        close()
                    }

                    override fun onStopDiscoveryFailed(
                        type: String,
                        code: Int,
                    ) = Unit
                }
            manager.discoverServices(service, NsdManager.PROTOCOL_DNS_SD, listener)
            // Android throws when it is asked to stop what did not start.
            awaitClose { if (!failed) manager.stopServiceDiscovery(listener) }
        }

    private suspend fun resolve(info: NsdServiceInfo): InetSocketAddress? {
        while (true) {
            when (val answer = ask(info)) {
                is Resolved.Found -> return answer.address
                Resolved.Failed -> return null
                Resolved.Busy -> delay(BUSY_MS)
            }
        }
    }

    @Suppress("DEPRECATION") // The new way exists only since Android 14.
    private suspend fun ask(info: NsdServiceInfo): Resolved =
        suspendCancellableCoroutine { waiting ->
            manager.resolveService(
                info,
                object : NsdManager.ResolveListener {
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host
                        waiting.resume(
                            if (host == null) Resolved.Failed else Resolved.Found(InetSocketAddress(host, info.port)),
                        )
                    }

                    override fun onResolveFailed(
                        info: NsdServiceInfo,
                        code: Int,
                    ) {
                        waiting.resume(
                            if (code == NsdManager.FAILURE_ALREADY_ACTIVE) Resolved.Busy else Resolved.Failed,
                        )
                    }
                },
            )
        }

    /** Other phones in the same network announce themselves too. */
    private fun InetSocketAddress.isOurs(): Boolean = NetworkInterface.getByInetAddress(address) != null

    /** A port that was closed stays announced for a while. */
    private fun InetSocketAddress.answers(): Boolean =
        try {
            Socket().use { it.connect(this, ANSWER_MS) }
            true
        } catch (_: IOException) {
            false
        }

    private companion object {
        const val ROUND_MS = 5_000L
        const val BUSY_MS = 200L
        const val ANSWER_MS = 1_000
    }
}
