package dev.nalinor.lockem.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * How everything that can be pressed answers: a light tint under the finger and an outline when it
 * is reached with a keyboard. The mockup is a web page and shows neither. Nothing here is animated.
 */
internal object LockemIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class PressNode(
    private val interactionSource: InteractionSource,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {
    private var presses by mutableIntStateOf(0)
    private var focuses by mutableIntStateOf(0)

    override fun onAttach() {
        coroutineScope.launch { interactionSource.interactions.collect(::count) }
    }

    override fun onDetach() {
        presses = 0
        focuses = 0
    }

    private fun count(interaction: Interaction) {
        when (interaction) {
            is PressInteraction.Press -> presses++
            is PressInteraction.Release, is PressInteraction.Cancel -> presses--
            is FocusInteraction.Focus -> focuses++
            is FocusInteraction.Unfocus -> focuses--
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val ink = currentValueOf(LocalLockemColors).ink
        val corner = CornerRadius(LockemShapes.control.topStart.toPx(size, this))
        if (presses > 0) drawRoundRect(ink, alpha = PRESSED_ALPHA, cornerRadius = corner)
        if (focuses > 0) {
            val width = 2.dp.toPx()
            drawRoundRect(
                color = ink,
                topLeft = Offset(width / 2, width / 2),
                size = Size(size.width - width, size.height - width),
                cornerRadius = corner,
                style = Stroke(width),
            )
        }
    }

    private companion object {
        const val PRESSED_ALPHA = 0.08f
    }
}
