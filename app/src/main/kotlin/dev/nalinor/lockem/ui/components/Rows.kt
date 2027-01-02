package dev.nalinor.lockem.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.ui.theme.LockemSpacing
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

private const val DISABLED_ALPHA = 0.45f

/** A title with an optional second line, something before it and something after it. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .topLine(LockemTheme.colors.line)
                .heightIn(min = LockemSpacing.rowHeight - LockemSpacing.divider)
                .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(LockemSpacing.row),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        RowText(title, supporting, Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
internal fun RowText(
    title: String,
    supporting: String?,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = LockemType.rowTitle,
) {
    Column(modifier) {
        LockemText(title, style = titleStyle)
        if (supporting != null) {
            LockemText(supporting, style = LockemType.small, color = LockemTheme.colors.muted)
        }
    }
}

/** A row that opens another screen. */
@Composable
fun LinkRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    ListRow(
        title = title,
        modifier = modifier.clickable(role = Role.Button, onClick = onClick),
        supporting = supporting,
        leading = leading,
        trailing = { ForwardMark() },
    )
}

@Composable
private fun ForwardMark() {
    Icon(LockemIcons.Forward, contentDescription = null, size = 18.dp, tint = LockemTheme.colors.muted)
}

/** The whole row works as one switch. [warning] is for a switch that pauses locking. */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    warning: Boolean = false,
) {
    ListRow(
        title = title,
        modifier =
            modifier
                .alpha(if (enabled) 1f else DISABLED_ALPHA)
                .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        supporting = supporting,
        trailing = { SwitchMark(checked, warning = warning) },
    )
}

/** A switch above a list that it changes. It has no line, and its explanation takes the full width. */
@Composable
fun FilterRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Column(
        modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(top = 12.dp, bottom = 14.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(LockemSpacing.row),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LockemText(title, Modifier.weight(1f), style = LockemType.rowTitle)
            SwitchMark(checked)
        }
        if (supporting != null) {
            LockemText(
                supporting,
                Modifier.padding(top = 6.dp),
                style = LockemType.small,
                color = LockemTheme.colors.muted,
            )
        }
    }
}

/** The whole row works as one checkbox. */
@Composable
fun CheckboxRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    ListRow(
        title = title,
        modifier =
            modifier
                .alpha(if (enabled) 1f else DISABLED_ALPHA)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Checkbox,
                    interactionSource = interactions,
                    onValueChange = onCheckedChange,
                ),
        supporting = supporting,
        leading = leading,
        trailing = { CheckboxMark(checked, pressed = pressed) },
    )
}

/** A quiet name above a group of rows, with an optional [action] at its end. */
@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(LockemSpacing.row),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LockemText(
            text,
            Modifier.weight(1f).semantics { heading() },
            style = LockemType.label,
            color = LockemTheme.colors.muted,
        )
        action?.invoke()
    }
}

/** What was checked and what came out. [problem] marks a result that needs attention. */
@Composable
fun KeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    problem: Boolean = false,
) {
    val color = if (problem) LockemTheme.colors.amber else LockemTheme.colors.ink
    val style = if (problem) LockemType.problemValue else LockemType.value
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LockemText(label, style = style, color = color)
        LockemText(
            value,
            Modifier.weight(1f).alpha(VALUE_ALPHA),
            style = style.copy(textAlign = TextAlign.End),
            color = color,
        )
    }
}

private const val VALUE_ALPHA = 0.72f
