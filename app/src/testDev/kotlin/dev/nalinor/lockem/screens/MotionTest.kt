package dev.nalinor.lockem.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.core.graphics.createBitmap
import dev.nalinor.lockem.gallery.GalleryPage
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/**
 * Android's "Remove animations" sets the animator scale to zero. Then a screen may need a few frames
 * to draw its new state, but nothing on it may keep changing after that.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class MotionTest(
    private val movement: Movement,
) {
    /** Something that moves: [pressed] on [page], or the page itself as it opens. */
    enum class Movement(
        val page: GalleryPage,
        val pressed: String? = null,
    ) {
        NextScreen(GalleryPage.Index, "Choose a mode"),
        PreviousScreen(GalleryPage.Mode, "Back"),
        Switch(GalleryPage.Settings, "Vibrate"),
        Checkbox(GalleryPage.Apps, "Chrome"),
        Choice(GalleryPage.Settings, "Screen off"),
        ShownCombo(GalleryPage.Home, "Show combo"),
        HiddenApp(GalleryPage.Panels, "Unlock"),
        Sheet(GalleryPage.Sheet),
        Spinner(GalleryPage.SetupWorking),
    }

    @Test
    fun nothingMovesWithoutAnimations() {
        assertEquals("frames after which something still changed", emptyList<Int>(), lateChanges(scale = 0f))
    }

    /** Keeps the test above honest: it must be able to see this movement. */
    @Test
    fun movesWithAnimations() {
        assertTrue("nothing moved", lateChanges(scale = 1f).isNotEmpty())
    }

    /** The frames, counted from the action, that differ from the one before, without the first few. */
    private fun lateChanges(scale: Float): List<Int> {
        setAnimatorScale(scale)
        Look.Dark.apply(whole = movement == Movement.HiddenApp)
        // "Back" on the first page closes the gallery, so that page is opened from the list.
        val first = if (movement == Movement.PreviousScreen) GalleryPage.Index else movement.page
        return openGallery(first).use {
            val pressed = movement.pressed
            if (pressed != null) passTime(Duration.ofSeconds(1))
            if (movement == Movement.PreviousScreen) {
                press("Choose a mode")
                passTime(Duration.ofSeconds(1))
            }
            if (pressed != null) press(pressed)
            val frames =
                List(FRAMES) {
                    passTime(Frame)
                    windows().map(::picture)
                }
            (FRAMES_TO_SETTLE until FRAMES).filter { !same(frames[it], frames[it - 1]) }
        }
    }

    private fun picture(view: View): Bitmap = createBitmap(view.width, view.height).also { view.draw(Canvas(it)) }

    private fun same(
        one: List<Bitmap>,
        other: List<Bitmap>,
    ) = one.size == other.size && one.zip(other).all { (a, b) -> a.sameAs(b) }

    companion object {
        private val Frame = Duration.ofMillis(16)
        private const val FRAMES_TO_SETTLE = 4
        private const val FRAMES = 20

        @JvmStatic
        @Parameters(name = "{0}")
        fun movements(): List<Movement> = Movement.entries
    }
}
