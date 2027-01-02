package dev.nalinor.lockem.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.theme.AppMotion
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

/** The icon of an installed app, always next to the name of the app, so it is not spoken. */
@Composable
fun AppIcon(
    painter: Painter,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    corner: Dp = 7.dp,
    ring: Boolean = true,
) {
    val color = LockemTheme.colors.iconRing
    Image(
        painter = painter,
        contentDescription = null,
        modifier =
            modifier
                .size(size)
                .drawWithContent {
                    drawContent()
                    if (ring) outerRing(color, corner)
                }.clip(RoundedCornerShape(corner)),
        contentScale = ContentScale.Crop,
    )
}

/** One dp around the icon, outside of it. */
private fun DrawScope.outerRing(
    color: Color,
    corner: Dp,
) {
    val line = 1.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(-line / 2, -line / 2),
        size = Size(size.width + line, size.height + line),
        cornerRadius = CornerRadius(corner.toPx() + line / 2),
        style = Stroke(line),
    )
}

// The launcher icon draws 108 units and shows the middle 72 of them, with corners of 16.
private const val WHOLE_TO_VISIBLE = 108f / 72f
private const val CORNER_TO_VISIBLE = 16f / 72f

/** Lockem's own icon as the mockup shows it, not in the shape that the launcher cuts out. */
@Composable
fun LockemLogo(
    modifier: Modifier = Modifier,
    size: Dp = 26.dp,
) {
    Box(
        modifier =
            modifier
                .size(size)
                .clip(RoundedCornerShape(size * CORNER_TO_VISIBLE))
                .background(colorResource(R.color.lockem_icon_background)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_lockem_foreground),
            contentDescription = null,
            modifier = Modifier.requiredSize(size * WHOLE_TO_VISIBLE),
        )
    }
}

enum class AppTileState {
    /** An app beside the ones that lock. */
    Other,

    /** An app that locks. */
    Chosen,

    /** An app that is hidden now. */
    Hidden,
}

/** An app on the small home screen of the trial. */
@Composable
fun AppTile(
    name: String,
    painter: Painter,
    state: AppTileState,
    modifier: Modifier = Modifier,
) {
    val colors = LockemTheme.colors
    val border by animateColorAsState(
        when (state) {
            AppTileState.Other -> colors.accent.copy(alpha = 0f)
            AppTileState.Chosen -> colors.accent
            AppTileState.Hidden -> colors.outline
        },
        AppMotion.border(),
        label = "app border",
    )
    val shown by animateFloatAsState(
        if (state == AppTileState.Hidden) 0f else 1f,
        AppMotion.hide(),
        label = "app",
    )
    val spokenState =
        when (state) {
            AppTileState.Other -> null
            AppTileState.Chosen -> stringResource(R.string.ui_app_chosen)
            AppTileState.Hidden -> stringResource(R.string.ui_app_hidden)
        }
    Column(
        // The name of a hidden app is not drawn, but a screen reader still has to say which one it was.
        modifier =
            modifier.clearAndSetSemantics {
                contentDescription = name
                if (spokenState != null) stateDescription = spokenState
            },
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(46.dp).drawBehind { tileBorder(border, dashed = state == AppTileState.Hidden) },
            contentAlignment = Alignment.Center,
        ) {
            val small = AppMotion.HIDDEN
            AppIcon(
                painter,
                Modifier.graphicsLayer {
                    alpha = shown
                    scaleX = small + (1 - small) * shown
                    scaleY = scaleX
                },
                size = 36.dp,
                corner = 8.dp,
                ring = false,
            )
        }
        LockemText(
            // The line stays empty, so that the tiles below do not jump.
            if (state == AppTileState.Hidden) "" else name,
            style = if (state == AppTileState.Chosen) ChosenTile else PlainTile,
            color = if (state == AppTileState.Chosen) colors.ink else colors.muted,
            maxLines = 1,
        )
    }
}

private val PlainTile = LockemType.tile.copy(textAlign = TextAlign.Center)
private val ChosenTile = LockemType.tileChosen.copy(textAlign = TextAlign.Center)

private fun DrawScope.tileBorder(
    color: Color,
    dashed: Boolean,
) {
    val line = 1.5.dp.toPx()
    val dash = 3.dp.toPx()
    val corner = LockemShapes.appTile.topStart.toPx(size, this)
    drawRoundRect(
        color = color,
        topLeft = Offset(line / 2, line / 2),
        size = Size(size.width - line, size.height - line),
        cornerRadius = CornerRadius(corner - line / 2),
        style = Stroke(line, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(dash, dash)) else null),
    )
}
