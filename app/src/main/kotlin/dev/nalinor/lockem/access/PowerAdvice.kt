package dev.nalinor.lockem.access

import dev.nalinor.lockem.R
import dev.nalinor.lockem.core.ComboText
import dev.nalinor.lockem.core.Mode
import dev.nalinor.lockem.daemon.Combo

data class PowerAdvice(
    val recommended: Boolean,
    val usesPower: Boolean,
) {
    val advice get() = if (recommended) R.string.unlock_volume_advice else null
    val warning get() = if (usesPower) R.string.unlock_power_warning else null
}

/** Only for the unlock editor. A Power press is a warning, never a validation error. */
fun powerAdvice(
    mode: Mode,
    unlock: ComboText?,
): PowerAdvice {
    val recommendVolume = offersVolumeRecovery(mode)
    val presses = unlock?.let { Combo.parse(it.value) }?.presses.orEmpty()
    return PowerAdvice(recommendVolume, recommendVolume && presses.any { it.keyCode == Combo.KEY_POWER })
}
