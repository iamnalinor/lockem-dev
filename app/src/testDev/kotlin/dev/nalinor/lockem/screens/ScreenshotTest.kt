package dev.nalinor.lockem.screens

import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.ThresholdValidator
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.nalinor.lockem.gallery.GalleryPage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import java.io.File
import java.time.Duration

/**
 * Compares every gallery page with its accepted picture in `src/testDev/screens`, pixel by pixel.
 * To accept a change, look at the pictures in the `screens` artifact of CI and commit the `_actual`
 * ones without that ending.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ScreenshotTest(
    private val page: GalleryPage,
    private val look: Look,
) {
    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    fun looksAsAccepted() {
        setAnimatorScale(0f)
        look.apply(whole = page.mockup == null)
        openGallery(page).use {
            passTime(Duration.ofSeconds(1))
            captureScreenRoboImage(File("src/testDev/screens/$page-$look.png"), Exact)
        }
    }

    companion object {
        // The defaults forgive a small difference in colour.
        private val Exact =
            RoborazziOptions(
                compareOptions =
                    RoborazziOptions.CompareOptions(
                        imageComparator = SimpleImageComparator(maxDistance = 0f),
                        resultValidator = ThresholdValidator(0f),
                    ),
            )

        @JvmStatic
        @Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = GalleryPage.entries.flatMap { page -> Look.entries.map { arrayOf(page, it) } }
    }
}
