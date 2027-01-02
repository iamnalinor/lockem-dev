package dev.nalinor.lockem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

/** A one-line search. [hint] is shown while it is empty and is also its name for a screen reader. */
@Composable
fun SearchField(
    state: TextFieldState,
    hint: String,
    modifier: Modifier = Modifier,
) {
    val colors = LockemTheme.colors
    BasicTextField(
        state = state,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = hint },
        textStyle = LockemType.body.copy(color = colors.ink),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.accent),
        decorator = { innerTextField ->
            Row(
                modifier =
                    Modifier
                        .background(colors.surface, LockemShapes.control)
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(LockemIcons.Search, contentDescription = null, size = 18.dp, tint = colors.muted)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.text.isEmpty()) LockemText(hint, color = colors.muted, maxLines = 1)
                    innerTextField()
                }
                if (state.text.isNotEmpty()) {
                    IconButton(
                        icon = LockemIcons.Close,
                        contentDescription = stringResource(R.string.ui_clear_search),
                        onClick = { state.clearText() },
                        modifier = Modifier.hangOut(end = 12.dp),
                        size = 44.dp,
                        iconSize = 18.dp,
                    )
                }
            }
        },
    )
}
