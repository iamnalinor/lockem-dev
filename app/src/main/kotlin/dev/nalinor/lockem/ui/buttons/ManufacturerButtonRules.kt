package dev.nalinor.lockem.ui.buttons

// Typical Google Pixel ratios derived directly from measured Pixel 9a hardware proportions.
private const val PIXEL_POWER_RATIO = PIXEL_9A_POWER_Y_PX.toDouble() / PIXEL_9A_SCREEN_HEIGHT_PX
private const val PIXEL_VOLUME_UP_RATIO = PIXEL_9A_VOLUME_UP_Y_PX.toDouble() / PIXEL_9A_SCREEN_HEIGHT_PX
private const val PIXEL_VOLUME_DOWN_RATIO = PIXEL_9A_VOLUME_DOWN_Y_PX.toDouble() / PIXEL_9A_SCREEN_HEIGHT_PX

// Typical proportions for Volume-above-Power phones (power near mid-frame, volume rocker above).
private const val STANDARD_VAP_VOLUME_UP_RATIO = 0.30
private const val STANDARD_VAP_VOLUME_DOWN_RATIO = 0.37
private const val STANDARD_VAP_POWER_RATIO = 0.48

// Typical proportions for split-side phones (volume on left edge, power on right edge).
private const val SPLIT_VOLUME_UP_RATIO = 0.32
private const val SPLIT_VOLUME_DOWN_RATIO = 0.40
private const val SPLIT_POWER_RATIO = 0.44

private val EMULATOR_TOKENS =
    listOf("sdk_gphone", "generic", "ranchu", "goldfish", "emulator", "vsoc", "cuttlefish")
private val EMULATOR_DEVICE_PREFIXES = listOf("emu", "generic", "vsoc")

private val SAMSUNG_NOTE_10_MODEL_PREFIXES = listOf("sm-n970", "sm-n971", "sm-n975", "sm-n976", "galaxy note10")
private val SAMSUNG_NOTE_10_DEVICE_PREFIXES = listOf("d1", "d2")

private val SAMSUNG_S10_MODEL_PREFIXES = listOf("sm-g970", "sm-g973", "sm-g975", "sm-g977", "galaxy s10")
private val SAMSUNG_S10_DEVICE_PREFIXES = listOf("beyond")

private val NOTHING_SPLIT_MODELS = setOf("a063", "a065", "a142", "phone (1)", "phone (2)", "phone (2a)")
private val NOTHING_SPLIT_DEVICES = setOf("spacewar", "pong", "pacman")
private val NOTHING_RIGHT_MODELS = setOf("a059", "phone (3a)", "phone (3a) pro")
private val NOTHING_RIGHT_DEVICES = setOf("asteroids")

private val ONEPLUS_SPLIT_MODEL_PREFIXES =
    listOf("oneplus 7", "oneplus 8", "oneplus 9", "oneplus 10", "oneplus 11", "le21", "ne22", "cph244", "phb110")
private val ONEPLUS_RIGHT_MODEL_PREFIXES =
    listOf("oneplus 12", "oneplus 13", "cph257", "cph258", "cph265", "pjd110", "pjz110")

private val STANDARD_RIGHT_VAP_MANUFACTURERS =
    setOf("samsung", "xiaomi", "redmi", "poco", "motorola", "sony", "asus", "fairphone", "huawei", "honor")

private val AMBIGUOUS_MANUFACTURERS =
    mapOf(
        "nothing" to "Nothing switched from split left-volume (Phone 1/2/2a) to all-right (Phone 3a).",
        "oneplus" to "OnePlus switched from split left-volume (7-11) to all-right (12+).",
        "oppo" to "OPPO ships both split left-volume and all-right layouts across models.",
        "realme" to "Realme ships both split left-volume and all-right layouts across models.",
    )

/**
 * Documented series- and manufacturer-level button layout rules for Tier 3 approximate lookup.
 *
 * Returns [ManufacturerRule.Ambiguous] whenever an OEM changed button side or order across
 * generations and the model cannot be placed into a known series with confidence.
 */
