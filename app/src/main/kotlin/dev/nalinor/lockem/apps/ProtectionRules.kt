package dev.nalinor.lockem.apps

import android.content.pm.ApplicationInfo

private val platform =
    setOf(
        "systemui",
        "settings",
        "shell",
        "inputdevices",
        "externalstorage",
        "documentsui",
        "mtp",
        "packageinstaller",
        "permissioncontroller",
        "managedprovisioning",
        "keychain",
        "certinstaller",
        "credentialmanager",
        "phone",
        "server.telecom",
        "emergency",
        "cellbroadcastreceiver",
        "networkstack",
        "bluetooth",
        "nfc",
        "vpndialogs",
        "location.fused",
        "vending",
        "webview",
        "launcher3",
        "updater",
    )

private val fixed =
    setOf(
        "android",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        "com.miui.home",
        "com.miui.securitycenter",
        "com.miui.securityadd",
        "com.miui.packageinstaller",
        "com.xiaomi.finddevice",
        "com.xiaomi.account",
        "com.xiaomi.market",
    )

internal fun classifyProtection(
    name: String,
    roles: Set<String>?,
): Protection {
    val suffix =
        when {
            name.startsWith("com.android.") -> name.removePrefix("com.android.")
            name.startsWith("com.google.android.") -> name.removePrefix("com.google.android.")
            else -> ""
        }
    return when {
        name in fixed || suffix in platform || suffix.startsWith("providers.") -> Protection.BY_NAME
        roles == null -> Protection.UNKNOWN
        name in roles -> Protection.BY_ROLE
        else -> Protection.NONE
    }
}

internal fun isSystemApp(flags: Int): Boolean =
    flags and ApplicationInfo.FLAG_SYSTEM != 0 && flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0

fun List<AppEntry>.selectable(showSystem: Boolean = false): List<AppEntry> =
    filter { it.protection == Protection.NONE && (showSystem || !it.system) }
