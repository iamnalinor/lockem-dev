package dev.nalinor.lockem.owner

import dev.nalinor.lockem.core.FileOriginalValues
import dev.nalinor.lockem.core.OriginalValue
import dev.nalinor.lockem.core.RestoreAt
import dev.nalinor.lockem.core.StateFile
import dev.nalinor.lockem.daemon.PrivilegedShell
import dev.nalinor.lockem.daemon.ShellLost
import dev.nalinor.lockem.daemon.ShellResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.WRITE

class FullSetupTest {
    @TempDir
    lateinit var files: File

    private val phone = Phone()

    private fun reopen() = FullSetup(files, phone)

    @Test
    fun eachBlockerStopsSignOutEvenIfItAppearedAfterConfirmation() =
        runBlocking<Unit> {
            phone.types += "mail"
            val profiles =
                mapOf(
                    "profile.PRIVATE" to Obstacle.PRIVATE_SPACE,
                    "profile.MANAGED" to Obstacle.WORK_PROFILE,
                    "profile.CLONE" to Obstacle.CLONE,
                    "full.SECONDARY" to Obstacle.OTHER_USER,
                )
            for ((type, reason) in profiles) {
                phone.users = ""
                val prompt = reopen().check(phone) as FullState.ConfirmSignOut
                assertEquals(mapOf("mail" to 1), prompt.counts)
                phone.users = "UserInfo{10:Extra:10} serialNo=10\n    Type: android.os.usertype.$type"
                assertEquals(FullState.Blocked(setOf(reason), null), reopen().signOut(phone, prompt))
            }
            phone.other = "Device Owner:\n    admin=ComponentInfo{corp.owner/.Admin}"
            val both = setOf(Obstacle.OTHER_USER, Obstacle.OTHER_OWNER)
            assertEquals(FullState.Blocked(both, "corp.owner"), reopen().assign(phone))
            assertTrue(phone.changes.isEmpty())
        }

    @Test
    fun unreadableAnswersNeverMeanNoProfilesOrNoAccounts() =
        runBlocking<Unit> {
            phone.types += "mail"
            for (service in listOf("device_policy", "user", "account")) {
                phone.broken = service
                assertEquals(FullState.Unreadable, confirmAndSignOut())
            }
            assertTrue(phone.changes.isEmpty())
        }

    @Test
    fun failureToSaveEitherListOrOriginalPreventsTheCorrespondingAction() =
        runBlocking<Unit> {
            phone.types += "mail"
            assertTrue(reopen().check(phone) is FullState.ConfirmSignOut)
            files.resolve("setup.new").mkdir()
            assertEquals(FullState.NotSaved, confirmAndSignOut())
            assertTrue(phone.changes.isEmpty())
            files.resolve("setup.new").delete()
            files.resolve("original.new").mkdir()
            assertEquals(FullState.NotSaved, confirmAndSignOut())
            assertTrue(phone.changes.isEmpty())
            phone.types.clear()
            assertEquals(FullState.NotSaved, reopen().assign(phone))
            assertTrue(phone.changes.isEmpty())
            files.resolve("original.new").delete()
            assertEquals(FullState.Ready(false), reopen().assign(phone))
        }

    @Test
    fun refusalStopsTheBatchAndKeepsTheListForLightWithoutNames() =
        runBlocking<Unit> {
            phone.types += listOf("mail", "chat", "calendar")
            phone.refuse = "chat"
            assertEquals(FullState.OpenSettings, confirmAndSignOut())
            assertEquals(FullState.OpenSettings, reopen().check(phone))
            assertEquals(FullState.OpenSettings, reopen().assign(phone))
            assertEquals(listOf("mail", "chat"), phone.changes)
            assertEquals(listOf("chat", "calendar"), phone.types)
            assertFalse(files.resolve("setup").readText().contains("private-name"))
            phone.types.clear()
            assertEquals(FullState.CanAssign, reopen().check(phone))
            phone.types += "chat"
            val expected =
                listOf(
                    AccountReturn("mail", "app.mail", false),
                    AccountReturn("chat", "app.chat", true),
                    AccountReturn("calendar", "app.calendar", false),
                )
            assertEquals(expected, reopen().accounts(phone))
            phone.types += listOf("mail", "calendar")
            assertTrue(requireNotNull(reopen().accounts(phone)).all { it.returned })
        }

