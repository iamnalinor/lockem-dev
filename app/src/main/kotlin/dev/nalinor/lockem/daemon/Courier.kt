package dev.nalinor.lockem.daemon

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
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
                val certificate = packages.onlyCertificate(packageName)
                println("$certificate ${packages.installation(packageName)}")
            }

            "verify" -> {
                val installation = packages.installation(packageName)
                packages.requireTrusted(packageName, arguments[FIRST_OPTION])
                println(installation)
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
        if (link == null) throw Refused(if (packages.app(packageName) == null) EXIT_GONE else EXIT_FAILED)
        // First who answered, then whose signature it has, and only then the socket.
        if (link.packageName != packageName) throw Refused(EXIT_UNTRUSTED)
        packages.requireTrusted(packageName, certificate)
        return link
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

        /** Also a hidden or disabled one. Null when it is not installed. */
        fun app(packageName: String): ApplicationInfo? {
            val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
            val app = invokeWithFlags("getApplicationInfo", packageName, flags) as ApplicationInfo?
            return app?.takeIf { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
        }

        /** When it was installed, which an update does not change, and the APK. */
        fun installation(packageName: String): String {
            val app = app(packageName) ?: throw Refused(EXIT_GONE)
            val info = invokeWithFlags("getPackageInfo", packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            return "${(info as PackageInfo).firstInstallTime} ${app.sourceDir}"
        }

        /** SHA-256. An APK with several signers has no single owner, so it is refused. */
        fun onlyCertificate(packageName: String): String {
            val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.MATCH_UNINSTALLED_PACKAGES
            val info = invokeWithFlags("getPackageInfo", packageName, flags) as PackageInfo?
            val signer =
                info
                    ?.signingInfo
                    ?.takeUnless { it.hasMultipleSigners() }
                    ?.apkContentsSigners
                    ?.singleOrNull()
                    ?: throw Refused(EXIT_UNTRUSTED)
            return MessageDigest
                .getInstance("SHA-256")
                .digest(signer.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }

        /** Android also accepts a new key that the old one has signed. */
        fun requireTrusted(
            packageName: String,
            certificate: String,
        ) {
            val method =
                service.javaClass.getMethod(
                    "hasSigningCertificate",
                    String::class.java,
                    ByteArray::class.java,
                    Int::class.javaPrimitiveType,
                )
            val trusted =
                method.invoke(service, packageName, certificate.hexToByteArray(), PackageManager.CERT_INPUT_SHA256)
            if (trusted != true) throw Refused(EXIT_UNTRUSTED)
        }

        /** Android 13 made the flags long. */
        private fun invokeWithFlags(
            name: String,
            packageName: String,
            flags: Int,
        ): Any? {
            val isLong = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            val type = if (isLong) Long::class.javaPrimitiveType else Int::class.javaPrimitiveType
            val value: Any = if (isLong) flags.toLong() else flags
            return service.javaClass
                .getMethod(name, String::class.java, type, Int::class.javaPrimitiveType)
                .invoke(service, packageName, value, MAIN_USER)
        }
    }

    /** Lockem's [LinkProvider], started by Android if it has to be. */
    private class Link(
        private val provider: Any,
        private val info: ProviderInfo,
    ) {
        val packageName: String get() = info.packageName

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
