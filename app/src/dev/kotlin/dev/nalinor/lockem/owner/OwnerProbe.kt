package dev.nalinor.lockem.owner

import android.app.Instrumentation
import android.os.Bundle
import android.os.ParcelFileDescriptor
import dev.nalinor.lockem.daemon.PrivilegedShell
import dev.nalinor.lockem.daemon.ShellResult
import dev.nalinor.lockem.hide.OwnerHider
import kotlinx.coroutines.runBlocking

/** The emulator invokes one action in a fresh dev process. No test receiver in the app. */
class OwnerProbe : Instrumentation() {
    private lateinit var action: String

    override fun onCreate(arguments: Bundle) {
        action = requireNotNull(arguments.getString("action"))
        start()
    }

    override fun onStart() {
        val result = runBlocking { probe() }
        finish(0, Bundle().apply { putString("result", result) })
    }

    private suspend fun probe(): String {
        val hider = OwnerHider(targetContext)
        val plain = "lockem.test.plain"
        return when (action) {
            "hide" -> hider.hide(plain).toString()
            "show" -> hider.show(plain).toString()
            "presence" -> hider.presence(plain).name
            "missing" -> hider.presence("lockem.test.missing").name
            else -> setupAction()
        }
    }

    private suspend fun setupAction(): String {
        val setup = FullSetup(targetContext)
        val shell = EmulatorShell()
        return when (action) {
            "signOut" -> signOut(setup, shell)
            "accounts" -> account(requireNotNull(setup.accounts(shell)).single())
            "check" -> status(setup.check(shell))
            "assign" -> status(setup.assign(shell))
            "open" -> setup.onOpen().toString()
            "service" -> AndroidOwnerPolicy(targetContext).backup.toString()
            "finish" -> setup.finishReturn().toString()
            "count" -> requireNotNull(setup.accounts(shell)).size.toString()
            else -> error("Unexpected action")
        }
    }

    private suspend fun signOut(
        setup: FullSetup,
        shell: EmulatorShell,
    ): String {
        val prompt = setup.check(shell) as FullState.ConfirmSignOut
        return "${setup.signOut(shell, prompt)}/${shell.removal}"
    }

    private fun account(row: AccountReturn) = "${row.packageName}=${row.returned}"

    private fun status(state: FullState): String =
        if (state is FullState.Blocked) "owner=${state.ownerPackage}" else state.toString()

    // API 30 exposes stdout only. The test commands have fixed, whitespace-free arguments and
    // require positive evidence on stdout as well as a fresh query of the resulting state.
    private inner class EmulatorShell : PrivilegedShell {
        var removal = "missing"
            private set

        override suspend fun run(command: List<String>): ShellResult {
            check(command.none { it.any(Char::isWhitespace) })
            val pipe = uiAutomation.executeShellCommand(command.joinToString(" "))
            val output = ParcelFileDescriptor.AutoCloseInputStream(pipe).bufferedReader().use { it.readText() }
            if (command.first() == "env" && output.trim() in setOf("removed", "refused")) removal = output.trim()
            return ShellResult(if (output.isBlank()) 1 else 0, output)
        }
    }
}