    @Test
    fun lostSignOutResponseIsRecountedWithoutRemovingAnythingElse() =
        runBlocking<Unit> {
            phone.types += listOf("mail", "mail")
            phone.disconnect = "mail"
            assertLost { confirmAndSignOut() }
            assertTrue(reopen().check(phone) is FullState.ConfirmSignOut)
            assertEquals(listOf("mail"), phone.changes)
            assertEquals(listOf(AccountReturn("mail", "app.mail", false)), reopen().accounts(phone))
            phone.types.clear()
            assertEquals(FullState.CanAssign, reopen().check(phone))
        }

    @Test
    fun assignmentChecksAccountsAgainAndShowsTheActualRefusal() =
        runBlocking<Unit> {
            assertEquals(FullState.CanAssign, reopen().check(phone))
            assertEquals(emptyList<AccountReturn>(), reopen().accounts(phone))
            phone.types += "chat"
            assertTrue(reopen().assign(phone) is FullState.ConfirmSignOut)
            assertTrue(phone.changes.isEmpty())
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            phone.refuse = "owner"
            assertEquals(FullState.Refused("Android refused"), reopen().assign(phone))
            assertFalse(phone.owner)
            assertEquals(listOf(AccountReturn("chat", "app.chat", false)), reopen().accounts(phone))
            phone.refuse = null
            assertEquals(FullState.Ready(false), reopen().assign(phone))
        }

    @Test
    fun lostOwnerResponseBeforeAndAfterAndroidAccepts() =
        runBlocking<Unit> {
            phone.disconnect = "before"
            assertLost { reopen().assign(phone) }
            assertNull(reopen().onOpen())
            assertEquals(
                mapOf("backup" to OriginalValue("true")),
                FileOriginalValues(files).saved(RestoreAt.RESET),
            )
            phone.disconnect = "after"
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            assertTrue(phone.backup)
            assertEquals(FullState.Ready(false), reopen().onOpen())
            assertEquals(listOf("owner", "restore"), phone.changes)
        }

    @Test
    fun ownerSurvivesProcessDeathAndBackupRefusalIsRetriedWithoutAdb() =
        runBlocking<Unit> {
            phone.onOwner = { throw InterruptedException() }
            try {
                reopen().assign(phone)
                error("Did not reach owner command")
            } catch (_: InterruptedException) {
                assertTrue(phone.owner)
            }
            phone.refuse = "restore"
            assertEquals(FullState.Ready(true), reopen().onOpen())
            assertFalse(phone.backup)
            phone.refuse = null
            assertEquals(FullState.Ready(false), reopen().onOpen())
            assertTrue(phone.backup)
            assertEquals(listOf("owner", "restore", "restore"), phone.changes)
        }

    @Test
    fun disabledBackupStaysDisabledAndUnrelatedSetupFieldsSurvive() =
        runBlocking<Unit> {
            StateFile(files, "setup").write("""{"version":1,"screen":"intro"}""")
            phone.userBackup = false
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            assertEquals(FullState.Ready(false), reopen().onOpen())
            assertTrue(files.resolve("setup").readText().contains("intro"))
            assertEquals(listOf("owner", "restore"), phone.changes)
            assertTrue(phone.backup)
            assertFalse(phone.userBackup)
            assertEquals(mapOf("backup" to OriginalValue("false")), FileOriginalValues(files).saved(RestoreAt.RESET))
            phone.owner = false
            assertNull(reopen().onOpen())
        }

    @Test
    fun lostReadDuringChecksAndAfterLastRemovalDoesNotTrustTheMarker() =
        runBlocking<Unit> {
            phone.types += "chat"
            for (service in listOf("user", "device_policy", "account")) {
                phone.disconnect = service
                assertLost { confirmAndSignOut() }
                assertTrue(phone.changes.isEmpty())
            }
            phone.disconnect = "backup"
            assertLost { confirmAndSignOut() }
            assertTrue(phone.changes.isEmpty())
            phone.disconnect = "chat"
            assertLost { confirmAndSignOut() }
            assertEquals(listOf("chat"), phone.changes)
            phone.disconnect = null
            assertEquals(FullState.CanAssign, reopen().check(phone))
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            assertEquals(listOf(AccountReturn("chat", "app.chat", false)), reopen().accounts(phone))
        }

