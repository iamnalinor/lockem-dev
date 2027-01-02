package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.apps.classifyProtection
import dev.nalinor.lockem.apps.isSystemApp
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDate

class StorageTest : LogOwner {
    @TempDir
    override lateinit var files: File

    @Test
    fun settingsSurviveWithoutDaemonAndOldFileSurvivesATornWrite() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.hasAccess = false
            rig.apps = setOf("app.a", "app.b")
            rig.engine.store.update { it.copy(apps = emptyList()) }
            rig.restart()
            assertTrue(rig.apps.isEmpty())
            files.resolve("settings").appendText("corrupt")
            rig.restart()
            assertEquals(setOf("app.a", "app.b"), rig.apps)
            val settings = rig.engine.store.settings.value
            assertEquals(2L, settings.revision)
            assertEquals("115c,115c,115c", settings.lockCombo?.value)
            assertEquals("114c,114c,114c", settings.unlockCombo?.value)
        }

    @Test
    fun damagedLockKeepsOldDebtsAndAddsTheOtherModesFindings() =
        runBlocking<Unit> {
            val rig = FileRig(files)
            rig.apps = setOf("app.a")
            rig.engine.lock(LockReason.BUTTON)
            files.resolve("lock").writeText("broken")
            rig.restart()
            rig.engine.resumeInterrupted()
            rig.engine.adopt(DaemonFindings(Mode.ROOT, setOf("app.b"), null))
            val debts = mapOf(Mode.LIGHT to setOf("app.a"), Mode.ROOT to setOf("app.b"))
            assertEquals(debts, rig.engine.status.value.heldByMode)
            rig.restart()
            assertFalse(rig.engine.stay())
            assertTrue(rig.engine.lock(LockReason.COMBO) is LockReport.Refused)
        }

    @Test
    fun originalsAreDurableBeforeApplyAndTheFirstValueWins() =
        runBlocking<Unit> {
            val originals = FileOriginalValues(files)
            assertTrue(originals.change("key", null, RestoreAt.RESET) { assertTrue(files.resolve("original").isFile) })
            assertTrue(originals.change("key", "changed", RestoreAt.RESET) {})
            val reopened = FileOriginalValues(files)
            assertEquals(mapOf("key" to OriginalValue(null)), reopened.saved(RestoreAt.RESET))
            files.resolve("original.new").mkdir()
            assertFalse(reopened.change("other", "old", RestoreAt.UNLOCK) { error("Unsafe change") })
            files.resolve("original").writeText("broken")
            files.resolve("original.old").writeText("broken")
            assertNull(reopened.saved(RestoreAt.RESET))
        }

    @Test
    fun logsAreOrderedAndExcludeExpiredDaysAndPrivateData() =
        runBlocking<Unit> {
            val log = FileEventLog(files)
            val dir = files.resolve("log").apply { mkdirs() }
            dir.resolve(LocalDate.now().minusDays(7).toString()).writeText("expired")
            log.write(LogLevel.WARNING, LogPart.LOCK, LogEvent.RETURN_FAILED, 2)
            log.write(LogLevel.INFO, LogPart.LOCK, LogEvent.UNLOCKED)
            val lines = log.read().trim().lines()
            assertEquals(2, lines.size)
            assertTrue(lines.first().endsWith("WARNING LOCK RETURN_FAILED 2"))
            assertTrue(lines.last().endsWith("INFO LOCK UNLOCKED"))
            assertEquals(1, dir.listFiles()?.size)
            log.clear()
            assertEquals("", log.read())
        }

    @Test
    fun bothProviderPrefixesAndCurrentRolesAreProtectedButUpdatedChromeIsOrdinary() {
        val roles = setOf("app.keyboard")
        assertEquals(Protection.BY_NAME, classifyProtection("com.google.android.providers.media", roles))
        assertEquals(Protection.BY_NAME, classifyProtection("com.android.providers.contacts", null))
        assertEquals(Protection.BY_ROLE, classifyProtection("app.keyboard", roles))
        assertEquals(Protection.UNKNOWN, classifyProtection("app.keyboard", null))
        assertEquals(Protection.NONE, classifyProtection("com.android.chrome", roles))
        assertFalse(isSystemApp(129))
        assertTrue(isSystemApp(1))
    }
}
