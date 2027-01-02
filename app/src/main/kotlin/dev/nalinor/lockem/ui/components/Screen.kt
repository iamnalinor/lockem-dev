package dev.nalinor.lockem.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.theme.LockemSpacing
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType
import dev.nalinor.lockem.ui.theme.Motion

/** True on a screen that was opened from another one. The very first screen appears without movement. */
internal val LocalOpenedFromScreen = staticCompositionLocalOf { false }

// With less room than this, in lines of normal text, the header scrolls away with the content.
private val RoomForFixedHeader = 560.dp

/**
 * The frame of every screen: [topBar] and [footer] stay, the blocks of [content] scroll between
 * them. [header] stays too, unless the screen is small or the text is large.
 *
 * Blocks appear one after another. The combo, trial and setup screens turn that off with
 * [staggered], because they change while the person looks at them.
 */
@Composable
fun LockemScreen(
    topBar: @Composable () -> Unit,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    staggered: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: ScreenScope.() -> Unit,
) {
    val entrance = rememberEntrance(staggered && LocalOpenedFromScreen.current)
    val currentHeader by rememberUpdatedState(header)
    val movableHeader = remember { movableContentOf { currentHeader() } }
    val insets = WindowInsets.safeDrawing
    val margins =
        WindowInsets(top = LockemSpacing.screenTop, bottom = LockemSpacing.screenBottom).union(insets)
    BoxWithConstraints(modifier.fillMaxSize().windowInsetsPadding(margins)) {
        val fixedHeader = maxHeight / LocalDensity.current.fontScale >= RoomForFixedHeader
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.padding(horizontal = LockemSpacing.side)) { topBar() }
            if (fixedHeader) {
                Box(Modifier.padding(horizontal = LockemSpacing.side)) { movableHeader() }
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding =
                    PaddingValues(
                        start = LockemSpacing.side,
                        end = LockemSpacing.side,
                        top = if (fixedHeader) LockemSpacing.screenTop else 0.dp,
                    ),
            ) {
                if (!fixedHeader) {
                    item(key = "header") {
                        Box(Modifier.padding(bottom = LockemSpacing.screenTop)) { movableHeader() }
                    }
                }
                ScreenScope(this, entrance).content()
            }
            if (footer != null) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LockemSpacing.side)
                            .padding(top = LockemSpacing.row),
                    verticalArrangement = Arrangement.spacedBy(LockemSpacing.buttons),
                    content = footer,
                )
            }
        }
    }
}

/** Collects the blocks of a screen and numbers them, so that they appear in order. */
class ScreenScope internal constructor(
    private val list: LazyListScope,
    private val entrance: Entrance,
) {
    private var count = 0

    /** [key] keeps the state of a block when the blocks above it change. */
    fun block(
        key: Any? = null,
        content: @Composable () -> Unit,
    ) {
        val index = count++
        list.item(key = key) { Box(Modifier.fillMaxWidth().entering(entrance, index)) { content() } }
    }

    fun <T> blocks(
        items: List<T>,
        key: ((T) -> Any)? = null,
        content: @Composable (T) -> Unit,
    ) {
        val first = count
        count += items.size
        list.items(count = items.size, key = key?.let { { index -> it(items[index]) } }) { index ->
            Box(Modifier.fillMaxWidth().entering(entrance, first + index)) { content(items[index]) }
        }
    }

    fun gap(height: Dp) {
        list.item { Spacer(Modifier.height(height)) }
    }
}

/** One clock for all blocks of a screen: milliseconds since it was opened. */
@Stable
internal class Entrance(
    start: Float,
) {
    private val clock = Animatable(start)

    suspend fun run() {
        val all = Motion.ALL_BLOCKS_MILLIS
        clock.animateTo(all.toFloat(), tween(durationMillis = all, easing = LinearEasing))
    }

    fun progress(index: Int): Float = Motion.blockProgress(clock.value, index)
}

@Composable
private fun rememberEntrance(animated: Boolean): Entrance {
    val resolver = LocalContext.current.contentResolver
    val entrance =
        remember {
            val moves = animated && !Motion.isOff(resolver)
            Entrance(if (moves) 0f else Motion.ALL_BLOCKS_MILLIS.toFloat())
        }
    LaunchedEffect(entrance) { entrance.run() }
    return entrance
}

