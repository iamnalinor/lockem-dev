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

    /** Pass the prompt the person confirmed. A changed list requires a fresh confirmation. */
    suspend fun signOut(
        shell: PrivilegedShell,
        confirmed: FullState.ConfirmSignOut,
    ): FullState =
        inspect(shell) { setup, state, types ->
            if (state != confirmed) return@inspect state
            withOriginal(shell, setup) { shell.removeAccounts(policy, setup, types) }
        }

    suspend fun assign(shell: PrivilegedShell): FullState =
        inspect(shell) { setup, state, _ ->
            if (state != FullState.CanAssign) return@inspect state
            withOriginal(shell, setup) {
                setup.mark(Step.ASSIGN, false)
                assignAndVerify(shell, setup)
            }
        }

    /** On every opening, including after a lost dpm reply. Null means we are not the owner. */
    suspend fun onOpen(): FullState? = files.withSetup({ it }) { if (policy.owner) restore(it) else null }

    /** Only the Continue action after a verified return. Skipping leaves the list intact. */
    suspend fun finishReturn(): Boolean = files.withSetup({ false }) { it.finishReturn() }

    /** The screen can explain why a list is missing even after the setup file was rebuilt. */
    suspend fun accountsLost(): Boolean = files.withSetup({ false }) { it.accountsLost }

    /** Recount on each refresh, including in Light. Null means we could not read the list. */
    suspend fun accounts(shell: PrivilegedShell): List<AccountReturn>? {
        val saved: List<PreviousAccount>? =
            files.withSetup({ null }) { setup ->
                setup.returning(null)
                setup.accounts
            }
        // A slow ADB command must not hold up an unlock. Recheck the list under the lock afterwards.
        val types = if (saved.isNullOrEmpty()) emptyList() else shell.readTypes()
        if (saved == null || types == null) return null
        return files.withSetup({ null }) { setup ->
            if (setup.accounts != saved) return@withSetup null
            if (saved.isNotEmpty()) setup.recount(types)
            val counts = types.groupingBy { it }.eachCount()
            val result = saved.map { AccountReturn(it.type, it.app, (counts[it.type] ?: 0) >= it.count) }
            setup.returning(result.all { it.returned })
            result
        }
    }

    private suspend fun inspect(
        shell: PrivilegedShell,
        next: suspend (SetupFile, FullState, List<String>) -> FullState,
    ): FullState =
        files.withSetup({ it }) { setup ->
            if (policy.owner) return@withSetup restore(setup)
            setup.mark(Step.CHECK, false)
            shell.blockers()?.let { return@withSetup it }
            setup.mark(Step.CHECK, true)
            val types = shell.accountTypes()
            next(setup, setup.recount(types), types)
        }

    private suspend fun withOriginal(
        shell: PrivilegedShell,
        setup: SetupFile,
        action: suspend () -> FullState,
    ): FullState {
        val saved = originals.saved(RestoreAt.RESET) ?: return FullState.Unreadable
        setup.mark(Step.BACKUP, false)
        val value = if (BACKUP in saved) saved.getValue(BACKUP).value else shell.backupEnabled()?.toString()
        var state: FullState = FullState.NotSaved
        originals.change(BACKUP, value, RestoreAt.RESET) {
            setup.mark(Step.BACKUP, true)
            state = action()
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

    private fun restore(setup: SetupFile): FullState {
        setup.noteOwner(Step.ASSIGN, true)
        val active = policy.serviceActive()
        if (!active) setup.noteOwner(Step.RESTORE, false)
        val restored = active || policy.restoreService()
        if (restored) setup.noteOwner(Step.RESTORE, true)
        return FullState.Ready(!restored)
    }
}

// Invalid JSON fields and system service failures must not look like a clean phone.
@Suppress("TooGenericExceptionCaught")
private suspend fun <T> File.withSetup(
    failure: (FullState) -> T,
    action: suspend (SetupFile) -> T,
): T =
    try {
        exclusive { action(SetupFile(this)) }
    } catch (lost: ShellLost) {
        throw lost
    } catch (_: IOException) {
        failure(FullState.NotSaved)
    } catch (_: Unreadable) {
        failure(FullState.Unreadable)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        failure(FullState.Unreadable)
    }

private suspend fun PrivilegedShell.readTypes(): List<String>? =
    try {
        accountTypes()
    } catch (_: Unreadable) {
        null
    }
