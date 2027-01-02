package dev.nalinor.lockem.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType
import dev.nalinor.lockem.ui.theme.Motion
import kotlin.math.roundToInt

/**
 * A choice of one of a few short [options], usually three. Options that do not fit side by side,
 * as with large text, go one under another.
 */
@Composable
fun SegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LockemTheme.colors
    val position = animateFloatAsState(selectedIndex.toFloat(), Motion.segment(), label = "chosen segment")
    val policy = remember(position) { SegmentsPolicy(position) }
    Layout(
        contents =
            listOf(
                { SegmentThumb() },
                {
                    options.forEachIndexed { index, option ->
                        Segment(option, selected = index == selectedIndex, onClick = { onSelect(index) })
                    }
                },
            ),
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.segmentTrack, LockemShapes.segmentTrack)
                .padding(2.dp)
                .selectableGroup(),
        measurePolicy = policy,
    )
}

/** [SegmentedChoice] as a row of a settings list, with the question above it. */
@Composable
fun ChoiceRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().topLine(LockemTheme.colors.line).padding(top = 13.dp, bottom = 16.dp),
    ) {
        LockemText(
            title,
            Modifier.padding(bottom = 10.dp).semantics { heading() },
            style = LockemType.rowTitle,
        )
        SegmentedChoice(options, selectedIndex, onSelect)
    }
}

@Composable
private fun SegmentThumb() {
    val shadow = Shadow(radius = 6.dp, color = Color.Black.copy(alpha = 0.14f), offset = DpOffset(0.dp, 2.dp))
    Spacer(
        Modifier
            .dropShadow(LockemShapes.segmentThumb, shadow)
            .background(LockemTheme.colors.segmentThumb, LockemShapes.segmentThumb),
    )
}

@Composable
private fun Segment(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .clip(LockemShapes.segmentThumb)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .heightIn(min = 40.dp)
                .padding(horizontal = 4.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        val style = if (selected) LockemType.segmentChosen else LockemType.segment
        LockemText(text, style = style.copy(textAlign = TextAlign.Center))
    }
}

/** Gives every option the same place and puts the thumb under the chosen one. */
private class SegmentsPolicy(
    private val position: State<Float>,
) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<List<Measurable>>,
        constraints: Constraints,
    ): MeasureResult {
        val (thumb, options) = measurables
        val width = constraints.maxWidth
        val stacked = options.any { it.maxIntrinsicWidth(Constraints.Infinity) > width / options.size }
        val slotWidth = if (stacked) width else width / options.size
        val slotHeight = options.maxOf { it.minIntrinsicHeight(slotWidth) }
        val slot = Constraints.fixed(slotWidth, slotHeight)
        val placedThumb = thumb.single().measure(slot)
        val placedOptions = options.map { it.measure(slot) }
        val stepX = if (stacked) 0 else slotWidth
        val stepY = if (stacked) slotHeight else 0
        return layout(width, if (stacked) slotHeight * options.size else slotHeight) {
            val at = position.value
            placedThumb.placeRelative((stepX * at).roundToInt(), (stepY * at).roundToInt())
            placedOptions.forEachIndexed { index, option -> option.placeRelative(stepX * index, stepY * index) }
        }
    }
}
