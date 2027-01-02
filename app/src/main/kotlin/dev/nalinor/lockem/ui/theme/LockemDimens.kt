package dev.nalinor.lockem.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/** Distances that more than one component shares. */
object LockemSpacing {
    /** From the side edges of the screen to its content. */
    val side = 20.dp
    val screenTop = 12.dp
    val screenBottom = 24.dp

    /** Between stacked or neighbouring buttons. */
    val buttons = 8.dp

    /** Between the icon and the text of a button. */
    val buttonIcon = 8.dp

    /** Between the icon, the text and the control of a row. */
    val row = 12.dp

    /** Any control that can be pressed takes at least this much. */
    val touch = 48.dp
    val rowHeight = 52.dp
    val divider = 1.dp
}

object LockemShapes {
    val checkbox = RoundedCornerShape(4.dp)

    /** A combo block and a code block. */
    val block = RoundedCornerShape(6.dp)

    /** A press inside a held button. */
    val innerBlock = RoundedCornerShape(4.dp)

    /** Buttons, the search field and big rows. */
    val control = RoundedCornerShape(8.dp)
    val segmentTrack = RoundedCornerShape(9.dp)
    val segmentThumb = RoundedCornerShape(7.dp)
    val appTile = RoundedCornerShape(12.dp)
    val sheet = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
}
