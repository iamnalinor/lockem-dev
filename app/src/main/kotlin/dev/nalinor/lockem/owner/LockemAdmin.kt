package dev.nalinor.lockem.owner

import android.accounts.AccountManager
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context

class LockemAdmin : DeviceAdminReceiver()

internal interface OwnerPolicy {
    val component: String
    val apk: String
    val owner: Boolean
    val backup: Boolean

    fun authenticators(): Map<String, String>

    fun enableBackup()
}

internal class AndroidOwnerPolicy(
    private val app: Context,
) : OwnerPolicy {
    private val admin = ComponentName(app, LockemAdmin::class.java)
    private val policy get() = checkNotNull(app.getSystemService(DevicePolicyManager::class.java))
    override val component = admin.flattenToString()
    override val apk: String get() = app.packageCodePath
    override val owner: Boolean get() = policy.isDeviceOwnerApp(app.packageName)
    override val backup: Boolean get() = policy.isBackupServiceEnabled(admin)

    override fun authenticators(): Map<String, String> =
        AccountManager.get(app).authenticatorTypes.associate { it.type to it.packageName }

    override fun enableBackup() {
        policy.setBackupServiceEnabled(admin, true)
    }
}

// Policy calls can fail with vendor-specific runtime exceptions. Check the service again on open.
@Suppress("TooGenericExceptionCaught")
internal fun OwnerPolicy.serviceActive(): Boolean =
    try {
        backup
    } catch (_: RuntimeException) {
        false
    }

// The owner's ban is independent of the user's backup preference, including when that was off.
@Suppress("TooGenericExceptionCaught")
internal fun OwnerPolicy.restoreService(): Boolean =
    try {
        enableBackup()
        backup
    } catch (_: RuntimeException) {
        false
    }
