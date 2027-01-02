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
            "signOut" -> setup.signOut(shell).toString()
            "accounts" -> {
                val row = requireNotNull(setup.accounts(shell)).single()
                "${row.packageName}=${row.returned}"
            }
            "check" -> {
                val result = setup.check(shell)
                if (result is FullState.Blocked) "owner=${result.ownerPackage}" else result.toString()
            }
            else -> error("Unexpected action")
        }
    }

    private inner class EmulatorShell : PrivilegedShell {
        override suspend fun run(command: List<String>): ShellResult {
            val pipes = uiAutomation.executeShellCommandRw("sh")
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).bufferedWriter().use { writer ->
                writer.appendLine(command.joinToString(" ") { "'${it.replace("'", "'\\''")}'" })
                writer.appendLine("echo \$?")
            }
            val lines = ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).bufferedReader().use { it.readLines() }
            return ShellResult(lines.last().toInt(), lines.dropLast(1).joinToString("\n"))
        }
    }
}
