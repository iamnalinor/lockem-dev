package dev.nalinor.lockem.screens

import dev.nalinor.lockem.gallery.GalleryPage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Android may create the activity again at any time, and the open screens must survive that. */
@RunWith(RobolectricTestRunner::class)
class RestoredStackTest {
    private fun shown(text: String) = spokenNodes().any { text in it.spokenText() }

    @Test
    fun theOpenScreensSurviveANewActivity() {
        setAnimatorScale(0f)
        Look.Dark.apply(whole = true)
        onGallery(GalleryPage.Index) { gallery ->
            passSecond()
            press("Choose a mode")
            passSecond()
            val before = gallery.get()
            gallery.recreate()
            passSecond()
            assertTrue("the activity is still the old one", before.isDestroyed)
            assertTrue("the open screen is lost", shown(ON_MODE))
            press("Back")
            passSecond()
            assertTrue("the screen below is lost", shown(ON_INDEX))
            assertFalse("the gallery closed", gallery.get().isFinishing)
        }
    }

    private companion object {
        const val ON_MODE = "No need to sign out of accounts"
        const val ON_INDEX = "Combo blocks"
    }
}