internal object ManufacturerButtonRules {
    private val pixelTypicalProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.RIGHT),
            order = ButtonOrder.POWER_ABOVE_VOLUME,
            powerRatio = PIXEL_POWER_RATIO,
            volumeUpRatio = PIXEL_VOLUME_UP_RATIO,
            volumeDownRatio = PIXEL_VOLUME_DOWN_RATIO,
            source = "Google Pixel hardware layout (power above volume on right edge; ratios from Pixel 9a)",
        )

    private val rightVolumeAbovePowerProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.RIGHT),
            order = ButtonOrder.VOLUME_ABOVE_POWER,
            powerRatio = STANDARD_VAP_POWER_RATIO,
            volumeUpRatio = STANDARD_VAP_VOLUME_UP_RATIO,
            volumeDownRatio = STANDARD_VAP_VOLUME_DOWN_RATIO,
            source = "Standard Android right-edge volume-above-power hardware layout",
        )

    private val leftVolumeAbovePowerProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.LEFT, volume = ButtonSide.LEFT),
            order = ButtonOrder.VOLUME_ABOVE_POWER,
            powerRatio = STANDARD_VAP_POWER_RATIO,
            volumeUpRatio = STANDARD_VAP_VOLUME_UP_RATIO,
            volumeDownRatio = STANDARD_VAP_VOLUME_DOWN_RATIO,
            source = "Samsung Galaxy Note 10 official hardware layout (all buttons on left, volume above power)",
        )

    private val splitLeftVolumeRightPowerProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.LEFT),
            order = ButtonOrder.SPLIT_SIDES,
            powerRatio = SPLIT_POWER_RATIO,
            volumeUpRatio = SPLIT_VOLUME_UP_RATIO,
            volumeDownRatio = SPLIT_VOLUME_DOWN_RATIO,
            source = "Split-edge hardware layout (volume rocker on left edge, power button on right edge)",
        )

    fun resolve(deviceInfo: DeviceInfo): ManufacturerRule? {
        if (isEmulator(deviceInfo)) return null
        val manufacturer = deviceInfo.manufacturer.normalizedToken()
        val brand = deviceInfo.brand.normalizedToken()
        val model = deviceInfo.model.normalizedToken()
        val device = deviceInfo.device.normalizedToken()

        return resolveSeriesOverride(manufacturer, brand, model, device)
            ?: resolveGoogleRule(manufacturer, brand, model)
            ?: resolveGeneralManufacturerRule(manufacturer, brand)
    }

    fun isEmulator(deviceInfo: DeviceInfo): Boolean {
        val model = deviceInfo.model.normalizedToken()
        val device = deviceInfo.device.normalizedToken()
        return EMULATOR_TOKENS.any { token -> model.contains(token) || device.contains(token) } ||
            EMULATOR_DEVICE_PREFIXES.any { prefix -> device.startsWith(prefix) }
    }

    fun matchesVendor(
        manufacturer: String,
        brand: String,
        vendor: String,
    ): Boolean = manufacturer == vendor || brand == vendor

    private fun resolveSeriesOverride(
        manufacturer: String,
        brand: String,
        model: String,
        device: String,
    ): ManufacturerRule? =
        when {
            matchesVendor(manufacturer, brand, "samsung") && matchesSamsungNote10(model, device) -> {
                ManufacturerRule.Known(leftVolumeAbovePowerProfile)
            }

            matchesVendor(manufacturer, brand, "samsung") && matchesSamsungS10(model, device) -> {
                ManufacturerRule.Known(splitLeftVolumeRightPowerProfile)
            }

            matchesVendor(manufacturer, brand, "nothing") -> {
                resolveNothingRule(model, device)
            }

            matchesVendor(manufacturer, brand, "oneplus") -> {
                resolveOnePlusRule(model)
            }

            else -> {
                null
            }
        }

    private fun matchesSamsungNote10(
        model: String,
        device: String,
    ): Boolean =
        SAMSUNG_NOTE_10_MODEL_PREFIXES.any { model.startsWith(it) } ||
            SAMSUNG_NOTE_10_DEVICE_PREFIXES.any { device.startsWith(it) }

    private fun matchesSamsungS10(
        model: String,
        device: String,
    ): Boolean =
        SAMSUNG_S10_MODEL_PREFIXES.any { model.startsWith(it) } ||
            SAMSUNG_S10_DEVICE_PREFIXES.any { device.startsWith(it) }

    private fun resolveNothingRule(
        model: String,
        device: String,
    ): ManufacturerRule =
        when {
            model in NOTHING_SPLIT_MODELS || device in NOTHING_SPLIT_DEVICES -> {
                ManufacturerRule.Known(splitLeftVolumeRightPowerProfile)
            }

            model in NOTHING_RIGHT_MODELS || device in NOTHING_RIGHT_DEVICES -> {
                ManufacturerRule.Known(rightVolumeAbovePowerProfile)
            }

            else -> {
                ManufacturerRule.Ambiguous(AMBIGUOUS_MANUFACTURERS.getValue("nothing"))
            }
        }

    private fun resolveOnePlusRule(model: String): ManufacturerRule =
        when {
            ONEPLUS_SPLIT_MODEL_PREFIXES.any { model.startsWith(it) } -> {
                ManufacturerRule.Known(splitLeftVolumeRightPowerProfile)
            }

            ONEPLUS_RIGHT_MODEL_PREFIXES.any { model.startsWith(it) } -> {
                ManufacturerRule.Known(rightVolumeAbovePowerProfile)
            }

            else -> {
                ManufacturerRule.Ambiguous(AMBIGUOUS_MANUFACTURERS.getValue("oneplus"))
            }
        }

    private fun resolveGoogleRule(
        manufacturer: String,
        brand: String,
        model: String,
    ): ManufacturerRule? =
        if (matchesVendor(manufacturer, brand, "google") && model.contains("pixel")) {
            ManufacturerRule.Known(pixelTypicalProfile)
        } else {
            null
        }

    private fun resolveGeneralManufacturerRule(
        manufacturer: String,
        brand: String,
    ): ManufacturerRule? {
        val ambiguousReason = AMBIGUOUS_MANUFACTURERS[manufacturer] ?: AMBIGUOUS_MANUFACTURERS[brand]
        return when {
            ambiguousReason != null -> {
                ManufacturerRule.Ambiguous(ambiguousReason)
            }

            manufacturer in STANDARD_RIGHT_VAP_MANUFACTURERS || brand in STANDARD_RIGHT_VAP_MANUFACTURERS -> {
                ManufacturerRule.Known(rightVolumeAbovePowerProfile)
            }

            else -> {
                null
            }
        }
    }
}
