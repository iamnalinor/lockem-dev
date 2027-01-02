package dev.nalinor.lockem.daemon

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import java.lang.reflect.InvocationTargetException
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * What the daemon cannot do in C: ask Android who Lockem is, and hand it a socket. Runs through
 * `app_process` as ADB or root, from the copy the daemon made when the person trusted this Lockem, and
 * never inside the app. Everything here is Android's hidden API, which that process may call.
 *
 * The arguments and exit codes are in `daemon/src/android.h`.
 */
@SuppressLint("PrivateApi") // There is no public way, and it does not run in the app.
internal object Courier {
    private const val EXIT_FAILED = 1
    private const val EXIT_UNTRUSTED = 3
    private const val EXIT_GONE = 4
    private const val FIRST_OPTION = 2
    private const val SOCKET_OPTION = 3

    private class Refused(
        val exitCode: Int,
    ) : Exception()

    @JvmStatic
    fun main(arguments: Array<String>) {
        val exitCode =
            try {
                run(arguments)
                0
            } catch (refused: Refused) {
                refused.exitCode
            } catch (_: InvocationTargetException) {
                EXIT_FAILED
            } catch (_: ReflectiveOperationException) {
                EXIT_FAILED
            }
        System.out.flush()
        // Android's own threads would keep the process running.
        exitProcess(exitCode)
    }

    private fun run(arguments: Array<String>) {
        val packageName = arguments[1]
        val packages = Packages()
        when (arguments[0]) {
            "identity" -> {
                val app = packages.installed(packageName)
                println("${app.onlyCertificate()} ${app.installation}")
            }

            "verify" -> {
                val app = packages.installed(packageName)
                app.requireTrusted(arguments[FIRST_OPTION])
                println(app.installation)
            }

            "attach" -> {
                val socket = ParcelFileDescriptor.fromFd(arguments[SOCKET_OPTION].toInt())
                val extras = Bundle().apply { putParcelable(LinkProvider.EXTRA_SOCKET, socket) }
                link(packages, packageName, arguments[FIRST_OPTION]).call(LinkProvider.METHOD_ATTACH, extras)
            }

            "hold" -> {
                // While we hold the provider, Android neither freezes nor kills its process.
                link(packages, packageName, arguments[FIRST_OPTION]).call(LinkProvider.METHOD_HOLD, Bundle())
                while (true) Thread.sleep(Long.MAX_VALUE)
            }

            else -> {
                throw Refused(EXIT_FAILED)
            }
        }
    }

    private fun link(
        packages: Packages,
        packageName: String,
        certificate: String,
    ): Link {
        val link = Link.open(packageName + LinkProvider.AUTHORITY_SUFFIX)
        val app = packages.find(packageName)
        if (link == null) throw Refused(if (app == null) EXIT_GONE else EXIT_FAILED)
        // First who answered, then whose signature it has, and only then the socket.
        if (link.packageName != packageName || link.uid != app?.uid) throw Refused(EXIT_UNTRUSTED)
        app.requireTrusted(certificate)
        return link
    }

    /** What Android said about Lockem in one answer, so an update in between cannot mix two installations. */
    private class Installed(
        private val info: PackageInfo,
        private val app: ApplicationInfo,
    ) {
        val uid: Int get() = app.uid

        /** When it was installed, which an update does not change, and the APK. */
        val installation: String get() = "${info.firstInstallTime} ${app.sourceDir}"

        /** An APK with several signers has no single owner, so it is refused. */
        private val signers = info.signingInfo?.takeUnless { it.hasMultipleSigners() }

        fun onlyCertificate(): String =
            signers?.apkContentsSigners?.singleOrNull()?.sha256() ?: throw Refused(EXIT_UNTRUSTED)

        /** Android also accepts a new key that the old one has signed, and lists both. */
        fun requireTrusted(certificate: String) {
            val trusted = signers?.signingCertificateHistory.orEmpty().any { it.sha256() == certificate }
            if (!trusted) throw Refused(EXIT_UNTRUSTED)
        }

        private fun Signature.sha256() =
            MessageDigest.getInstance("SHA-256").digest(toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** `IPackageManager` for the main user. */
    private class Packages {
        private val service: Any =
            requireNotNull(
                Class
                    .forName("android.app.ActivityThread")
                    .getMethod("getPackageManager")
                    .invoke(null),
            )

        fun installed(packageName: String): Installed = find(packageName) ?: throw Refused(EXIT_GONE)

        /** Also a hidden or disabled one. Null when it is not installed. */
        fun find(packageName: String): Installed? {
            val flags =
                PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.MATCH_UNINSTALLED_PACKAGES or
                    PackageManager.MATCH_DISABLED_COMPONENTS
            // Android 13 made the flags long.
            val isLong = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            val type = if (isLong) Long::class.javaPrimitiveType else Int::class.javaPrimitiveType
            val value: Any = if (isLong) flags.toLong() else flags
            val info =
                service.javaClass
                    .getMethod("getPackageInfo", String::class.java, type, Int::class.javaPrimitiveType)
                    .invoke(service, packageName, value, MAIN_USER) as PackageInfo?
            val app = info?.applicationInfo?.takeIf { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
            return app?.let { Installed(info, it) }
        }
    }

    /** Lockem's [LinkProvider], started by Android if it has to be. */
    private class Link(
        private val provider: Any,
        private val info: ProviderInfo,
    ) {
        val packageName: String get() = info.packageName
        val uid: Int get() = info.applicationInfo.uid

        fun call(
            method: String,
            extras: Bundle,
        ) {
            val caller = if (Process.myUid() == Process.ROOT_UID) "root" else "com.android.shell"
            val answer =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val source = AttributionSource.Builder(Process.myUid()).setPackageName(caller).build()
                    provider.javaClass
                        .getMethod("call", AttributionSource::class.java, TEXT, TEXT, TEXT, Bundle::class.java)
                        .invoke(provider, source, info.authority, method, null, extras)
                } else {
                    provider.javaClass
                        .getMethod("call", TEXT, TEXT, TEXT, TEXT, TEXT, Bundle::class.java)
                        .invoke(provider, caller, null, info.authority, method, null, extras)
                }
            if (answer == null) throw Refused(EXIT_FAILED)
        }

        companion object {
            private val TEXT = String::class.java

            fun open(authority: String): Link? {
                val activities = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
                val holder =
                    activities.javaClass
                        .getMethod(
                            "getContentProviderExternal",
                            String::class.java,
                            Int::class.javaPrimitiveType,
                            IBinder::class.java,
                            String::class.java,
                        ).invoke(activities, authority, MAIN_USER, Binder(), "lockem")
                return holder?.let(::opened)
            }

            private fun opened(holder: Any): Link? {
                val info = holder.javaClass.getField("info").get(holder) as ProviderInfo
                return holder.javaClass
                    .getField("provider")
                    .get(holder)
                    ?.let { Link(it, info) }
            }
        }
    }

    private const val MAIN_USER = 0
}
