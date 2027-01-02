package dev.nalinor.lockem.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.ui.theme.LockemSpacing
import kotlin.math.roundToInt

/** A thin line above the content. It takes its own height, like a border on the web. */
internal fun Modifier.topLine(color: Color): Modifier =
    drawBehind { drawRect(color, size = Size(size.width, LockemSpacing.divider.toPx())) }
        .padding(top = LockemSpacing.divider)

/** Lets the touch area reach into the margin of the screen, so that the drawing lines up with the text. */
internal fun Modifier.hangOut(
    start: Dp = 0.dp,
    end: Dp = 0.dp,
): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width - start.roundToPx() - end.roundToPx(), placeable.height) {
            placeable.placeRelative(-start.roundToPx(), 0)
        }
    }

/** Puts a small mark level with the middle of the first line of a text in [style], however large it is. */
internal fun Modifier.besideFirstLine(style: TextStyle): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val line = style.fontSize.toPx() * style.lineHeight.value
        val top = ((line - placeable.height) / 2).roundToInt().coerceAtLeast(0)
        layout(placeable.width, placeable.height + top) { placeable.placeRelative(0, top) }
    }
