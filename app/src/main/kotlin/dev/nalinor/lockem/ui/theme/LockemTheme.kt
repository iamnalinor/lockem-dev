package dev.nalinor.lockem.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier

object LockemTheme {
    val colors: LockemColors
        @Composable
        @ReadOnlyComposable
        get() = LocalLockemColors.current
}

/** Lockem's look for everything inside [content], on a background that fills the window. */
@Composable
fun LockemTheme(
    modifier: Modifier = Modifier,
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (dark) DarkColors else LightColors
    CompositionLocalProvider(
        LocalLockemColors provides colors,
        LocalIndication provides LockemIndication,
        LocalTextSelectionColors provides
            TextSelectionColors(handleColor = colors.accent, backgroundColor = colors.accent.copy(alpha = 0.4f)),
    ) {
        Box(modifier.fillMaxSize().background(colors.background)) { content() }
    }
}
