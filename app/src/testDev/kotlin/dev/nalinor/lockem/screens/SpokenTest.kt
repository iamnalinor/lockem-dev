package dev.nalinor.lockem.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import dev.nalinor.lockem.gallery.GalleryPage
import dev.nalinor.lockem.ui.components.ComboBlock
import dev.nalinor.lockem.ui.components.ComboKey
import dev.nalinor.lockem.ui.components.spokenCombo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** What TalkBack gets. */
@RunWith(RobolectricTestRunner::class)
class SpokenTest {
    private fun spoken(vararg blocks: ComboBlock) =
        RuntimeEnvironment.getApplication().resources.spokenCombo(blocks.toList())

    private val up = ComboBlock(ComboKey.VolumeUp)
    private val power = ComboBlock(ComboKey.Power)

    @Test
    fun everythingThatCanBePressedHasAName() {
        setAnimatorScale(0f)
        GalleryPage.entries.forEach { page ->
            Look.Dark.apply(whole = true)
            onGallery(page) {
                passSecond()
                val pressable = spokenNodes().filter { SemanticsActions.OnClick in it.config }
                assertTrue("$page has nothing to press", pressable.isNotEmpty())
                val silent = pressable.filter { it.spokenText().isBlank() }.map { it.boundsInRoot }
                assertEquals("$page has buttons without a name at", emptyList<Any>(), silent)
            }
        }
    }

    @Test
    fun aSwitchRowSaysItsTextAndState() {
        setAnimatorScale(0f)
        Look.Dark.apply()
        onGallery(GalleryPage.Settings) {
            passSecond()
            val states =
                spokenNodes()
                    .filter { SemanticsProperties.ToggleableState in it.config }
                    .associate { it.spokenText() to it.config.getOrNull(SemanticsProperties.ToggleableState) }
            assertEquals(ToggleableState.Off, states["Pause locking The unlock combo keeps working"])
            assertEquals(ToggleableState.On, states["Vibrate"])
        }
    }

    /** TalkBack and a finger get the same area: the whole row with the name of the app. */
    @Test
    fun anActionRowIsOneBigButton() {
        setAnimatorScale(0f)
        Look.Dark.apply()
        onGallery(GalleryPage.SignBack) {
            passSecond()
            val names =
                spokenNodes()
                    .filter { SemanticsActions.OnClick in it.config }
                    .map { it.spokenText() }
            assertTrue("no row among $names", "Telegram Open" in names)
            assertTrue("a finished row can be pressed: $names", names.none { "Google" in it })
            val row = spokenNodes().single { it.spokenText() == "Telegram Open" }
            val resources = RuntimeEnvironment.getApplication().resources
            val density = resources.displayMetrics.density
            assertTrue("the row is ${row.size.height / density} dp high", row.size.height >= 48 * density)
        }
    }

    @Test
    fun anAppTileSaysWhatHappenedToTheApp() {
        setAnimatorScale(0f)
        Look.Dark.apply(whole = true)
        onGallery(GalleryPage.Panels) {
            passSecond()
            val states =
                spokenNodes().associate {
                    it.spokenText() to it.config.getOrNull(SemanticsProperties.StateDescription)
                }
            assertEquals("Hidden", states["Maps"])
            assertEquals("Chosen", states["Google Photos"])
            assertTrue("Gmail" in states)
            assertEquals(null, states["Gmail"])
        }
    }

    @Test
    fun pressesAreReadInOrder() {
        val hold = ComboBlock(ComboKey.VolumeDown, hold = true)
        assertEquals("Volume up click, then Power click, then Volume down hold", spoken(up, power, hold))
    }

    @Test
    fun twoButtonsTogetherAreOnePress() {
        val together = ComboBlock(listOf(ComboKey.VolumeUp, ComboKey.VolumeDown))
        assertEquals("Volume up and Volume down click", spoken(together))
    }

    @Test
    fun pressesInsideAHoldEndWithInside() {
        val hold = ComboBlock(ComboKey.VolumeDown, hold = true, inside = listOf(up, power))
        assertEquals(
            "Volume down hold with Volume up click, then Power click inside, then Volume up click",
            spoken(hold, up),
        )
    }

    @Test
    fun anEmptyComboIsNotSilent() {
        assertEquals("No buttons pressed yet", spoken())
    }
}
