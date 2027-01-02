package dev.nalinor.lockem.ui.components

import android.view.Window
import android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemSpacing
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType
import dev.nalinor.lockem.ui.theme.Motion
import dev.nalinor.lockem.ui.theme.SheetMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * A panel over the screen for one question. Back and a tap above it call [onDismissRequest].
 * It closes at once, without a way back down, like the mockup.
 */
@Composable
fun BottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                // The scrim is drawn here, so that it fades in step with the panel.
                scrimAlpha = 0f,
            ),
    ) {
        QuietWindow()
        val entrance = rememberSheetEntrance()
        Scrim(entrance, onDismissRequest) { Panel(entrance, onDismissRequest, modifier, content) }
    }
}

/** The sheet moves by itself, so the window must not add Android's own dialog animation. */
@Composable
private fun QuietWindow() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    val lightBar = LockemTheme.colors.background.luminance() > MIDDLE_GREY
    SideEffect {
        window?.setWindowAnimations(0)
        window?.showLightNavigationBar(lightBar)
    }
}

private const val MIDDLE_GREY = 0.5f

private fun Window.showLightNavigationBar(light: Boolean) {
    val appearance = if (light) APPEARANCE_LIGHT_NAVIGATION_BARS else 0
    insetsController?.setSystemBarsAppearance(appearance, APPEARANCE_LIGHT_NAVIGATION_BARS)
}

/** How far the sheet has come in, from 0 to 1. */
@Stable
private class SheetEntrance(
    start: Float,
) {
    val scrim = Animatable(start)
    val rise = Animatable(start)

    suspend fun run() =
        coroutineScope {
            launch { scrim.animateTo(1f, SheetMotion.scrim()) }
            launch { rise.animateTo(1f, SheetMotion.rise()) }
        }
}

@Composable
private fun rememberSheetEntrance(): SheetEntrance {
    val resolver = LocalContext.current.contentResolver
    val entrance = remember { SheetEntrance(start = if (Motion.isOff(resolver)) 1f else 0f) }
    LaunchedEffect(entrance) { entrance.run() }
    return entrance
}

/** The darkened screen behind [panel]. */
@Composable
private fun Scrim(
    entrance: SheetEntrance,
    onDismissRequest: () -> Unit,
    panel: @Composable () -> Unit,
) {
    val color = LockemTheme.colors.scrim
    val dismiss by rememberUpdatedState(onDismissRequest)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(color, alpha = entrance.scrim.value) }
                .pointerInput(Unit) { detectTapGestures { dismiss() } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        panel()
    }
}

@Composable
private fun Panel(
    entrance: SheetEntrance,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LockemTheme.colors
    Column(
        modifier =
            modifier
                .graphicsLayer {
                    translationY = (1 - entrance.rise.value) * size.height
                    alpha = entrance.scrim.value
                }.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .clip(LockemShapes.sheet)
                .drawBehind { drawSheet(colors.background, colors.line) }
                // Taps on the panel itself must not close it.
                .pointerInput(Unit) { detectTapGestures {} }
                .semantics {
                    dismiss {
                        onDismissRequest()
                        true
                    }
                }.verticalScroll(rememberScrollState())
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                ).padding(horizontal = LockemSpacing.side, vertical = LockemSpacing.screenBottom),
        content = content,
    )
}

/** The panel with a thin line along its top, which fades out on the round corners. */
private fun DrawScope.drawSheet(
    background: Color,
    line: Color,
) {
    drawRect(line)
    val width = LockemSpacing.divider.toPx()
    val corner = LockemShapes.sheet.topStart.toPx(size, this)
    val inner =
        RoundRect(
            rect = Rect(0f, width, size.width, size.height),
            topLeft = CornerRadius(corner, corner - width),
            topRight = CornerRadius(corner, corner - width),
        )
    drawPath(Path().apply { addRoundRect(inner) }, background)
}

/** The head of a sheet: an icon, a question and its explanation. */
@Composable
fun SheetHeader(
    icon: LockemIcon,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
) {
    Column(modifier.fillMaxWidth()) {
        RoundIcon(
            icon = icon,
            modifier = Modifier.padding(bottom = 12.dp),
            iconSize = if (icon === LockemIcons.Close) 24.dp else 26.dp,
            strokeWidth = if (icon === LockemIcons.Close) 2.2f else 1.8f,
            warning = warning,
        )
        ScreenTitle(title, style = LockemType.sheetTitle)
        LockemText(text, Modifier.padding(top = 6.dp), color = LockemTheme.colors.muted)
    }
}
