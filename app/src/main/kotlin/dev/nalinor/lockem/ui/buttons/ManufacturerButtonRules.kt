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

private const val SAMSUNG_MANUALS_URL = "https://www.samsung.com/us/support/downloads/"
private const val PIXEL_DIAGRAMS_URL = "https://support.google.com/pixelphone/answer/7157629"
private const val NOTHING_SUPPORT_URL = "https://nothing.tech/pages/support-centre"
private const val ONEPLUS_MANUALS_URL = "https://www.oneplus.com/support/manuals"
private const val XIAOMI_GUIDES_URL = "https://www.mi.com/global/support/user-guide/"
private const val MOTOROLA_SUPPORT_URL = "https://en-us.support.motorola.com/"
private const val SONY_HELPGUIDE_URL = "https://helpguide.sony.net/"

private val EMULATOR_TOKENS =
    listOf("sdk_gphone", "generic", "ranchu", "goldfish", "emulator", "vsoc", "cuttlefish")
private val EMULATOR_DEVICE_PREFIXES = listOf("emu", "generic", "vsoc")

private val TABLET_WORD_REGEX = Regex("""\b(tablet|pad|tab)\b""")
private val TABLET_DEVICE_TOKENS = setOf("tangorpro")
private val SAMSUNG_TABLET_MODEL_PREFIXES = listOf("sm-t", "sm-x")

private val SAMSUNG_NOTE_10_MODEL_PREFIXES = listOf("sm-n970", "sm-n971", "sm-n975", "sm-n976", "galaxy note10")
private val SAMSUNG_NOTE_10_DEVICE_PREFIXES = listOf("d1", "d2")

private val SAMSUNG_S10_MODEL_PREFIXES = listOf("sm-g970", "sm-g973", "sm-g975", "sm-g977", "galaxy s10")
private val SAMSUNG_S10_DEVICE_PREFIXES = listOf("beyond")

// Nothing Phone (1), (2), (2a), (3a), and (3a) Pro all place volume on the left and power on the right.
private val NOTHING_SPLIT_MODELS =
    setOf("a063", "a065", "a142", "a059", "phone (1)", "phone (2)", "phone (2a)", "phone (3a)", "phone (3a) pro")
private val NOTHING_SPLIT_DEVICES = setOf("spacewar", "pong", "pacman", "asteroids")

private val ONEPLUS_SPLIT_MODEL_PREFIXES =
    listOf("oneplus 7", "oneplus 8", "oneplus 9", "oneplus 10", "oneplus 11", "le21", "ne22", "cph244", "phb110")
private val ONEPLUS_RIGHT_MODEL_PREFIXES =
    listOf("oneplus 12", "oneplus 13", "cph257", "cph258", "cph265", "pjd110", "pjz110")

private val VERIFIED_RIGHT_VAP_SOURCES =
    mapOf(
        "samsung" to "$SAMSUNG_MANUALS_URL (Galaxy S20+/Note20/A/Z/M/F manuals: volume above side key on right)",
        "xiaomi" to "$XIAOMI_GUIDES_URL (Xiaomi phone user guides: volume above power on right edge)",
        "redmi" to "$XIAOMI_GUIDES_URL (Redmi phone user guides: volume above power on right edge)",
        "poco" to "$XIAOMI_GUIDES_URL (POCO phone user guides: volume above power on right edge)",
        "motorola" to "$MOTOROLA_SUPPORT_URL (Motorola phone user guides: volume above power on right edge)",
        "sony" to "$SONY_HELPGUIDE_URL (Sony Xperia Help Guides: volume/zoom above power on right edge)",
    )

private val AMBIGUOUS_MANUFACTURERS =
    mapOf(
        "nothing" to "Unlisted Nothing models are unverified; confirmed split-edge models are Phone (1)/(2)/(2a)/(3a).",
        "oneplus" to "OnePlus switched from split left-volume (7-11) to all-right (12+).",
        "oppo" to "OPPO ships both split left-volume and all-right layouts across models.",
        "realme" to "Realme ships both split left-volume and all-right layouts across models.",
        "fairphone" to "Fairphone switched from split left-volume (Fairphone 3) to all-right (Fairphone 4/5).",
        "asus" to "ASUS phone button layout is not verified across all models against official manuals.",
        "huawei" to "Huawei models vary (including virtual volume rockers on Mate 30 Pro).",
        "honor" to "Honor phone button layout is not verified across all models against official manuals.",
    )

