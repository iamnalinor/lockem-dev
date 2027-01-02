package dev.nalinor.lockem.ui

import dev.nalinor.lockem.ui.navigation.BackStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackStackTest {
    private val stack = BackStack(listOf("home"))

    @Test
    fun `opens a screen and goes back`() {
        stack.open("settings")
        assertEquals(listOf("home", "settings"), stack.screens)
        assertTrue(stack.back())
        assertEquals(listOf("home"), stack.screens)
    }

    @Test
    fun `the first screen stays, so that the app can close`() {
        assertFalse(stack.back())
        assertEquals("home", stack.current)
    }

    @Test
    fun `a second tap does not open the same screen twice`() {
        stack.open("settings")
        stack.open("settings")
        assertEquals(listOf("home", "settings"), stack.screens)
    }

    @Test
    fun `opening a screen from further back returns to it`() {
        stack.open("settings")
        stack.open("apps")
        stack.open("home")
        assertEquals(listOf("home"), stack.screens)
    }

    @Test
    fun `starting over leaves nothing to go back to`() {
        stack.open("setup")
        stack.startOver("ready")
        assertEquals(listOf("ready"), stack.screens)
    }

    @Test
    fun `the first screen stands still and every later one moves`() {
        assertFalse(stack.moved)
        stack.open("settings")
        assertTrue(stack.moved)
    }
}
