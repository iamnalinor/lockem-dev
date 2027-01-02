package dev.nalinor.lockem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemSpacing
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

/** A filled row for the one action that stands apart from the list, such as practice on the home screen. */
@Composable
fun BigRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Row(
        modifier =
            modifier
                .padding(top = 10.dp, bottom = 14.dp)
                .fillMaxWidth()
                .clip(LockemShapes.control)
                .background(LockemTheme.colors.surface)
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 60.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(LockemSpacing.row),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, supporting, Modifier.weight(1f), titleStyle = LockemType.bigRowTitle)
        Icon(LockemIcons.Forward, contentDescription = null, size = 18.dp, strokeWidth = 2f)
    }
}

/** An icon in a grey circle. [warning] is for problems only. */
@Composable
fun RoundIcon(
    icon: LockemIcon,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 26.dp,
    strokeWidth: Float = 1.8f,
    warning: Boolean = false,
) {
    val colors = LockemTheme.colors
    Box(modifier.size(size).clip(CircleShape).background(colors.surface), contentAlignment = Alignment.Center) {
        Icon(
            icon,
            contentDescription = null,
            size = iconSize,
            strokeWidth = strokeWidth,
            tint = if (warning) colors.amber else colors.ink,
        )
    }
}

/** One thing out of several that help in the same trouble. [extra] goes below the text. */
@Composable
fun OptionRow(
    icon: LockemIcon,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    extra: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(bottom = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RoundIcon(icon, size = 40.dp, iconSize = 20.dp)
        Column(Modifier.weight(1f).padding(top = 1.dp)) {
            LockemText(title, style = LockemType.optionTitle)
            LockemText(
                text,
                Modifier.padding(top = 3.dp),
                style = LockemType.supporting,
                color = LockemTheme.colors.muted,
            )
            extra?.invoke()
        }
    }
}

/** One line of a numbered list: what Lockem will do, in order. */
@Composable
fun NumberedRow(
    number: Int,
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .topLine(LockemTheme.colors.line)
                .padding(vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LockemText("$number", Modifier.widthIn(min = 22.dp), color = LockemTheme.colors.muted)
        Column(Modifier.weight(1f)) {
            LockemText(title, style = LockemType.rowTitle)
            if (supporting != null) {
                LockemText(
                    supporting,
                    Modifier.padding(top = 3.dp),
                    style = LockemType.supporting,
                    color = LockemTheme.colors.muted,
                )
            }
        }
    }
}

/** A command or a log excerpt to copy as it is. */
@Composable
fun CodeBlock(
    text: String,
    modifier: Modifier = Modifier,
) {
    LockemText(
        text,
        modifier
            .fillMaxWidth()
            .clip(LockemShapes.block)
            .background(LockemTheme.colors.surface)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        style = LockemType.code,
    )
}

/** A short point of a list. [good] makes the dot green. */
@Composable
fun BulletItem(
    text: String,
    modifier: Modifier = Modifier,
    good: Boolean = false,
) {
    val colors = LockemTheme.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(
            Modifier
                .besideFirstLine(LockemType.bullet)
                .size(6.dp)
                .clip(CircleShape)
                .background(if (good) colors.accent else colors.pending),
        )
        LockemText(text, style = LockemType.bullet)
    }
}
