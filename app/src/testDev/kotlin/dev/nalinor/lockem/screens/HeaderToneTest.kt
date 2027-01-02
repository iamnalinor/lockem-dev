package dev.nalinor.lockem.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.nalinor.lockem.gallery.GalleryPage
import dev.nalinor.lockem.ui.theme.DarkColors
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Red and amber appear only where the state of Lockem calls for them. */
@RunWith(RobolectricTestRunner::class)
class HeaderToneTest {
    @Test
    fun theUsualHomeScreenHasNeither() = assertColors(GalleryPage.Home, emptyList())

    @Test
    fun lockedAppsMakeTheTitleRed() = assertColors(GalleryPage.HomeLocked, listOf(DarkColors.red))

    @Test
    fun aProblemMakesTheTitleAmber() = assertColors(GalleryPage.HomeNoAdb, listOf(DarkColors.amber))

    @Test
    fun aComboErrorIsAmber() = assertColors(GalleryPage.Recording, listOf(DarkColors.amber))

    private fun assertColors(
        page: GalleryPage,
        expected: List<Color>,
    ) {
        setAnimatorScale(0f)
        Look.Dark.apply()
        onGallery(page) {
            passSecond()
            val picture = nextFrame().last()
            val pixels = IntArray(picture.width * picture.height)
            picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
            picture.recycle()
            val found = listOf(DarkColors.red, DarkColors.amber).filter { it.toArgb() in pixels }
            assertEquals(expected, found)
        }
    }
}
