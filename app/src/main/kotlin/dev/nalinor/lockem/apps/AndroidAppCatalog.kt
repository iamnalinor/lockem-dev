package dev.nalinor.lockem.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.telecom.TelecomManager
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val FLAGS = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS

class AndroidAppCatalog(
    context: Context,
) : AppCatalog {
    private val app = context.applicationContext
    private val packages = app.packageManager
    private val entries = MutableStateFlow<List<AppEntry>?>(null)
    override val apps = entries.asStateFlow()

    /** Reload on every opening. Null on failure is different from an empty phone. */
    suspend fun refresh(): Boolean =
        withContext(Dispatchers.IO) {
            val roles = readRoles()
            entries.value =
                query {
                    packages
                        .getInstalledApplications(FLAGS)
                        .filter { it.packageName != app.packageName && it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
                        .map {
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
        withContext(Dispatchers.IO) {
            if (packageName == app.packageName) Protection.BY_NAME else classifyProtection(packageName, readRoles())
        }

    override suspend fun icon(packageName: String): Drawable? =
        withContext(Dispatchers.IO) {
            query { packages.getApplicationInfo(packageName, FLAGS).loadIcon(packages) }
        }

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
