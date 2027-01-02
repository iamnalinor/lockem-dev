package dev.nalinor.lockem.hide

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.daemon.DaemonClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Hides apps through the daemon of [mode], Light or Root, and returns only what that one owes. */
class DaemonHider(
    private val context: Context,
    private val client: DaemonClient,
    private val mode: Mode,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Hider {
    override suspend fun hide(packageName: String): HideResult = client.hide(packageName)

    override suspend fun show(packageName: String): HideResult = client.show(mode, packageName)

    override suspend fun presence(packageName: String): Presence =
        withContext(io) {
            @Suppress("TooGenericExceptionCaught") // What Android throws when its package manager is down.
            try {
                look(packageName)
            } catch (_: RuntimeException) {
                Presence.UNKNOWN
            }
        }

    private fun look(packageName: String): Presence =
        when {
            // Without this right Android says "not installed" about every app it does not show us.
            !seesAllApps() -> Presence.UNKNOWN

            find(packageName, HIDDEN_TOO)?.isInstalled != true -> Presence.GONE

            find(packageName, flags = 0)?.enabled == true -> Presence.VISIBLE

            else -> Presence.HIDDEN
        }

    private fun seesAllApps() =
        context.checkSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES) == PackageManager.PERMISSION_GRANTED

    private fun find(
        packageName: String,
        flags: Int,
    ): ApplicationInfo? =
        try {
            context.packageManager.getApplicationInfo(packageName, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

    private val ApplicationInfo.isInstalled get() = flags and ApplicationInfo.FLAG_INSTALLED != 0

    private companion object {
        const val HIDDEN_TOO = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
    }
}
