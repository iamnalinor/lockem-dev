package dev.nalinor.lockem.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** The palette of one theme. Values come from `context/design/Phone.dc.html`. */
@Immutable
data class LockemColors(
    val background: Color,
    /** Main text and icons. Also the fill of a held button in a combo. */
    val ink: Color,
    val muted: Color,
    val surface: Color,
    val line: Color,
    /** Borders of things that can be pressed: an empty checkbox, a small button. */
    val outline: Color,
    /** Green marks: progress, finished steps, the chosen app. */
    val accent: Color,
    /** Only for a pause and for problems. */
    val amber: Color,
    /**
     * Only for the "Apps are locked" title, the outline of reset and of forced removal, and wrong
     * marks on the combo strip. The text of a combo error is amber.
     */
    val red: Color,
    val segmentTrack: Color,
    val segmentThumb: Color,
) {
    /** The fill of the main button and of switches that are on. The same in both themes. */
    val button: Color get() = BrandGreen
    val onButton: Color get() = Color.White

    /** Steps that have not started, grey bullets and the empty place for a combo. */
    val pending: Color get() = Color(0xFF6E6E6E)

    /** What a sheet puts over the screen behind it. */
    val scrim: Color get() = Color.Black.copy(alpha = 0.62f)

    /** A thin ring, so that a white or black app icon does not melt into the background. */
    val iconRing: Color get() = Color(0xFF808080).copy(alpha = 0.28f)
}

private val BrandGreen = Color(0xFF256B53)

internal val DarkColors =
    LockemColors(
        background = Color.Black,
        ink = Color.White,
        muted = Color(0xFFA3A3A3),
        surface = Color(0xFF1A1A1A),
        line = Color(0xFF2E2E2E),
        outline = Color(0xFF7A7A7A),
        accent = Color(0xFF2F9A72),
        amber = Color(0xFFE0A030),
        red = Color(0xFFF0575C),
        segmentTrack = Color(0xFF1C1C1E),
        segmentThumb = Color(0xFF636366),
    )

internal val LightColors =
    LockemColors(
        background = Color.White,
        ink = Color.Black,
        muted = Color(0xFF5C5C5C),
        surface = Color(0xFFF0F0F0),
        line = Color(0xFFDEDEDE),
        outline = Color(0xFF8A8A8A),
        accent = BrandGreen,
        amber = Color(0xFF8A5A00),
        red = Color(0xFFC62828),
        segmentTrack = Color(0xFFE9E9EB),
        segmentThumb = Color.White,
    )

internal val LocalLockemColors = staticCompositionLocalOf { DarkColors }
