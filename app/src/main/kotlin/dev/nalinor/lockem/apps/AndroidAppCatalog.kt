package dev.nalinor.lockem.apps

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.telecom.TelecomManager
import android.webkit.WebView
import dev.nalinor.lockem.core.RecoveryPlatform
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val FLAGS = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS

class AndroidAppCatalog(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : RecoveryPlatform {
    private val app = context.applicationContext
    override val packageName: String get() = app.packageName
    private val packages = app.packageManager
    private val entries = MutableStateFlow<List<AppEntry>?>(null)
    override val apps = entries.asStateFlow()

    /** Reload on every opening. Null on failure is different from an empty phone. */
    override suspend fun refresh(): Boolean =
        withContext(io) {
            val roles = readRoles()
            entries.value =
                query {
                    packages
                        .getInstalledApplications(FLAGS)
                        .filter {
                            it.packageName != app.packageName && it.flags and ApplicationInfo.FLAG_INSTALLED != 0
                        }.map {
                            val name = it.packageName
                            AppEntry(
                                name,
                                query { it.loadLabel(packages).toString() } ?: name,
                                isSystemApp(it.flags),
                                classifyProtection(name, roles),
                            )
                        }.sortedWith(compareBy(AppEntry::system, AppEntry::label, AppEntry::packageName))
                }
            entries.value != null
        }

    override suspend fun protection(packageName: String): Protection =
        withContext(io) {
            if (packageName == app.packageName) Protection.BY_NAME else classifyProtection(packageName, readRoles())
        }

    override suspend fun icon(packageName: String): Drawable? =
        withContext(io) {
            query { packages.getApplicationInfo(packageName, FLAGS).loadIcon(packages) }
        }

    override val isOwner: Boolean
        get() {
            val policy = app.getSystemService(DevicePolicyManager::class.java)
            return query { policy?.isDeviceOwnerApp(app.packageName) } == true
        }

    override fun launcherVisible(): Boolean? =
        query {
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
            packages.queryIntentActivities(main, 0).isNotEmpty()
        }

    override fun restoreLauncher(): Boolean =
        query {
            if (launcherVisible() == false) {
                val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
                val entry = packages.queryIntentActivities(main, PackageManager.MATCH_DISABLED_COMPONENTS).single()
                packages.setComponentEnabledSetting(
                    ComponentName(app.packageName, entry.activityInfo.name),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            launcherVisible()
        } == true

    private fun readRoles(): Set<String>? =
        query {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val launcher = packages.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            val keyboard = Settings.Secure.getString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            val dialer = app.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
            val webView = WebView.getCurrentWebViewPackage()?.packageName
            buildSet {
                add(requireNotNull(launcher))
                add(requireNotNull(keyboard?.let(ComponentName::unflattenFromString)).packageName)
                add(requireNotNull(webView))
                if (dialer != null) add(dialer)
            }
        }

    // Package and role services can fail with vendor-specific runtime exceptions.
    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> query(read: () -> T): T? =
        try {
            read()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
}
