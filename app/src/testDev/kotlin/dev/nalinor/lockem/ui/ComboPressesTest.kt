package dev.nalinor.lockem.ui

import dev.nalinor.lockem.ui.components.ComboBlock
import dev.nalinor.lockem.ui.components.ComboKey
import dev.nalinor.lockem.ui.components.emptyPlaces
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ComboPressesTest {
    private val up = ComboBlock(ComboKey.VolumeUp)
    private val together = ComboBlock(listOf(ComboKey.VolumeUp, ComboKey.VolumeDown))

    private fun places(vararg blocks: ComboBlock) = emptyPlaces(blocks.toList(), minimumPresses = 3)

    @Test
    fun `each press takes one empty place`() {
        assertEquals(3, places())
        assertEquals(2, places(up))
        assertEquals(1, places(up, up))
        assertEquals(0, places(up, up, up))
    }

    @Test
    fun `more presses than needed leave no empty places`() {
        assertEquals(0, places(up, up, up, up))
    }

    @Test
    fun `two buttons together are two presses`() {
        assertEquals(1, places(together))
        assertEquals(0, places(together, up))
    }

    @Test
    fun `presses inside a hold count at every depth`() {
        val inner = ComboBlock(ComboKey.Power, hold = true, inside = listOf(up))
        assertEquals(1, places(ComboBlock(ComboKey.VolumeDown, hold = true, inside = listOf(up))))
        assertEquals(0, places(ComboBlock(ComboKey.VolumeDown, hold = true, inside = listOf(inner))))
        assertEquals(0, places(ComboBlock(ComboKey.Power, hold = true, inside = listOf(together))))
    }

    @Test
    fun `a combo that is only shown has a place just for its first press`() {
        assertEquals(1, emptyPlaces(emptyList(), minimumPresses = 1))
        assertEquals(0, emptyPlaces(listOf(up), minimumPresses = 1))
    }
}
