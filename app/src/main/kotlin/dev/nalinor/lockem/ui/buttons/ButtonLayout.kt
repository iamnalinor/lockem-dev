package dev.nalinor.lockem.ui.buttons

/** Which physical edge of the phone a button sits on (viewed facing the screen in portrait). */
enum class ButtonSide {
    LEFT,
    RIGHT,
}

/**
 * Physical vertical position of a single hardware button along a display edge.
 *
 * @property yPx Center coordinate in pixels from the top of the portrait screen.
 * @property side Edge of the phone where this button is mounted.
 */
data class ButtonPosition(
    val yPx: Int,
    val side: ButtonSide,
)

/**
 * Reference coordinates for power and volume buttons measured at [screenHeightPx].
 */
data class ButtonCoordinates(
    val powerYPx: Int,
    val volumeUpYPx: Int,
    val volumeDownYPx: Int,
    val screenHeightPx: Int,
) {
    init {
        require(screenHeightPx > 0) { "Reference screen height must be positive." }
        require(powerYPx in 1 until screenHeightPx) { "Power Y must be within screen height." }
        require(volumeUpYPx in 1 until screenHeightPx) { "Volume up Y must be within screen height." }
        require(volumeDownYPx in 1 until screenHeightPx) { "Volume down Y must be within screen height." }
        require(volumeUpYPx < volumeDownYPx) { "Volume up must sit above volume down." }
    }
}

/** Edge placement for the power button and the volume rocker/buttons. */
data class ButtonSides(
    val power: ButtonSide,
    val volume: ButtonSide,
)

/** Confidence level for an [ButtonLayout.Anchored] result. */
enum class LayoutConfidence {
    /** Coordinates come directly from a verified hardware measurement or system resources. */
    EXACT,

    /**
     * At least one button coordinate was estimated from a sibling model or manufacturer layout,
     * possibly anchored to an exact system power-button coordinate. Relative vertical ordering
     * of power and volume is still known with confidence.
     */
    APPROXIMATE,
}

/** Lookup tier that produced an [ButtonLayout.Anchored] result. */
enum class ButtonLayoutSource {
    MODEL_TABLE,
    SYSTEM_RESOURCES,
    SIBLING_MODEL,
    MANUFACTURER_LAYOUT,
}

/** Reason why [ButtonLayout.Neutral] was chosen instead of anchoring labels to the phone edge. */
enum class NeutralReason {
    INVALID_SCREEN_HEIGHT,
    UNKNOWN_DEVICE,
    AMBIGUOUS_ORDER_OR_SIDE,
    INCONSISTENT_SYSTEM_VALUES,
}

/** Resolved physical button layout consumed by the combo tape UI. */
sealed interface ButtonLayout {
    /** Labels are anchored to the phone's physical edge(s) at the resolved Y coordinates. */
    data class Anchored(
        val power: ButtonPosition,
        val volumeUp: ButtonPosition,
        val volumeDown: ButtonPosition,
        val confidence: LayoutConfidence,
        val source: ButtonLayoutSource,
    ) : ButtonLayout

    /**
     * Neutral tape fallback: labels stay on the left without anchoring to the phone edge.
     * Used only when power and volume order could be swapped/ambiguous or the layout is unknown.
     */
    data class Neutral(
        val reason: NeutralReason,
    ) : ButtonLayout
}

/** Hardware identity and portrait screen height used to resolve button positions. */
data class DeviceInfo(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val screenHeightPx: Int,
)

/**
 * Raw values read from Android system/OEM resources before sentinel filtering and validation.
 *
 * Raw sentinel values (0 and 620) and out-of-bounds readings may be passed here; the pure
 * resolver discards them.
 */
data class SystemButtonReadings(
    val powerYPx: Int? = null,
    val volumeUpYPx: Int? = null,
    val volumeDownYPx: Int? = null,
    val volumeOnLeftSide: Boolean? = null,
) {
    companion object {
        val EMPTY = SystemButtonReadings()
    }
}
