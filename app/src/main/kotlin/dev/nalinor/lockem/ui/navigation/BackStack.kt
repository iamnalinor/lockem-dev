package dev.nalinor.lockem.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.io.Serializable

/**
 * The open screens, the last one on top. There is always at least one. A screen is a serializable
 * key, so the stack survives when Android kills the process.
 */
@Stable
class BackStack<T : Serializable> internal constructor(
    first: List<T>,
) {
    init {
        require(first.isNotEmpty()) { "A stack without a screen" }
    }

    private val stack = mutableStateListOf<T>().apply { addAll(first) }

    val screens: List<T> get() = stack
    val current: T get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    /** False until the first movement after the activity started, so that its first screen stands still. */
    internal var moved by mutableStateOf(false)
        private set

    /** Opens [screen]. If it is already open, goes back to it instead of opening it twice. */
    fun open(screen: T) {
        val open = stack.indexOf(screen)
        if (open == stack.lastIndex) return
        moved = true
        if (open >= 0) stack.removeRange(open + 1, stack.size) else stack.add(screen)
    }

    /** Returns false if this is the first screen, so the app itself should close. */
    fun back(): Boolean {
        if (!canGoBack) return false
        moved = true
        stack.removeAt(stack.lastIndex)
        return true
    }

    /** Leaves everything behind, as after the first setup: back does not return there. */
    fun startOver(screen: T) {
        moved = true
        stack.add(screen)
        stack.removeRange(0, stack.lastIndex)
    }

    internal companion object {
        fun <T : Serializable> saver() =
            Saver<BackStack<T>, ArrayList<T>>(
                save = { ArrayList(it.screens) },
                restore = { BackStack(it) },
            )
    }
}

@Composable
fun <T : Serializable> rememberBackStack(first: T): BackStack<T> =
    rememberSaveable(saver = BackStack.saver()) { BackStack(listOf(first)) }
