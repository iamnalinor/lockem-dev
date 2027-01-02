package dev.nalinor.lockem.screens

import android.os.Bundle
import android.os.Parcel
import dev.nalinor.lockem.gallery.GalleryPage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Android may kill the process of an app that is not in use. The open screens must survive that. */
@RunWith(RobolectricTestRunner::class)
class RestoredStackTest {
    private fun shown(text: String) = spokenNodes().any { text in it.spokenText() }

    @Test
    fun theOpenScreensSurviveTheEndOfTheProcess() {
        setAnimatorScale(0f)
        Look.Dark.apply(whole = true)
        val state = Bundle()
        onGallery(GalleryPage.Index) { gallery ->
            passSecond()
            press("Choose a mode")
            passSecond()
            gallery.pause().stop().saveInstanceState(state)
        }
        onGallery(GalleryPage.Index, saved = throughBytes(state)) { gallery ->
            passSecond()
            assertTrue("the open screen is lost", shown(ON_MODE))
            press("Back")
            passSecond()
            assertTrue("the screen below is lost", shown(ON_INDEX))
            assertFalse("the gallery closed", gallery.get().isFinishing)
        }
    }

    /** Only bytes are left when the process is gone. */
    private fun throughBytes(state: Bundle): Bundle {
        val written = Parcel.obtain().apply { writeBundle(state) }
        val bytes = written.marshall()
        written.recycle()
        val read = Parcel.obtain().apply { unmarshall(bytes, 0, bytes.size) }
        read.setDataPosition(0)
        return checkNotNull(read.readBundle(GalleryPage::class.java.classLoader)).also { read.recycle() }
    }

    private companion object {
        const val ON_MODE = "No need to sign out of accounts"
        const val ON_INDEX = "Combo blocks"
    }
}
