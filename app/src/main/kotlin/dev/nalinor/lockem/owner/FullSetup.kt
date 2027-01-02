package dev.nalinor.lockem.owner

import android.content.Context
import dev.nalinor.lockem.core.FileOriginalValues
import dev.nalinor.lockem.core.RestoreAt
import dev.nalinor.lockem.core.exclusive
import dev.nalinor.lockem.daemon.PrivilegedShell
import dev.nalinor.lockem.daemon.ShellLost
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

private const val BACKUP = "backup"

/** Call shell actions inside AdbLink.connected after pairing and trust. No shell is kept between calls. */
class FullSetup internal constructor(
    private val files: File,
    private val policy: OwnerPolicy,
) {
    constructor(context: Context) : this(context.filesDir, AndroidOwnerPolicy(context.applicationContext))

    private val originals = FileOriginalValues(files)

    /** No sign-out or assignment on screen entry. */
    suspend fun check(shell: PrivilegedShell): FullState = inspect(shell) { _, state, _ -> state }

    /** Only after the person confirms the consequences of signing out. */
    suspend fun signOut(shell: PrivilegedShell): FullState =
        inspect(shell) { setup, state, types ->
            if (state == FullState.ConfirmSignOut) shell.removeAccounts(policy, setup, types) else state
        }

    suspend fun assign(shell: PrivilegedShell): FullState =
        inspect(shell) { setup, state, _ ->
            if (state == FullState.CanAssign) appoint(shell, setup) else state
        }

    /** On every opening, including after a lost dpm reply. Null means we are not the owner. */
    suspend fun onOpen(): FullState? = operation { if (policy.owner) restore(it) else null }

    /** Recount on each refresh, including in Light. Null means we could not read the list. */
    suspend fun accounts(shell: PrivilegedShell): List<AccountReturn>? {
        var rows: List<AccountReturn>? = null
        operation { setup ->
            setup.returning(null)
            val saved = setup.accounts
            val counts = if (saved.isEmpty()) emptyMap() else shell.accountTypes().groupingBy { it }.eachCount()
            val result = saved.map { AccountReturn(it.type, it.app, (counts[it.type] ?: 0) >= it.count) }
            setup.returning(result.all { it.returned })
            rows = result
            null
        }
        return rows
    }

    private suspend fun inspect(
        shell: PrivilegedShell,
        next: suspend (SetupFile, FullState, List<String>) -> FullState,
    ): FullState =
        checkNotNull(
            operation { setup ->
                if (policy.owner) return@operation restore(setup)
                setup.mark(Step.CHECK, false)
                shell.blockers()?.let { return@operation it }
                setup.mark(Step.CHECK, true)
                val types = shell.accountTypes()
                if (types.isEmpty() && setup.interruptedRemoval) setup.mark(Step.REMOVE, true)
                val state =
                    when {
                        types.isEmpty() -> FullState.CanAssign
                        setup.interruptedRemoval -> FullState.OpenSettings
                        else -> FullState.ConfirmSignOut
                    }
                next(setup, state, types)
            },
        )

    private suspend fun appoint(
        shell: PrivilegedShell,
        setup: SetupFile,
    ): FullState {
        setup.mark(Step.BACKUP, false)
        val enabled = shell.backupEnabled()
        var state: FullState = FullState.NotSaved
        originals.change(BACKUP, enabled.toString(), RestoreAt.RESET) {
            setup.mark(Step.BACKUP, true)
            setup.mark(Step.ASSIGN, false)
            state = assignAndVerify(shell, setup)
        }
        return state
    }

    private suspend fun assignAndVerify(
        shell: PrivilegedShell,
        setup: SetupFile,
    ): FullState {
        val reply =
            try {
                shell.run(listOf("dpm", "set-device-owner", "--user", "0", policy.component))
            } catch (lost: ShellLost) {
                if (!policy.owner) throw lost
                return restore(setup)
            }
        return if (policy.owner) restore(setup) else FullState.Refused(reply.output.trim())
    }

    private suspend fun restore(setup: SetupFile): FullState {
        if (setup.restored) return FullState.Ready(false)
        setup.mark(Step.ASSIGN, true)
        val value =
            originals
                .saved(RestoreAt.RESET)
                ?.get(BACKUP)
                ?.value
                ?.toBooleanStrictOrNull()
        setup.mark(Step.RESTORE, false)
        val restored = value == false || (value == true && restoreBackup())
        if (restored) setup.mark(Step.RESTORE, true)
        return FullState.Ready(!restored)
    }

    // Some devices refuse the call with a service-specific runtime exception.
    @Suppress("TooGenericExceptionCaught")
    private fun restoreBackup(): Boolean =
        try {
            if (!policy.backup) policy.enableBackup()
            policy.backup
        } catch (_: RuntimeException) {
            false
        }

    // Invalid JSON fields and system service failures must not look like a clean phone.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun operation(action: suspend (SetupFile) -> FullState?): FullState? =
        try {
            files.exclusive { action(SetupFile(files)) }
        } catch (lost: ShellLost) {
            throw lost
        } catch (_: IOException) {
            FullState.NotSaved
        } catch (_: Unreadable) {
            FullState.Unreadable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            FullState.Unreadable
        }
}
