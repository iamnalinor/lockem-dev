package dev.nalinor.lockem.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.createBitmap
import androidx.core.view.allViews
import dev.nalinor.lockem.gallery.GalleryActivity
import dev.nalinor.lockem.gallery.GalleryPage
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** How a phone can look to the app. Two pixels for every dp, like the pictures of the mockup. */
enum class Look(
    private val width: Int,
    private val height: Int,
    private val night: Boolean = true,
    private val fontScale: Float = 1f,
) {
    Dark(width = 390, height = 844),
    Light(width = 390, height = 844, night = false),
    LargeText(width = 390, height = 844, fontScale = 2f),
    Small(width = 320, height = 569),
    ;

    /** [whole] makes the screen high enough for a page of components to fit without scrolling. */
    fun apply(whole: Boolean = false) {
        val shown = if (whole) (TALL * fontScale).toInt() else height
        val mode = if (night) "night" else "notnight"
        RuntimeEnvironment.setQualifiers("w${width}dp-h${shown}dp-$mode-xhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
    }

    private companion object {
        const val TALL = 1400
    }
}

fun setAnimatorScale(scale: Float) {
    val resolver = RuntimeEnvironment.getApplication().contentResolver
    Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
}

/** Runs [test] while [page] is open, or while the screens that an earlier gallery [saved] are. */
fun <T> onGallery(
    page: GalleryPage,
    saved: Bundle? = null,
    test: (ActivityController<GalleryActivity>) -> T,
): T {
    // Otherwise Robolectric draws the next frame as soon as it is asked for. Animations would end
    // before the test sees them, and the spinner would never let it go on.
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(Frame)
    val intent = GalleryActivity.intent(RuntimeEnvironment.getApplication(), page)
    val gallery = Robolectric.buildActivity(GalleryActivity::class.java, intent)
    if (saved == null) gallery.setup() else gallery.setup(saved)
    // The window is there only after its first frame, and without a window there is no focus.
    passFrame()
    return try {
        gallery.windowFocusChanged(true).use { test(it) }
    } finally {
        // Compose has one frame loop for all tests in the process. If Robolectric threw away a frame
        // that it still waits for, every test after this one would see a screen that never changes.
        repeat(FRAMES_TO_CLOSE) { passFrame() }
    }
}

private const val FRAMES_TO_CLOSE = 5

/** One frame of a 60 Hz screen, in whole milliseconds like Robolectric's clock. */
private val Frame = Duration.ofMillis(16)

/**
 * Lets one frame pass, draws it once and returns the picture of every window. Robolectric does not draw
 * by itself, and Compose measures a changed screen only when it is drawn: without this, a screen that
 * was just opened would stay empty.
 */
fun nextFrame(): List<Bitmap> {
    shadowOf(Looper.getMainLooper()).idleFor(Frame)
    // Android attaches a new window in its first frame and never draws it before that.
    return windows()
        .filter { it.isAttachedToWindow && it.isLaidOut }
        .map { window -> createBitmap(window.width, window.height).also { window.draw(Canvas(it)) } }
}

/** A picture lives outside of the Java heap, so many forgotten ones would use up the memory of the machine. */
private fun passFrame() = nextFrame().forEach(Bitmap::recycle)

fun passSecond() = repeat((Duration.ofSeconds(1).toMillis() / Frame.toMillis()).toInt() + 1) { passFrame() }

/** The windows from the back to the front: the activity, then an open sheet. */
fun windows(): List<View> = WindowInspector.getGlobalWindowViews()

/** What a screen reader sees: every row, button and text as one node. */
fun spokenNodes(): List<SemanticsNode> =
    windows()
        .flatMap { it.allViews }
        .filterIsInstance<ViewRootForTest>()
        .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }

fun SemanticsNode.spokenText(): String {
    val texts = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    return (config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + texts).joinToString(" ")
}

fun press(text: String) {
    val buttons = spokenNodes().filter { SemanticsActions.OnClick in it.config }
    val node =
        checkNotNull(buttons.firstOrNull { text in it.spokenText() }) {
            "no \"$text\" among ${buttons.map { it.spokenText() }}"
        }
    node.config[SemanticsActions.OnClick].action?.invoke()
}
