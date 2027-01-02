package dev.nalinor.lockem.access

import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.KeyChange
import dev.nalinor.lockem.daemon.Combo
import dev.nalinor.lockem.daemon.ComboEvent
import dev.nalinor.lockem.daemon.ComboRecognizer
import dev.nalinor.lockem.daemon.ComboTarget
import dev.nalinor.lockem.daemon.TriggerAction
import java.io.Closeable

internal class ComboPair : Closeable {
    private val lock = ComboRecognizer()
    private val unlock = ComboRecognizer()
    private var lockLonger = false

    fun arm(
        target: ComboTarget,
        lockCombo: ComboText?,
        unlockCombo: ComboText?,
    ) {
        val first = lockCombo?.takeIf { target == ComboTarget.BOTH || target == ComboTarget.LOCK }
        val second = unlockCombo?.takeIf { target == ComboTarget.BOTH || target == ComboTarget.UNLOCK }
        val hide = first?.let { Combo.parse(it.value) }
        val show = second?.let { Combo.parse(it.value) }
        lockLonger = hide?.presses.orEmpty().size > show?.presses.orEmpty().size
        lock.setTarget(hide)
        unlock.setTarget(show)
    }

    fun feed(change: KeyChange): TriggerAction? {
        val hide = lock.feed(change.timeMs, change.key.code, change.down) == ComboEvent.MATCH
        val show = unlock.feed(change.timeMs, change.key.code, change.down) == ComboEvent.MATCH
        if (!hide && !show) return null
        val action = if (hide && (!show || lockLonger)) TriggerAction.LOCK else TriggerAction.UNLOCK
        arm(ComboTarget.NONE, null, null)
        return action
    }

    fun reset() {
        lock.reset()
        unlock.reset()
    }

    override fun close() {
        lock.close()
        unlock.close()
    }
}
