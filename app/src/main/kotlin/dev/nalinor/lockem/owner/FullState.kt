package dev.nalinor.lockem.owner

import dev.nalinor.lockem.R

enum class Obstacle { PRIVATE_SPACE, WORK_PROFILE, CLONE, OTHER_USER, OTHER_OWNER }

sealed interface FullState {
    data class Blocked(
        val reasons: Set<Obstacle>,
        val ownerPackage: String?,
    ) : FullState {
        override fun toString(): String = "Blocked"
    }

    data class ConfirmSignOut(
        val counts: Map<String, Int>,
    ) : FullState {
        override fun toString(): String = "ConfirmSignOut"
    }

    data object OpenSettings : FullState

    data object CanAssign : FullState

    data object NotSaved : FullState

    data object Unreadable : FullState

    data class Refused(
        val message: String,
    ) : FullState {
        override fun toString(): String = "Refused"
    }

    /** Owner only. The daemon, Accessibility and battery settings are separate setup steps. */
    data class Ready(
        val retryBackup: Boolean,
    ) : FullState {
        val warning get() = if (retryBackup) R.string.full_backup_retry else null
    }
}

data class AccountReturn(
    val type: String,
    val packageName: String,
    val returned: Boolean,
) {
    override fun toString(): String = "AccountReturn"
}