    @Test
    fun deathAfterEnablingBackupDoesNotEnableItTwice() =
        runBlocking<Unit> {
            phone.onEnable = { throw InterruptedException() }
            try {
                reopen().assign(phone)
                error("Did not reach backup")
            } catch (_: InterruptedException) {
                assertTrue(phone.backup)
            }
            assertEquals(FullState.Ready(false), reopen().onOpen())
            assertEquals(listOf("owner", "restore"), phone.changes)
        }

    @Test
    fun staleSuccessCannotAdvancePastAnAccountOrAnUnverifiedOwner() =
        runBlocking<Unit> {
            phone.types += "mail"
            phone.stale = true
            assertEquals(FullState.OpenSettings, confirmAndSignOut())
            phone.types.clear()
            assertEquals(FullState.Refused("Success"), reopen().assign(phone))
            assertNull(reopen().onOpen())
        }

    @Test
    fun aSecondSignOutMustNotDiscardTheEarlierReturnList() =
        runBlocking<Unit> {
            phone.types += listOf("chat", "mail")
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            phone.types += "chat"
            assertTrue(reopen().check(phone) is FullState.ConfirmSignOut)
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            val expected = listOf(AccountReturn("chat", "app.chat", false), AccountReturn("mail", "app.mail", false))
            assertEquals(expected, reopen().accounts(phone))
        }

    @Test
    fun reassignmentAfterDevRevocationMustRestoreBackupAgain() =
        runBlocking<Unit> {
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            phone.owner = false
            assertNull(reopen().onOpen())
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            assertTrue(phone.backup)
            assertEquals(listOf("owner", "restore", "owner", "restore"), phone.changes)
        }

    @Test
    fun originalPrecedesRemovalAndSurvivesSignOutChangingTheSetting() =
        runBlocking<Unit> {
            phone.types += "chat"
            phone.afterRemoval = { phone.userBackup = false }
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            assertEquals(mapOf("backup" to OriginalValue("true")), FileOriginalValues(files).saved(RestoreAt.RESET))
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            assertEquals(mapOf("backup" to OriginalValue("true")), FileOriginalValues(files).saved(RestoreAt.RESET))
            assertFalse(phone.userBackup)
        }

    @Test
    fun unavailableBackupIsRecordedAsUnknownButDoesNotBlockFull() =
        runBlocking<Unit> {
            phone.broken = "backup"
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            assertTrue(phone.backup)
            assertEquals(mapOf("backup" to OriginalValue(null)), FileOriginalValues(files).saved(RestoreAt.RESET))
        }

    @Test
    fun damagedOriginalIsNotReportedAsLowSpace() =
        runBlocking<Unit> {
            files.resolve("original").writeText("broken")
            files.resolve("original.old").writeText("broken")
            assertEquals(FullState.Unreadable, reopen().assign(phone))
            phone.types += "mail"
            assertEquals(FullState.Unreadable, confirmAndSignOut())
            assertTrue(phone.changes.isEmpty())
        }

    @Test
    fun previouslyRestoredOwnerRechecksPolicyEvenWithNoWritableSetup() =
        runBlocking<Unit> {
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            phone.backup = false
            files.resolve("setup.new").mkdir()
            assertEquals(FullState.Ready(false), reopen().onOpen())
            assertTrue(phone.backup)
        }

    @Test
    fun ownerDoesNotNeedSetupWritesToLiftBackupBan() =
        runBlocking<Unit> {
            phone.owner = true
            phone.backup = false
            files.resolve("setup.new").mkdir()
            assertEquals(FullState.Ready(false), reopen().onOpen())
            assertTrue(phone.backup)
        }

    @Test
    fun damagedSetupDoesNotTrapEnrollmentOrAnExistingOwner() =
        runBlocking<Unit> {
            corruptSetup()
            assertEquals(FullState.CanAssign, reopen().check(phone))
            assertTrue(reopen().accountsLost())
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            corruptSetup()
            phone.backup = false
            assertEquals(FullState.Ready(false), reopen().onOpen())
            assertTrue(phone.backup)
        }

    private fun corruptSetup() {
        files.resolve("setup").writeText("broken")
        files.resolve("setup.old").writeText("broken")
    }

