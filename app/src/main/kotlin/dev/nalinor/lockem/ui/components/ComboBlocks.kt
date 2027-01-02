package dev.nalinor.lockem.ui.components

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType
import dev.nalinor.lockem.ui.theme.Motion

/** A button that can be part of a combo, with the name on a block and the name to say aloud. */
enum class ComboKey(
    @get:StringRes internal val shortName: Int,
    @get:StringRes internal val spokenName: Int,
) {
    VolumeUp(R.string.combo_key_volume_up, R.string.combo_spoken_volume_up),
    VolumeDown(R.string.combo_key_volume_down, R.string.combo_spoken_volume_down),
    Power(R.string.combo_key_power, R.string.combo_spoken_power),
}

/**
 * One press of a combo. Two [keys] were pressed together. [inside] holds the presses made while
 * these keys were held, so it is only for a [hold].
 */
@Immutable
data class ComboBlock(
    val keys: List<ComboKey>,
    val hold: Boolean = false,
    val inside: List<ComboBlock> = emptyList(),
) {
    init {
        require(keys.isNotEmpty()) { "A press without a button" }
        require(hold || inside.isEmpty()) { "Only a held button can have presses inside" }
    }

    constructor(key: ComboKey, hold: Boolean = false, inside: List<ComboBlock> = emptyList()) :
        this(listOf(key), hold, inside)
}

/** How many empty places follow [blocks], so that the person sees how many presses are missing. */
internal fun emptyPlaces(
    blocks: List<ComboBlock>,
    minimumPresses: Int,
): Int = (minimumPresses - presses(blocks)).coerceAtLeast(0)

/** Two buttons pressed together are two presses, and the ones inside a hold count as well. */
private fun presses(blocks: List<ComboBlock>): Int = blocks.sumOf { it.keys.size + presses(it.inside) }

/** The presses of a combo in order, and an empty place for each one missing up to [minimumPresses]. */
@Composable
fun ComboBlocks(
    blocks: List<ComboBlock>,
    modifier: Modifier = Modifier,
    minimumPresses: Int = 1,
) {
    val spoken = LocalResources.current.spokenCombo(blocks)
    FlowRow(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        blocks.forEach { block ->
            Appearing {
                if (block.inside.isEmpty()) SingleBlock(block) else HoldWithPresses(block)
            }
        }
        repeat(emptyPlaces(blocks, minimumPresses)) { EmptyPlace() }
    }
}

/** A block grows out of nothing when it is added, and when the whole combo is uncovered. */
@Composable
private fun Appearing(content: @Composable () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val shown = remember { Animatable(if (Motion.isOff(resolver)) 1f else 0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, Motion.comboBlock()) }
    Box(
        Modifier.graphicsLayer {
            val scale = Motion.COMBO_BLOCK_SMALL + (1 - Motion.COMBO_BLOCK_SMALL) * shown.value
            alpha = shown.value
            scaleX = scale
            scaleY = scale
        },
    ) { content() }
}

@Composable
private fun EmptyPlace() {
    val color = LockemTheme.colors.pending
    Spacer(
        Modifier.size(width = 74.dp, height = 30.dp).drawBehind {
            val line = 1.dp.toPx()
            val dash = 3.dp.toPx()
            drawRoundRect(
                color = color,
                topLeft = Offset(line / 2, line / 2),
                size = Size(size.width - line, size.height - line),
                cornerRadius = CornerRadius(LockemShapes.block.topStart.toPx(size, this) - line / 2),
                style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
            )
        },
    )
}

@Composable
private fun SingleBlock(block: ComboBlock) {
    val colors = LockemTheme.colors
    Row(
        modifier =
            Modifier
                .background(if (block.hold) colors.ink else colors.surface, LockemShapes.block)
                .heightIn(min = 30.dp)
                .padding(horizontal = 9.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PressText(block, if (block.hold) colors.background else colors.ink)
    }
}

/** A held button with the presses made meanwhile inside the same block. */
@Composable
private fun HoldWithPresses(block: ComboBlock) {
    val colors = LockemTheme.colors
    FlowRow(
        modifier =
            Modifier
                .background(colors.ink, LockemShapes.block)
                .heightIn(min = 30.dp)
                .padding(start = 9.dp, top = 3.dp, end = 3.dp, bottom = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PressText(block, colors.background)
        Spacer(Modifier.width(1.dp))
        block.inside.forEach { InnerBlock(it) }
    }
}

@Composable
private fun InnerBlock(block: ComboBlock) {
    val colors = LockemTheme.colors
    // A hold inside a hold has the colour of its parent, so an outline separates them.
    val frame =
        if (block.hold) {
            Modifier.border(1.5.dp, colors.background, LockemShapes.innerBlock)
        } else {
            Modifier.background(colors.background, LockemShapes.innerBlock)
        }
    Row(
        modifier = frame.heightIn(min = 24.dp).padding(horizontal = 7.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PressText(block, if (block.hold) colors.background else colors.ink)
        block.inside.forEach { InnerBlock(it) }
    }
}

@Composable
private fun RowScope.PressText(
    block: ComboBlock,
    color: Color,
) {
    LockemText(keyNames(block), style = LockemType.action, color = color)
    val kind = if (block.hold) R.string.combo_hold else R.string.combo_click
    LockemText(stringResource(kind), style = LockemType.label, color = color)
}

@Composable
@ReadOnlyComposable
private fun keyNames(block: ComboBlock): String {
    val resources = LocalResources.current
    return block.keys
        .map { resources.getString(it.shortName) }
        .reduce { first, second -> resources.getString(R.string.combo_together, first, second) }
}

/** The combo as one sentence, because a screen reader cannot show what is inside what. */
internal fun Resources.spokenCombo(blocks: List<ComboBlock>): String =
    if (blocks.isEmpty()) {
        getString(R.string.combo_spoken_empty)
    } else {
        blocks
            .map(::spokenPress)
            .reduce { before, next -> getString(R.string.combo_spoken_then, before, next) }
    }

private fun Resources.spokenPress(block: ComboBlock): String {
    val keys =
        block.keys
            .map { getString(it.spokenName) }
            .reduce { first, second -> getString(R.string.combo_together, first, second) }
    return when {
        block.inside.isNotEmpty() -> getString(R.string.combo_spoken_hold_with, keys, spokenCombo(block.inside))
        block.hold -> getString(R.string.combo_spoken_hold, keys)
        else -> getString(R.string.combo_spoken_click, keys)
    }
}

/**
 * A combo in a list: its name, [actions] such as showing and editing, and the presses.
 * [blocks] is null while the combo is covered.
 */
@Composable
fun ComboRow(
    title: String,
    blocks: List<ComboBlock>?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier.fillMaxWidth().topLine(LockemTheme.colors.line).padding(vertical = 9.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            LockemText(title, Modifier.weight(1f).semantics { heading() }, style = LockemType.rowTitle)
            actions()
        }
        Spacer(Modifier.height(4.dp))
        if (blocks != null) ComboBlocks(blocks)
    }
}
