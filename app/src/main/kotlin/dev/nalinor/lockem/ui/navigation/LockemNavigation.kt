package dev.nalinor.lockem.ui.navigation

import android.content.ContentResolver
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import dev.nalinor.lockem.ui.components.LocalOpenedFromScreen
import dev.nalinor.lockem.ui.theme.Motion
import java.io.Serializable

/**
 * Shows the top screen of [backStack]. A new screen comes from the right, the previous one from the
 * left, and the one before it is gone at once. During the back gesture both follow the finger.
 */
@Composable
fun <T : Serializable> LockemNavigation(
    backStack: BackStack<T>,
    modifier: Modifier = Modifier,
    screen: @Composable (T) -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val shift = with(LocalDensity.current) { Motion.ScreenShift.roundToPx() }
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -shift else shift
    CompositionLocalProvider(LocalOpenedFromScreen provides backStack.moved) {
        NavDisplay(
            backStack = backStack.screens,
            modifier = modifier,
            onBack = { backStack.back() },
            transitionSpec = { arrive(resolver, from = forward) },
            popTransitionSpec = { arrive(resolver, from = -forward) },
            predictivePopTransitionSpec = { followFinger(resolver, forward) },
            entryProvider = { key -> NavEntry(key) { screen(it) } },
        )
    }
}

private fun <T : Any> AnimatedContentTransitionScope<Scene<T>>.arrive(
    resolver: ContentResolver,
    from: Int,
): ContentTransform =
    if (Motion.isOff(resolver)) {
        EnterTransition.None togetherWith ExitTransition.None
    } else {
        slideInHorizontally(Motion.screen()) { from } + fadeIn(Motion.screen()) togetherWith fadeOut(snap())
    }

private fun <T : Any> AnimatedContentTransitionScope<Scene<T>>.followFinger(
    resolver: ContentResolver,
    forward: Int,
): ContentTransform =
    if (Motion.isOff(resolver)) {
        EnterTransition.None togetherWith ExitTransition.None
    } else {
        slideInHorizontally(Motion.screen()) { -forward } + fadeIn(Motion.screen()) togetherWith
            slideOutHorizontally(Motion.screen()) { forward } + fadeOut(Motion.screen())
    }