    @Test
    fun disconnectionBeforeFirstRemovalDoesNotImplyRefusal() =
        runBlocking<Unit> {
            phone.types += "chat"
            phone.disconnect = "beforeRemoval"
            assertLost { confirmAndSignOut() }
            assertTrue(phone.changes.isEmpty())
            phone.disconnect = null
            assertTrue(reopen().check(phone) is FullState.ConfirmSignOut)
            assertEquals(FullState.CanAssign, confirmAndSignOut())
        }

    @Test
    fun refusalExpiresWhenThatTypeDisappearsEvenIfOthersRemain() =
        runBlocking<Unit> {
            phone.types += listOf("chat", "mail")
            phone.refuse = "chat"
            assertEquals(FullState.OpenSettings, confirmAndSignOut())
            phone.types.remove("chat")
            reopen().accounts(phone)
            phone.types += "chat"
            assertTrue(reopen().check(phone) is FullState.ConfirmSignOut)
            phone.refuse = null
            assertEquals(FullState.CanAssign, confirmAndSignOut())
        }

    @Test
    fun simultaneousRemovalsAreNotARefusalAndNewTypesNeedConsent() =
        runBlocking<Unit> {
            phone.types += listOf("mail", "mail")
            phone.afterRemoval = {
                phone.types.clear()
                phone.types += "new"
            }
            assertTrue(confirmAndSignOut() is FullState.ConfirmSignOut)
            assertEquals(listOf("mail"), phone.changes)
            assertEquals(listOf("new"), phone.types)
        }

    @Test
    fun countWinsOverCommandOutputAndBmgrIgnoresSeparateWarnings() =
        runBlocking<Unit> {
            phone.types += "mail"
            phone.noise = true
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            assertEquals(FullState.Ready(false), reopen().assign(phone))
            assertEquals(mapOf("backup" to OriginalValue("true")), FileOriginalValues(files).saved(RestoreAt.RESET))
        }

    @Test
    fun missingAuthenticatorGoesToAccountSettings() =
        runBlocking<Unit> {
            phone.types += "mail"
            phone.broken = "authenticator"
            assertEquals(FullState.OpenSettings, confirmAndSignOut())
            assertTrue(phone.changes.isEmpty())
            assertEquals(listOf(AccountReturn("mail", "", true)), reopen().accounts(phone))
        }

    @Test
    fun accountRefreshDoesNotHoldTheLockNeededToUnlockApps() =
        runBlocking<Unit> {
            phone.types += "chat"
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            val shell =
                object : PrivilegedShell {
                    override suspend fun run(command: List<String>): ShellResult {
                        FileChannel.open(files.resolve("operation").toPath(), WRITE).use { channel ->
                            requireNotNull(channel.tryLock()).release()
                        }
                        return phone.run(command)
                    }
                }
            assertEquals(listOf(AccountReturn("chat", "app.chat", false)), reopen().accounts(shell))
        }

    @Test
    fun aNewAccountAfterThePromptNeedsAnotherConfirmation() =
        runBlocking<Unit> {
            phone.types += "mail"
            val setup = reopen()
            val prompt = setup.check(phone) as FullState.ConfirmSignOut
            assertEquals(mapOf("mail" to 1), prompt.counts)
            phone.types += "chat"
            val revised = setup.signOut(phone, prompt) as FullState.ConfirmSignOut
            assertEquals(mapOf("mail" to 1, "chat" to 1), revised.counts)
            assertTrue(phone.changes.isEmpty())
        }

    @Test
    fun finishReturnRequiresConfirmationAndADurableRecount() =
        runBlocking<Unit> {
            phone.types += "chat"
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            assertFalse(reopen().finishReturn())
            assertEquals(listOf(AccountReturn("chat", "app.chat", false)), reopen().accounts(phone))
            assertFalse(reopen().finishReturn())
            phone.types += "chat"
            assertEquals(listOf(AccountReturn("chat", "app.chat", true)), reopen().accounts(phone))
            files.resolve("setup.new").mkdir()
            assertFalse(reopen().finishReturn())
            files.resolve("setup.new").delete()
            assertEquals(listOf(AccountReturn("chat", "app.chat", true)), reopen().accounts(phone))
            assertTrue(reopen().finishReturn())
            phone.types.clear()
            assertEquals(emptyList<AccountReturn>(), reopen().accounts(phone))
        }

