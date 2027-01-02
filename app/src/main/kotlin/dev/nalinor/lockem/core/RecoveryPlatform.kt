package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.AppCatalog

/** Android facts and recovery operations, independent of the daemon's access. */
interface RecoveryPlatform : AppCatalog {
    val packageName: String
    val isOwner: Boolean

    suspend fun refresh(): Boolean

    fun launcherVisible(): Boolean?

    fun restoreLauncher(): Boolean
}
