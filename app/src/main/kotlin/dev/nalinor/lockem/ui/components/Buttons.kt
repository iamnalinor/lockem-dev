package dev.nalinor.lockem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemSpacing
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

enum class ButtonKind {
    /** The one thing this screen is for. */
    Primary,
    Secondary,

    /** Only reset and forced removal: nothing else may have a red outline. */
    Danger,
}

@Composable
fun LockemButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    icon: LockemIcon? = null,
    enabled: Boolean = true,
) {
    val colors = LockemTheme.colors
    val fill =
        when {
            !enabled || kind == ButtonKind.Secondary -> colors.surface
            kind == ButtonKind.Primary -> colors.button
            else -> Color.Transparent
        }
    val ink =
        when {
            !enabled -> colors.muted
            kind == ButtonKind.Primary -> colors.onButton
            else -> colors.ink
        }
    val outline =
        if (enabled && kind == ButtonKind.Danger) {
            Modifier.border(1.5.dp, colors.red, LockemShapes.control)
        } else {
            Modifier
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = LockemSpacing.touch)
                .clip(LockemShapes.control)
                .background(fill)
                .then(outline)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, size = 18.dp, strokeWidth = 2f, tint = ink)
        LockemText(text, style = LockemType.button.copy(textAlign = TextAlign.Center), color = ink)
    }
}

/** A small outlined button at the end of a row. */
@Composable
fun SmallButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .heightIn(min = 34.dp)
                .clip(LockemShapes.control)
                .border(1.dp, LockemTheme.colors.outline, LockemShapes.control)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        LockemText(text, style = LockemType.smallButton)
    }
}

/** An icon without a border. [contentDescription] says what it does. */
@Composable
fun IconButton(
    icon: LockemIcon,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = LockemSpacing.touch,
    iconSize: Dp = 22.dp,
) {
    Box(
        modifier =
            modifier
                .size(size)
                .clip(LockemShapes.control)
                .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, size = iconSize)
    }
}

/** A pencil at the end of a label or a combo. Its drawing, not its touch area, ends at the screen margin. */
@Composable
fun EditButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        icon = LockemIcons.Edit,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier.hangOut(end = 13.dp),
        size = 44.dp,
        iconSize = 18.dp,
    )
}