    @Test
    fun unusableFullFieldsRecoverFromOldOrReportLoss() =
        runBlocking<Unit> {
            phone.types += "chat"
            assertEquals(FullState.CanAssign, confirmAndSignOut())
            val file = StateFile(files, "setup")
            assertTrue(file.write("""{"version":1,"full":{"steps":[]}}"""))
            assertFalse(reopen().accountsLost())
            assertEquals(listOf(AccountReturn("chat", "app.chat", false)), reopen().accounts(phone))
            corruptSetup()
            assertTrue(reopen().accountsLost())
            assertEquals(FullState.CanAssign, reopen().check(phone))
            assertTrue(reopen().accountsLost())
        }

    private suspend fun confirmAndSignOut(): FullState {
        val setup = reopen()
        val state = setup.check(phone)
        return if (state is FullState.ConfirmSignOut) setup.signOut(phone, state) else state
    }

    private suspend fun assertLost(block: suspend () -> Unit) {
        try {
            block()
            error("Expected connection loss")
        } catch (_: ShellLost) {
            assertFalse(phone.owner)
        }
    }
}

private class Phone :
    OwnerPolicy,
    PrivilegedShell {
    override val component = "app.test/dev.nalinor.lockem.owner.LockemAdmin"
    override val apk = "/data/app/test.apk"
    override var owner = false
    override var backup = true
    val types = mutableListOf<String>()
    val changes = mutableListOf<String>()
    var users = ""
    var other = ""
    var refuse: String? = null
    var broken: String? = null
    var disconnect: String? = null
    var stale = false
    var noise = false
    var userBackup = true
    var afterRemoval: () -> Unit = {}
    var onEnable: () -> Unit = {}
    var onOwner: () -> Unit = {}

    override fun authenticators() = if (broken == "authenticator") emptyMap() else types.associateWith { "app.$it" }

    override fun enableBackup() {
        changes += "restore"
        if (refuse != "restore") backup = true
        onEnable()
    }

    override suspend fun run(command: List<String>): ShellResult {
        if (disconnect == command.last() || (command.first() == "bmgr" && disconnect == "backup")) {
            if (command.first() != "env") throw ShellLost()
        }
        val output =
            when (command.first()) {
                "dumpsys" -> dump(command.last())
                "bmgr" -> backupStatus()
                "env" -> return remove(command.last())
                "dpm" -> return assign(command)
                else -> error("Unexpected command")
            }
        return ShellResult(0, output)
    }

    private fun backupStatus(): String =
        when {
            broken == "backup" -> "bad"
            noise -> "warning\nBackup Manager currently enabled\nwarning"
            userBackup -> "Backup Manager currently enabled"
            else -> "Backup Manager currently disabled"
        }

    private fun dump(service: String): String =
        when (service) {
            broken -> "Permission denied"
            "user" -> "Users:\n  UserInfo{0:Owner:13} serialNo=0\n    Type: android.os.usertype.full.SYSTEM\n$users"
            "device_policy" -> "Current Device Policy Manager state:\n$other"
            "account" -> accountDump()
            else -> error("Unexpected dump")
        }

    private fun accountDump(): String =
        "User UserInfo{0:Owner:13}:\n  Accounts: ${types.size}\n" +
            types.joinToString("\n") { "    Account {name=private-name, type=$it}" }

    private fun remove(type: String): ShellResult {
        if (disconnect == "beforeRemoval") throw ShellLost()
        changes += type
        if (refuse == type) return ShellResult(1, "refused")
        if (!stale) check(types.remove(type))
        if (disconnect == type) throw ShellLost()
        afterRemoval()
        return if (noise) ShellResult(1, "warning\nrefused") else ShellResult(0, "removed")
    }

    private fun assign(command: List<String>): ShellResult {
        assertEquals(listOf("dpm", "set-device-owner", "--user", "0", component), command)
        if (disconnect == "before") throw ShellLost()
        changes += "owner"
        if (refuse == "owner") return ShellResult(1, "Android refused")
        if (stale) return ShellResult(0, "Success")
        owner = true
        backup = false
        onOwner()
        if (disconnect == "after") throw ShellLost()
        return ShellResult(0, "Success")
    }
}
