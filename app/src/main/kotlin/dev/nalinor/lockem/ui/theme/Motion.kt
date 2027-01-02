package dev.nalinor.lockem.ui.theme

import android.content.ContentResolver
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.DurationBasedAnimationSpec
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.KeyframesSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Every movement of `context/design/motion.md` that is shared between screens. Screens take it from
 * here and never repeat the numbers.
 *
 * Android's "Remove animations" stops all of it, because Compose multiplies the duration of its
 * animations by the system scale. Plain `delay()` is not scaled, so never move anything with it.
 */
object Motion {
    val Smooth: Easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

    /** What a browser uses when the mockup names no curve. */
    val Ease: Easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
    private val SegmentSlide: Easing = CubicBezierEasing(0.3f, 0.9f, 0.3f, 1f)

    /** A new screen comes from the right this far, the previous one comes back from the left. */
    val ScreenShift: Dp = 50.dp

    fun <T> screen(): DurationBasedAnimationSpec<T> = tween(durationMillis = 320, easing = Smooth)

    /** The blocks of a screen appear one after another. */
    val BlockShift: Dp = 14.dp
    private const val BLOCK_MILLIS = 340
    private const val BLOCK_STAGGER_MILLIS = 26
    private const val LAST_STAGGERED_BLOCK = 12

    /** From the start until the last block stands still. */
    const val ALL_BLOCKS_MILLIS = BLOCK_MILLIS + LAST_STAGGERED_BLOCK * BLOCK_STAGGER_MILLIS

    /** How far the block number [index] has come [elapsedMillis] after the start, from 0 to 1. */
    fun blockProgress(
        elapsedMillis: Float,
        index: Int,
    ): Float {
        val start = index.coerceAtMost(LAST_STAGGERED_BLOCK) * BLOCK_STAGGER_MILLIS
        return Smooth.transform(((elapsedMillis - start) / BLOCK_MILLIS).coerceIn(0f, 1f))
    }

    fun <T> switch(): DurationBasedAnimationSpec<T> = tween(durationMillis = 200, easing = Ease)

    fun <T> segment(): DurationBasedAnimationSpec<T> = tween(durationMillis = 260, easing = SegmentSlide)

    /** One turn of the ring that marks a step in progress. */
    fun <T> spinner(): InfiniteRepeatableSpec<T> =
        infiniteRepeatable(tween(durationMillis = 800, easing = LinearEasing))

    /** The fingerprint button turns green, and the sheet closes a little later. */
    fun <T> fingerprintAccepted(): DurationBasedAnimationSpec<T> = tween(durationMillis = 200, easing = Ease)

    const val COMBO_BLOCK_SMALL = 0.7f

    fun <T> comboBlock(): DurationBasedAnimationSpec<T> = tween(durationMillis = 200, easing = Ease)

    /** For the rare place where even one frame of an unfinished animation would be seen. */
    fun isOff(resolver: ContentResolver): Boolean =
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}

/** A bottom sheet rises while the screen behind it gets darker. */
object SheetMotion {
    fun <T> scrim(): DurationBasedAnimationSpec<T> = tween(durationMillis = 200, easing = Motion.Ease)

    fun <T> rise(): DurationBasedAnimationSpec<T> = tween(durationMillis = 340, easing = Motion.Smooth)
}

/** The mark pops out a little too large while its line is being drawn. */
object CheckboxMotion {
    const val SMALL = 0.5f
    const val PRESSED = 0.9f
    private val EaseOut: Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
    private val Overshoot: Easing = CubicBezierEasing(0.3f, 1.7f, 0.5f, 1f)

    fun <T> color(): DurationBasedAnimationSpec<T> = tween(durationMillis = 180, easing = Motion.Ease)

    fun <T> grow(): DurationBasedAnimationSpec<T> = tween(durationMillis = 260, easing = Overshoot)

    fun <T> draw(): DurationBasedAnimationSpec<T> = tween(durationMillis = 200, delayMillis = 50, easing = EaseOut)
}

/** Apps leave and come back in the trial and on the first screen. */
object AppMotion {
    /** The size of an app that is gone, next to its usual size. */
    const val HIDDEN = 0.3f
    private const val STAGGER_MILLIS = 14

    fun <T> hide(index: Int): DurationBasedAnimationSpec<T> =
        tween(durationMillis = 400, delayMillis = index * STAGGER_MILLIS, easing = Motion.Smooth)

    fun <T> border(): DurationBasedAnimationSpec<T> = tween(durationMillis = 300, easing = Motion.Ease)
}

/** The movement of the combo strip. */
object StripMotion {
    /** Marks and the grid move left this far every second. */
    val SpeedPerSecond: Dp = 90.dp

    /** The tab of a pressed button slides out. */
    val TabShift: Dp = 8.dp

    fun <T> tabShift(): DurationBasedAnimationSpec<T> = tween(durationMillis = 50, easing = Motion.Ease)

    fun <T> tabColor(): DurationBasedAnimationSpec<T> = tween(durationMillis = 160, easing = Motion.Ease)

    fun <T> grid(): DurationBasedAnimationSpec<T> = tween(durationMillis = 200, easing = Motion.Ease)

    /** Marks take their final places after the last press. */
    fun <T> settle(): DurationBasedAnimationSpec<T> = tween(durationMillis = 320, easing = Motion.Smooth)

    /** How far wrong marks move sideways: first left, then right, then back. */
    fun shake(): KeyframesSpec<Dp> =
        keyframes {
            durationMillis = SHAKE_MILLIS
            0.dp at 0 using Motion.Ease
            -ShakeLeft atFraction SHAKE_LEFT_AT using Motion.Ease
            ShakeRight atFraction SHAKE_RIGHT_AT using Motion.Ease
            0.dp atFraction 1f
        }

    private const val SHAKE_MILLIS = 280
    private val ShakeLeft = 6.dp
    private val ShakeRight = 4.dp
    private const val SHAKE_LEFT_AT = 0.25f
    private const val SHAKE_RIGHT_AT = 0.6f

    /** An error waits this long after the last press, so that it does not cut in halfway. */
    const val ERROR_AFTER_MILLIS = 1000L

    /** After a correct combo in the trial the hint for the next one comes this much later. */
    const val NEXT_HINT_AFTER_MILLIS = 1100L
}
