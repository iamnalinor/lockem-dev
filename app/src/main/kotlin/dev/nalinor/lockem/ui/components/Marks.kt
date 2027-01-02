package dev.nalinor.lockem.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.ui.theme.CheckboxMotion
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.Motion

private val ThumbTravel = 18.dp

/** The picture of a switch. The row around it takes the press and speaks. [warning] paints a pause amber. */
@Composable
internal fun SwitchMark(
    checked: Boolean,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
) {
    val colors = LockemTheme.colors
    val on = if (warning) colors.amber else colors.button
    val track by animateColorAsState(if (checked) on else colors.line, Motion.switch(), label = "switch track")
    val travel by animateDpAsState(if (checked) ThumbTravel else 0.dp, Motion.switch(), label = "switch thumb")
    Spacer(
        modifier.size(width = 44.dp, height = 26.dp).drawBehind {
            drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
            val center = size.height / 2 + travel.toPx()
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - center else center
            drawCircle(colors.onButton, radius = 10.dp.toPx(), center = Offset(x, size.height / 2))
        },
    )
}

/** The picture of a checkbox. The row around it takes the press and speaks. */
@Composable
internal fun CheckboxMark(
    checked: Boolean,
    modifier: Modifier = Modifier,
    pressed: Boolean = false,
) {
    val colors = LockemTheme.colors
    val fill by animateColorAsState(
        if (checked) colors.button else colors.button.copy(alpha = 0f),
        CheckboxMotion.color(),
        label = "checkbox fill",
    )
    val border by animateColorAsState(
        if (checked) colors.button else colors.outline,
        CheckboxMotion.color(),
        label = "checkbox border",
    )
    val grown by animateFloatAsState(
        if (checked) 1f else CheckboxMotion.SMALL,
        CheckboxMotion.grow(),
        label = "check size",
    )
    val drawn by animateFloatAsState(if (checked) 1f else 0f, CheckboxMotion.draw(), label = "check line")
    Spacer(
        modifier
            .graphicsLayer {
                val scale = if (pressed) CheckboxMotion.PRESSED else 1f
                scaleX = scale
                scaleY = scale
            }.size(20.dp)
            .drawBehind {
                val corner = LockemShapes.checkbox.topStart.toPx(size, this)
                drawRoundRect(fill, cornerRadius = CornerRadius(corner))
                outline(border, width = 1.5.dp, corner = corner)
                // Clearing the box hides the check at once.
                if (checked) {
                    scale(grown) {
                        inset(3.dp.toPx()) { drawIcon(LockemIcons.Check, colors.onButton, strokeWidth = 3f, drawn) }
                    }
                }
            },
    )
}

private fun DrawScope.outline(
    color: Color,
    width: Dp,
    corner: Float,
) {
    val line = width.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(line / 2, line / 2),
        size = Size(size.width - line, size.height - line),
        cornerRadius = CornerRadius(corner - line / 2),
        style = Stroke(line),
    )
}

enum class StepState { Pending, Current, Working, Done }

/** The circle in front of a step. */
@Composable
internal fun StepMark(
    state: StepState,
    modifier: Modifier = Modifier,
) {
    val colors = LockemTheme.colors
    Box(modifier.size(20.dp)) {
        when (state) {
            StepState.Pending -> Ring(colors.pending, 1.5.dp)
            StepState.Current -> Ring(colors.accent, 6.dp)
            StepState.Working -> Spinner()
            StepState.Done -> DoneMark()
        }
    }
}

@Composable
private fun Ring(
    color: Color,
    width: Dp,
) {
    Spacer(Modifier.size(20.dp).drawBehind { ring(color, width) })
}

private fun DrawScope.ring(
    color: Color,
    width: Dp,
) {
    drawCircle(color, radius = (size.minDimension - width.toPx()) / 2, style = Stroke(width.toPx()))
}

/** A green circle with a check: this is finished. */
@Composable
internal fun DoneMark(modifier: Modifier = Modifier) {
    val colors = LockemTheme.colors
    Spacer(
        modifier.size(20.dp).drawBehind {
            drawCircle(colors.accent)
            inset(4.dp.toPx()) { drawIcon(LockemIcons.Check, colors.onButton, strokeWidth = 3f) }
        },
    )
}

private const val FULL_TURN = 360f
private const val QUARTER = 90f
private const val TOP_QUARTER_START = -135f

/** A ring whose top quarter is green, turning while Lockem works. */
@Composable
internal fun Spinner(modifier: Modifier = Modifier) {
    val colors = LockemTheme.colors
    val turning = rememberInfiniteTransition(label = "spinner")
    val angle by turning.animateFloat(0f, FULL_TURN, Motion.spinner(), label = "spinner angle")
    Spacer(
        modifier.size(20.dp).drawBehind {
            val width = 2.5.dp
            val line = width.toPx()
            ring(colors.line, width)
            rotate(angle) {
                drawArc(
                    color = colors.accent,
                    startAngle = TOP_QUARTER_START,
                    sweepAngle = QUARTER,
                    useCenter = false,
                    topLeft = Offset(line / 2, line / 2),
                    size = Size(size.width - line, size.height - line),
                    style = Stroke(line),
                )
            }
        },
    )
}
