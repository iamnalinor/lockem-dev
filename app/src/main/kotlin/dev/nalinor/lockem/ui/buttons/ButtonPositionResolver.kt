package dev.nalinor.lockem.ui.buttons

/**
 * Pure physical button position resolver implementing Lockem's four-tier lookup order:
 * 1. Exact measurements from the verified model table.
 * 2. Exact coordinates from Android system/OEM resources (discarding 0 and 620 sentinels).
 * 3. Approximate layout from a sibling model in the same series, then manufacturer layout,
 *    anchored to any exact system power-button coordinate when available.
 * 4. Neutral tape fallback when relative order could be swapped or the device is unknown.
 */
class ButtonPositionResolver(
    private val catalog: ButtonCatalog = DefaultButtonCatalog,
) {
    fun resolve(
        deviceInfo: DeviceInfo,
        systemReadings: SystemButtonReadings = SystemButtonReadings.EMPTY,
    ): ButtonLayout {
        // Stub for TDD red run: fails behavioral assertions until lookup tiers are implemented.
        val invalidInput =
            deviceInfo.screenHeightPx <= 0 &&
                catalog.verifiedModels.isEmpty() &&
                systemReadings.powerYPx == null
        return if (invalidInput) {
            ButtonLayout.Neutral(NeutralReason.INVALID_SCREEN_HEIGHT)
        } else {
            ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE)
        }
    }

    companion object {
        /** Unset resource value returned by Android when a resource is missing or unconfigured. */
        const val SENTINEL_UNSET_PX: Int = 0

        /** Unoverridden AOSP default in SystemUI `physical_power_button_center_screen_location_y`. */
        const val SENTINEL_AOSP_DEFAULT_POWER_PX: Int = 620
    }
}