/**
 * Documented series- and manufacturer-level button layout rules for Tier 3 approximate lookup.
 *
 * Every [ManufacturerRule.Known] profile carries a verifiable official documentation URL.
 * Returns [ManufacturerRule.Ambiguous] whenever an OEM changed button side or order across
 * generations, for tablets/pads, or when the model cannot be placed with confidence.
 */
internal object ManufacturerButtonRules {
    private val pixelTypicalProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.RIGHT),
            order = ButtonOrder.POWER_ABOVE_VOLUME,
            powerRatio = PIXEL_POWER_RATIO,
            volumeUpRatio = PIXEL_VOLUME_UP_RATIO,
            volumeDownRatio = PIXEL_VOLUME_DOWN_RATIO,
            source = "$PIXEL_DIAGRAMS_URL (Pixel hardware diagrams; ratios from Pixel 9a in context/spec.md#L337)",
        )

    private val samsungNote10Profile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.LEFT, volume = ButtonSide.LEFT),
            order = ButtonOrder.VOLUME_ABOVE_POWER,
            powerRatio = STANDARD_VAP_POWER_RATIO,
            volumeUpRatio = STANDARD_VAP_VOLUME_UP_RATIO,
            volumeDownRatio = STANDARD_VAP_VOLUME_DOWN_RATIO,
            source = "$SAMSUNG_MANUALS_URL (Galaxy Note10 user manual: volume and side keys on left edge)",
        )

    private val samsungS10Profile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.LEFT),
            order = ButtonOrder.SPLIT_SIDES,
            powerRatio = SPLIT_POWER_RATIO,
            volumeUpRatio = SPLIT_VOLUME_UP_RATIO,
            volumeDownRatio = SPLIT_VOLUME_DOWN_RATIO,
            source = "$SAMSUNG_MANUALS_URL (Galaxy S10 user manual: volume on left edge, power on right edge)",
        )

    private val nothingSplitProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.LEFT),
            order = ButtonOrder.SPLIT_SIDES,
            powerRatio = SPLIT_POWER_RATIO,
            volumeUpRatio = SPLIT_VOLUME_UP_RATIO,
            volumeDownRatio = SPLIT_VOLUME_DOWN_RATIO,
            source = "$NOTHING_SUPPORT_URL (Nothing Phone (1)/(2)/(2a)/(3a)/(3a) Pro guides: volume left, power right)",
        )

    private val onePlusSplitProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.LEFT),
            order = ButtonOrder.SPLIT_SIDES,
            powerRatio = SPLIT_POWER_RATIO,
            volumeUpRatio = SPLIT_VOLUME_UP_RATIO,
            volumeDownRatio = SPLIT_VOLUME_DOWN_RATIO,
            source = "$ONEPLUS_MANUALS_URL (OnePlus 7-11 user manuals: volume on left edge, power on right edge)",
        )

    private val onePlusRightProfile =
        LayoutProfile(
            sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.RIGHT),
            order = ButtonOrder.VOLUME_ABOVE_POWER,
            powerRatio = STANDARD_VAP_POWER_RATIO,
            volumeUpRatio = STANDARD_VAP_VOLUME_UP_RATIO,
            volumeDownRatio = STANDARD_VAP_VOLUME_DOWN_RATIO,
            source = "$ONEPLUS_MANUALS_URL (OnePlus 12-13 user manuals: volume above power on right edge)",
        )

    private val verifiedRightVapProfiles: Map<String, LayoutProfile> =
        VERIFIED_RIGHT_VAP_SOURCES.mapValues { (_, sourceUrl) ->
            LayoutProfile(
                sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.RIGHT),
                order = ButtonOrder.VOLUME_ABOVE_POWER,
                powerRatio = STANDARD_VAP_POWER_RATIO,
                volumeUpRatio = STANDARD_VAP_VOLUME_UP_RATIO,
                volumeDownRatio = STANDARD_VAP_VOLUME_DOWN_RATIO,
                source = sourceUrl,
            )
        }

    fun resolve(deviceInfo: DeviceInfo): ManufacturerRule? =
        when {
            isEmulator(deviceInfo) -> {
                null
            }

            isTablet(deviceInfo) -> {
                ManufacturerRule.Ambiguous(
                    "Tablets place physical buttons on different edges depending on orientation.",
                )
            }

            else -> {
                val manufacturer = deviceInfo.manufacturer.normalizedToken()
                val brand = deviceInfo.brand.normalizedToken()
                val model = deviceInfo.model.normalizedToken()
                val device = deviceInfo.device.normalizedToken()
                resolveSeriesOverride(manufacturer, brand, model, device)
                    ?: resolveGoogleRule(manufacturer, brand, model)
                    ?: resolveGeneralManufacturerRule(manufacturer, brand)
            }
        }

    fun isEmulator(deviceInfo: DeviceInfo): Boolean {
        val model = deviceInfo.model.normalizedToken()
        val device = deviceInfo.device.normalizedToken()
        return EMULATOR_TOKENS.any { token -> model.contains(token) || device.contains(token) } ||
            EMULATOR_DEVICE_PREFIXES.any { prefix -> device.startsWith(prefix) }
    }

    fun isTablet(deviceInfo: DeviceInfo): Boolean {
        val manufacturer = deviceInfo.manufacturer.normalizedToken()
        val brand = deviceInfo.brand.normalizedToken()
        val model = deviceInfo.model.normalizedToken()
        val device = deviceInfo.device.normalizedToken()
        val isSamsungTablet =
            matchesVendor(manufacturer, brand, "samsung") &&
                SAMSUNG_TABLET_MODEL_PREFIXES.any { model.startsWith(it) }
        return TABLET_WORD_REGEX.containsMatchIn(model) ||
            device in TABLET_DEVICE_TOKENS ||
            isSamsungTablet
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
    ): ManufacturerRule? {
        val isSamsung = matchesVendor(manufacturer, brand, "samsung")
        val note10Match =
            matchesAnyPrefix(model, SAMSUNG_NOTE_10_MODEL_PREFIXES) ||
                matchesAnyPrefix(device, SAMSUNG_NOTE_10_DEVICE_PREFIXES)
        val s10Match =
            matchesAnyPrefix(model, SAMSUNG_S10_MODEL_PREFIXES) ||
                matchesAnyPrefix(device, SAMSUNG_S10_DEVICE_PREFIXES)
        return when {
            isSamsung && note10Match -> {
                ManufacturerRule.Known(samsungNote10Profile)
            }

            isSamsung && s10Match -> {
                ManufacturerRule.Known(samsungS10Profile)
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
    }

    private fun matchesAnyPrefix(
        value: String,
        prefixes: List<String>,
    ): Boolean = prefixes.any { value.startsWith(it) }

    private fun resolveNothingRule(
        model: String,
        device: String,
    ): ManufacturerRule =
        if (model in NOTHING_SPLIT_MODELS || device in NOTHING_SPLIT_DEVICES) {
            ManufacturerRule.Known(nothingSplitProfile)
        } else {
            ManufacturerRule.Ambiguous(AMBIGUOUS_MANUFACTURERS.getValue("nothing"))
        }

    private fun resolveOnePlusRule(model: String): ManufacturerRule =
        when {
            ONEPLUS_SPLIT_MODEL_PREFIXES.any { model.startsWith(it) } -> {
                ManufacturerRule.Known(onePlusSplitProfile)
            }

            ONEPLUS_RIGHT_MODEL_PREFIXES.any { model.startsWith(it) } -> {
                ManufacturerRule.Known(onePlusRightProfile)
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
        val verifiedProfile = verifiedRightVapProfiles[manufacturer] ?: verifiedRightVapProfiles[brand]
        return when {
            ambiguousReason != null -> {
                ManufacturerRule.Ambiguous(ambiguousReason)
            }

            verifiedProfile != null -> {
                ManufacturerRule.Known(verifiedProfile)
            }

            else -> {
                null
            }
        }
    }
}
