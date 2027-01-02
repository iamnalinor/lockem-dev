package dev.nalinor.lockem.screens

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
import androidx.core.view.allViews
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.nalinor.lockem.gallery.GalleryActivity
import dev.nalinor.lockem.gallery.GalleryPage
import java.time.Duration
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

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

fun openGallery(page: GalleryPage): ActivityScenario<GalleryActivity> =
    ActivityScenario.launch(GalleryActivity.intent(ApplicationProvider.getApplicationContext(), page))

fun passTime(time: Duration) = shadowOf(Looper.getMainLooper()).idleFor(time)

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
    val node = spokenNodes().first { SemanticsActions.OnClick in it.config && text in it.spokenText() }
    node.config[SemanticsActions.OnClick].action?.invoke()
}