private fun Modifier.entering(
    entrance: Entrance,
    index: Int,
): Modifier =
    graphicsLayer {
        val progress = entrance.progress(index)
        alpha = progress
        translationY = (1 - progress) * Motion.BlockShift.toPx()
    }

/** Back on the left, and [end] on the right, usually the progress of the first setup. */
@Composable
fun BackBar(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    end: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = LockemSpacing.touch),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(LockemIcons.Back, stringResource(R.string.ui_back), onBack, Modifier.hangOut(start = 12.dp))
        end()
    }
}

/** The top of the home screen: whose screen this is, and [end] with the way to the settings. */
@Composable
fun BrandBar(
    modifier: Modifier = Modifier,
    end: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = LockemSpacing.touch),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LockemLogo()
        LockemText(stringResource(R.string.app_name), Modifier.weight(1f), style = LockemType.brand)
        end()
    }
}

/** What the title says about the state of Lockem. A title cannot have any other colour. */
enum class HeaderTone {
    Default,

    /** Amber: locking is paused, or Lockem cannot work as it should. */
    Problem,

    /** Red: apps are locked while Lockem can be seen. No other screen may use it. */
    Locked,
}

/**
 * What the screen is about. [note] is a second paragraph that must not be missed.
 * [supportingProblem] makes [supporting] an error, such as a wrong combo.
 */
@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    titleApp: TitleApp? = null,
    tone: HeaderTone = HeaderTone.Default,
    supporting: String? = null,
    supportingProblem: Boolean = false,
    note: String? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    val colors = LockemTheme.colors
    val titleColor =
        when (tone) {
            HeaderTone.Default -> colors.ink
            HeaderTone.Problem -> colors.amber
            HeaderTone.Locked -> colors.red
        }
    Column(modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        if (icon != null) Box(Modifier.padding(vertical = 12.dp)) { icon() }
        ScreenTitle(title, Modifier.padding(top = 8.dp), app = titleApp, color = titleColor)
        if (supporting != null) {
            LockemText(
                supporting,
                Modifier.padding(top = 6.dp),
                style = if (supportingProblem) LockemType.problemBody else LockemType.body,
                color = if (supportingProblem) colors.amber else colors.muted,
            )
        }
        if (note != null) {
            LockemText(note, Modifier.padding(top = 12.dp), color = colors.muted)
        }
    }
}

/** An app named in a title. Its icon goes right before the name. */
@Immutable
class TitleApp(
    val name: String,
    val painter: Painter,
)

private const val TITLE_ICON = "icon"

// Next to a 24 sp title: 26 for the icon, 1 before it and 7 after it. Relative to the title and not in
// sp, because Android enlarges big sp values less than small ones, and the gap would disappear.
private const val TITLE_ICON_SIZE = 26f / 24f
private const val TITLE_ICON_START = 1f / 24f
private const val TITLE_ICON_WIDTH = 34f / 24f
private val TitleIconPlace =
    Placeholder(TITLE_ICON_WIDTH.em, TITLE_ICON_SIZE.em, PlaceholderVerticalAlign.TextCenter)

@Composable
internal fun ScreenTitle(
    text: String,
    modifier: Modifier = Modifier,
    app: TitleApp? = null,
    style: TextStyle = LockemType.screenTitle,
    color: Color = LockemTheme.colors.ink,
) {
    val iconAt = if (app == null) -1 else text.indexOf(app.name)
    val marked =
        buildAnnotatedString {
            append(text.take(iconAt.coerceAtLeast(0)))
            if (iconAt >= 0) appendInlineContent(TITLE_ICON, " ")
            append(text.drop(iconAt.coerceAtLeast(0)))
        }
    val icon =
        InlineTextContent(TitleIconPlace) {
            if (app != null) TitleIcon(app.painter, style.fontSize)
        }
    BasicText(
        text = marked,
        modifier = modifier.semantics { heading() },
        style = style,
        color = { color },
        inlineContent = mapOf(TITLE_ICON to icon),
    )
}

@Composable
private fun TitleIcon(
    painter: Painter,
    titleSize: TextUnit,
) {
    val title = with(LocalDensity.current) { titleSize.toDp() }
    val size = title * TITLE_ICON_SIZE
    AppIcon(
        painter = painter,
        modifier = Modifier.padding(start = title * TITLE_ICON_START),
        size = size,
        corner = size * TITLE_ICON_CORNER,
        ring = false,
    )
}

private const val TITLE_ICON_CORNER = 6f / 26f
