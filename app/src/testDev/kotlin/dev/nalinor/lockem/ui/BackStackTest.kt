package dev.nalinor.lockem.ui

import androidx.compose.runtime.saveable.SaverScope
import dev.nalinor.lockem.ui.navigation.BackStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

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

    @Test
    fun `comes back after Android killed the process, and its screen stands still`() {
        stack.open("settings")
        stack.open("apps")
        val restored = killAndRestore(stack)
        assertEquals(listOf("home", "settings", "apps"), restored.screens)
        assertFalse(restored.moved)
        assertTrue(restored.back())
        assertEquals("settings", restored.current)
    }

    @Test
    fun `a stack without screens is refused`() {
        assertThrows(IllegalArgumentException::class.java) { BackStack(emptyList<String>()) }
    }

    /** Saves the stack as bytes, as Android does, so that nothing of the old one is left. */
    private fun killAndRestore(old: BackStack<String>): BackStack<String> {
        val saver = BackStack.saver<String>()
        val saved = with(saver) { SaverScope { true }.save(old) }
        val bytes = ByteArrayOutputStream().also { ObjectOutputStream(it).writeObject(saved) }.toByteArray()

        @Suppress("UNCHECKED_CAST")
        val read = ObjectInputStream(ByteArrayInputStream(bytes)).readObject() as ArrayList<String>
        return checkNotNull(saver.restore(read))
    }
}
