package dev.nalinor.lockem.ui

import dev.nalinor.lockem.ui.theme.Motion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MotionNumbersTest {
    @Test
    fun `each block starts 26 ms after the one before`() {
        assertEquals(0f, Motion.blockProgress(elapsedMillis = 52f, index = 2))
        assertTrue(Motion.blockProgress(elapsedMillis = 53f, index = 2) > 0f)
    }

    @Test
    fun `a block stands still after 340 ms`() {
        assertEquals(1f, Motion.blockProgress(elapsedMillis = 340f, index = 0))
    }

    @Test
    fun `blocks after the twelfth do not wait any longer`() {
        val end = Motion.ALL_BLOCKS_MILLIS.toFloat()
        assertEquals(1f, Motion.blockProgress(end, index = 12))
        assertEquals(1f, Motion.blockProgress(end, index = 200))
    }
}
