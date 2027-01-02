package dev.nalinor.lockem.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dev.nalinor.lockem.R
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.core.OriginalValues
import dev.nalinor.lockem.daemon.DaemonClient
import dev.nalinor.lockem.daemon.DaemonKeeper
import dev.nalinor.lockem.daemon.DaemonProgram
import dev.nalinor.lockem.daemon.DaemonStarter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Everything about ADB in one process. [context] and [scope] are the application's. */
class AdbAccess(
    context: Context,
    originals: OriginalValues,
    client: DaemonClient,
    internal val scope: CoroutineScope,
    /** The mode that needs ADB now: Full, Light or null. */
    mode: () -> Mode?,
) {
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private val phone = AndroidAdbPhone(context, context.getString(R.string.system_name))
    val link: AdbLink =
        WirelessAdb(phone, originals, context.packageName)
    val starter: DaemonStarter = AdbDaemonStarter(link, { DaemonProgram.path(context) }, context.packageName, mode)
    val keeper: DaemonKeeper = DaemonKeeper(client, starter, mode)
    val pairing: PairingNotification = PairingNotification(context, link, scope)

    /** Once for a process, when it starts. */
    fun start() {
        current = this
        scope.launch { keeper.run() }
        var isNew = !phone.hasWifi
        networks.registerNetworkCallback(
            wifi(),
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // Android reports the Wi-Fi that is already there too. The keeper has begun without it.
                    if (isNew) keeper.wakeUp()
                    isNew = true
                }
            },
        )
    }

    companion object {
        /** For receivers and jobs, which Android creates by itself. Null before the setup. */
        @Volatile
        internal var current: AdbAccess? = null
            private set

        /** Any Wi-Fi: ADB needs no internet. */
        internal fun wifi(): NetworkRequest =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
    }
}
