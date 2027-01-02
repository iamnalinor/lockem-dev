package dev.nalinor.lockem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.theme.LockemSpacing
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

/** The thin dashes in the corner of the first setup: [current] of [total] are green. */
@Composable
fun StepProgress(
    current: Int,
    total: Int,
    modifier: Modifier = Modifier,
) {
    val colors = LockemTheme.colors
    val spoken = stringResource(R.string.ui_progress, current, total)
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(total) { index ->
            Spacer(
                Modifier
                    .size(width = 16.dp, height = 2.dp)
                    .background(if (index < current) colors.accent else colors.line),
            )
        }
    }
}

/** One step of a setup. [extra] is shown below the text, for example the accounts to sign out of. */
@Composable
fun SetupStep(
    title: String,
    state: StepState,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    val colors = LockemTheme.colors
    val active = state == StepState.Current || state == StepState.Working
    val spoken = stringResource(state.spoken)
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(LockemSpacing.row),
    ) {
        StepMark(state, Modifier.besideFirstLine(LockemType.rowTitle))
        Column(Modifier.weight(1f)) {
            Column(Modifier.semantics(mergeDescendants = true) { stateDescription = spoken }) {
                LockemText(title, style = LockemType.rowTitle, color = if (active) colors.ink else colors.muted)
                if (supporting != null) {
                    LockemText(
                        supporting,
                        Modifier.padding(top = 2.dp),
                        style = LockemType.small,
                        color = colors.muted,
                    )
                }
            }
            extra?.invoke()
        }
    }
}

private val StepState.spoken: Int
    get() =
        when (this) {
            StepState.Pending -> R.string.ui_step_pending
            StepState.Current -> R.string.ui_step_current
            StepState.Working -> R.string.ui_step_working
            StepState.Done -> R.string.ui_step_done
        }

/** A row inside a step. The whole row is the button, and [action] says what it does. */
@Composable
fun StepActionRow(
    title: String,
    action: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .topLine(LockemTheme.colors.line)
                .heightIn(min = LockemSpacing.rowHeight - LockemSpacing.divider),
        horizontalArrangement = Arrangement.spacedBy(LockemSpacing.row),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        LockemText(title, Modifier.weight(1f))
        LockemText(action, style = LockemType.action)
    }
}

/** A row that is one big button, with [action] drawn at its end, or with a green mark once it is [done]. */
@Composable
fun ActionRow(
    title: String,
    action: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    done: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val spoken = stringResource(R.string.ui_step_done)
    val answer =
        if (done) {
            Modifier.semantics(mergeDescendants = true) { stateDescription = spoken }
        } else {
            Modifier.clickable(role = Role.Button, onClick = onAction)
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .then(answer)
                .topLine(LockemTheme.colors.line)
                .heightIn(min = 59.dp),
        horizontalArrangement = Arrangement.spacedBy(LockemSpacing.row),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        LockemText(title, Modifier.weight(1f), style = LockemType.rowTitle)
        if (done) DoneMark(Modifier.padding(horizontal = 7.dp)) else SmallButtonMark(action)
    }
}
