package dev.nalinor.lockem.hide

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import dev.nalinor.lockem.owner.LockemAdmin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val FLAGS = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS

class OwnerHider(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Hider {
    private val app = context.applicationContext
    private val admin = ComponentName(app, LockemAdmin::class.java)
    private val queue = Mutex()

    override suspend fun hide(packageName: String): HideResult = change(packageName, Presence.HIDDEN)

    override suspend fun show(packageName: String): HideResult = change(packageName, Presence.VISIBLE)

    override suspend fun presence(packageName: String): Presence =
        command(Presence.UNKNOWN) { inspect(it, packageName) }

    private suspend fun change(
        name: String,
        target: Presence,
    ): HideResult =
        command(HideResult.Unknown) { policy ->
            if (!policy.isDeviceOwnerApp(app.packageName)) return@command HideResult.NoAccess
            when (inspect(policy, name)) {
                target -> HideResult.Done
                Presence.GONE -> HideResult.Gone
                Presence.UNKNOWN -> HideResult.Unknown
                else -> applyAndCheck(policy, name, target)
            }
        }

    private fun applyAndCheck(
        policy: DevicePolicyManager,
        name: String,
        target: Presence,
    ): HideResult {
        val accepted = policy.setApplicationHidden(admin, name, target == Presence.HIDDEN)
        val actual = inspect(policy, name)
        return when {
            actual == Presence.GONE -> HideResult.Gone
            actual == Presence.UNKNOWN || accepted != (actual == target) -> HideResult.Unknown
            accepted -> HideResult.Done
            else -> HideResult.Failed(null)
        }
    }

    private fun inspect(
        policy: DevicePolicyManager,
        name: String,
    ): Presence {
        val info =
            try {
                app.packageManager.getApplicationInfo(name, FLAGS)
            } catch (_: PackageManager.NameNotFoundException) {
                return Presence.GONE
            }
        return when {
            info.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> Presence.GONE
            policy.isApplicationHidden(admin, name) -> Presence.HIDDEN
            else -> Presence.VISIBLE
        }
    }

    // A vendor service can throw after processing a command. Keep the debt until Android confirms.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> command(
        unknown: T,
        action: (DevicePolicyManager) -> T,
    ): T =
        withContext(NonCancellable + io) {
            queue.withLock {
                try {
                    action(checkNotNull(app.getSystemService(DevicePolicyManager::class.java)))
                } catch (_: RuntimeException) {
                    unknown
                }
            }
        }
}
