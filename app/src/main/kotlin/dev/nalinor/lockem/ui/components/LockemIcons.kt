package dev.nalinor.lockem.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.ui.theme.LockemTheme

private const val GRID = 24f

/** A line drawing on a 24 × 24 grid. [mirrored] ones point the other way in right-to-left languages. */
@Immutable
class LockemIcon(
    pathData: String,
    val mirrored: Boolean = false,
) {
    val path: Path by lazy { PathParser().parsePathString(pathData).toPath() }
}

/** The icons of `context/design/Phone.dc.html`. */
object LockemIcons {
    val Back = LockemIcon("M15 5l-7 7 7 7", mirrored = true)
    val Forward = LockemIcon("M9 5l7 7-7 7", mirrored = true)
    val Check = LockemIcon("M5 12.5l4.5 4.5L19 7.5")
    val Search = LockemIcon("M17 11a6 6 0 1 1-12 0a6 6 0 0 1 12 0M16 16l4 4")
    val Settings =
        LockemIcon(
            "M4 7h9" +
                "M17 7h3" +
                "M4 17h3" +
                "M11 17h9" +
                "M17 7a2 2 0 1 1-4 0a2 2 0 0 1 4 0" +
                "M11 17a2 2 0 1 1-4 0a2 2 0 0 1 4 0",
        )
    val Close = LockemIcon("M6 6l12 12M18 6L6 18")
    val Fingerprint =
        LockemIcon(
            "M12 10.5c0 4-.6 6.7-2 9.5" +
                "M8.5 11.5a3.5 3.5 0 0 1 7 0c0 3.6-.4 6-1.3 8.5" +
                "M5 15.5c.4-1.5.5-2.5.5-4a6.5 6.5 0 0 1 10.5-5.1" +
                "M18 9c.4.8.5 1.7.5 2.5 0 2-.1 3.5-.5 5.5",
        )
    val Edit = LockemIcon("M4 20h4L19 9l-4-4L4 16zM13 7l4 4")
    val Show =
        LockemIcon(
            "M3 12c2.5-4 5.5-6 9-6s6.5 2 9 6c-2.5 4-5.5 6-9 6s-6.5-2-9-6" +
                "M14.5 12a2.5 2.5 0 1 1-5 0a2.5 2.5 0 0 1 5 0",
        )
    val Hide = LockemIcon("M3 12c2.5-4 5.5-6 9-6s6.5 2 9 6c-2.5 4-5.5 6-9 6s-6.5-2-9-6M4 4l16 16")
    val Unlock = LockemIcon("M6 11h12v9H6zM8.5 11V7.5a3.5 3.5 0 0 1 6.8-1.2")
    val Lock = LockemIcon("M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3")
    val Volume = LockemIcon("M5 9.5v5h3.5L13 18.5v-13L8.5 9.5zM16.5 9.5a3.5 3.5 0 0 1 0 5")
    val Delete = LockemIcon("M5 7h14M10 7V4.5h4V7M7 7l.8 12.5h8.4L17 7M10.5 11v5M13.5 11v5")
    val Apps = LockemIcon("M5 5h5v5H5zM14 5h5v5h-5zM5 14h5v5H5zM14 14h5v5h-5z")
    val Computer = LockemIcon("M5 5h14v10H5zM3 19h18")
    val Buttons = LockemIcon("M7 3h9a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1M20 7v3M20 12v3")
    val Notifications = LockemIcon("M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15zM10 20.5h4")
    val Power = LockemIcon("M12 4v8M7.5 7a7 7 0 1 0 9 0")
    val Warning = LockemIcon("M12 6v8M12 18v.2")
}

/** [contentDescription] is null for an icon that only repeats the text beside it. */
@Composable
fun Icon(
    icon: LockemIcon,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    strokeWidth: Float = 1.8f,
    tint: Color = LockemTheme.colors.ink,
) {
    val spoken =
        if (contentDescription == null) {
            Modifier
        } else {
            Modifier.semantics {
                this.contentDescription = contentDescription
                role = Role.Image
            }
        }
    Spacer(modifier.then(spoken).size(size).drawBehind { drawIcon(icon, tint, strokeWidth) })
}

/** Draws [icon] over the whole area. [drawn] below 1 leaves out the end of its line. */
internal fun DrawScope.drawIcon(
    icon: LockemIcon,
    tint: Color,
    strokeWidth: Float,
    drawn: Float = 1f,
) {
    if (drawn == 0f) return
    val flip = if (icon.mirrored && layoutDirection == LayoutDirection.Rtl) -1f else 1f
    val line =
        Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = if (drawn < 1f) undrawn(drawn) else null,
        )
    scale(scaleX = flip, scaleY = 1f) {
        scale(size.minDimension / GRID, pivot = Offset.Zero) { drawPath(icon.path, tint, style = line) }
    }
}

// Longer than the line of any icon that is drawn step by step.
private const val DASH = 26f

private fun undrawn(drawn: Float) = PathEffect.dashPathEffect(floatArrayOf(DASH, DASH), DASH * (1 - drawn))
