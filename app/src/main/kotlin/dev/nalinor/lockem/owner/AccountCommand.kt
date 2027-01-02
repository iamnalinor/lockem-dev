package dev.nalinor.lockem.owner

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.os.Looper
import android.os.Process
import dev.nalinor.lockem.daemon.PrivilegedShell
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit

/** app_process entry point. No account names in argv, stdout or files. One removal per invocation. */
internal object AccountCommand {
    private const val SHELL_UID = 2000
    private const val WAIT_SECONDS = 60L

    @JvmStatic
    fun main(args: Array<String>) = execute(args.single())

    private fun execute(
        type: String,
        io: CoroutineDispatcher = Dispatchers.IO,
    ) {
        check(Process.myUid() == SHELL_UID)
        val dump = ProcessBuilder("/system/bin/dumpsys", "account").start()
        val text = dump.inputStream.bufferedReader().use { it.readText() }
        check(dump.waitFor() == 0)
        val entry = parseAccounts(text).firstOrNull { it.groupValues[2] == type } ?: return
        val manager = accountManager()
        val account = Account(entry.groupValues[1], type)
        val removed = runBlocking(io) { remove(manager, account) }
        println(if (removed) "removed" else "refused")
    }

    // Only the shell process needs a framework context. It has no application or main looper.
    @Suppress("DEPRECATION", "PrivateApi")
    private fun accountManager(): AccountManager {
        Looper.prepareMainLooper()
        val thread = Class.forName("android.app.ActivityThread")
        val instance = thread.getMethod("systemMain").invoke(null)
        val context = thread.getMethod("getSystemContext").invoke(instance) as Context
        return AccountManager.get(context)
    }

    // The shell holds REMOVE_ACCOUNTS. A request to launch an activity is not consent.
    @Suppress("MissingPermission")
    private fun remove(
        manager: AccountManager,
        account: Account,
    ): Boolean {
        val result = manager.removeAccount(account, null, null, null).getResult(WAIT_SECONDS, TimeUnit.SECONDS)
        return result.getBoolean(AccountManager.KEY_BOOLEAN_RESULT) && !result.containsKey(AccountManager.KEY_INTENT)
    }
}

internal suspend fun PrivilegedShell.removeAccounts(
    policy: OwnerPolicy,
    setup: SetupFile,
    types: List<String>,
): FullState {
    setup.remember(types, policy.authenticators())
    setup.mark(Step.REMOVE, false)
    val remaining = types.toMutableList()
    for (type in types) {
        val result = run(policy.removalCommand(type))
        remaining.remove(type)
        val actual = accountTypes()
        val expected = remaining.groupingBy { it }.eachCount()
        val confirmed = result.exitCode == 0 && result.output.trim() == "removed"
        if (!confirmed || actual.groupingBy { it }.eachCount() != expected) return FullState.OpenSettings
    }
    setup.mark(Step.REMOVE, true)
    return FullState.CanAssign
}

private fun OwnerPolicy.removalCommand(type: String) =
    listOf("env", "CLASSPATH=$apk", "app_process", "/system/bin", AccountCommand::class.java.name, type)
