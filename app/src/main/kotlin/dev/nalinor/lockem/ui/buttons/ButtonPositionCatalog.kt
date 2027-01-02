package dev.nalinor.lockem.ui.buttons

import java.util.Locale

private const val MIN_RATIO = 0.0
private const val MAX_RATIO = 1.0

// Verified Pixel 9a hardware measurements (1080x2424 px); see context/spec.md#L337.
internal const val PIXEL_9A_POWER_Y_PX = 730
internal const val PIXEL_9A_VOLUME_UP_Y_PX = 1038
internal const val PIXEL_9A_VOLUME_DOWN_Y_PX = 1204
internal const val PIXEL_9A_SCREEN_HEIGHT_PX = 2424

private val PIXEL_SERIES_REGEX = Regex("""\bpixel\s+(\d+)\b""")

/** Identifies a phone model and its series for exact and sibling lookup. */
data class ModelIdentity(
    val manufacturer: String,
    val series: String,
    val models: Set<String>,
    val devices: Set<String> = emptySet(),
) {
    init {
        require(manufacturer.isNotBlank()) { "Manufacturer must not be blank." }
        require(series.isNotBlank()) { "Series must not be blank." }
        require(models.isNotEmpty() || devices.isNotEmpty()) { "At least one model or device name is required." }
    }
}

/**
 * A verified physical button measurement for a specific phone model.
 *
 * Every row in the table must include a verifiable [source] naming the real hardware measurement
 * or documented official spec/overlay it came from.
 */
data class VerifiedButtonModel(
    val identity: ModelIdentity,
    val coordinates: ButtonCoordinates,
    val sides: ButtonSides,
    val source: String,
) {
    init {
        require(source.isNotBlank()) { "Every verified model entry must record its source." }
    }
}

/** Known relative placement of the power button and volume buttons. */
enum class ButtonOrder {
    POWER_ABOVE_VOLUME,
    VOLUME_ABOVE_POWER,
    SPLIT_SIDES,
}

/**
 * Typical layout profile for a manufacturer or hardware series when exact measurements are absent.
 *
 * Ratios are fractions of the portrait screen height in `(0.0, 1.0)`.
 */
data class LayoutProfile(
    val sides: ButtonSides,
    val order: ButtonOrder,
    val powerRatio: Double,
    val volumeUpRatio: Double,
    val volumeDownRatio: Double,
    val source: String,
) {
    init {
        require(source.isNotBlank()) { "Layout profile must record its source." }
        require(powerRatio > MIN_RATIO && powerRatio < MAX_RATIO) { "Power ratio must be in (0, 1)." }
        require(volumeUpRatio > MIN_RATIO && volumeUpRatio < MAX_RATIO) { "Volume up ratio must be in (0, 1)." }
        require(volumeDownRatio > MIN_RATIO && volumeDownRatio < MAX_RATIO) { "Volume down ratio must be in (0, 1)." }
        require(volumeUpRatio < volumeDownRatio) { "Volume up must sit above volume down." }
        when (order) {
            ButtonOrder.POWER_ABOVE_VOLUME -> {
                require(sides.power == sides.volume) { "POWER_ABOVE_VOLUME requires matching sides." }
                require(powerRatio < volumeUpRatio) { "Power must sit above volume up." }
            }

            ButtonOrder.VOLUME_ABOVE_POWER -> {
                require(sides.power == sides.volume) { "VOLUME_ABOVE_POWER requires matching sides." }
                require(volumeDownRatio < powerRatio) { "Volume down must sit above power." }
            }

            ButtonOrder.SPLIT_SIDES -> {
                require(sides.power != sides.volume) { "SPLIT_SIDES requires opposite sides." }
            }
        }
    }
}

/** Manufacturer- or series-level layout rule for Tier 3 approximate lookup. */
sealed interface ManufacturerRule {
    /** Relative order and edge placement are known with confidence. */
    data class Known(
        val profile: LayoutProfile,
    ) : ManufacturerRule

    /** Power and volume order or edge placement varies across models and cannot be guessed safely. */
    data class Ambiguous(
        val reason: String,
    ) : ManufacturerRule
}

/** Source of verified model tables, series matching, and manufacturer layout rules. */
interface ButtonCatalog {
    val verifiedModels: List<VerifiedButtonModel>

    fun findExactModel(deviceInfo: DeviceInfo): VerifiedButtonModel?

    fun findSiblingModel(deviceInfo: DeviceInfo): VerifiedButtonModel?

    fun resolveManufacturerRule(deviceInfo: DeviceInfo): ManufacturerRule?
}

/**
 * Default catalog containing verified hardware button measurements and documented OEM layouts.
 *
 * Only real, verifiable measurements belong in [verifiedModels]; never add fabricated pixel rows.
 */
object DefaultButtonCatalog : ButtonCatalog {
    override val verifiedModels: List<VerifiedButtonModel> =
        listOf(
            VerifiedButtonModel(
                identity =
                    ModelIdentity(
                        manufacturer = "google",
                        series = "pixel-9",
                        models = setOf("Pixel 9a"),
                        devices = setOf("tegu"),
                    ),
                coordinates =
                    ButtonCoordinates(
                        powerYPx = PIXEL_9A_POWER_Y_PX,
                        volumeUpYPx = PIXEL_9A_VOLUME_UP_Y_PX,
                        volumeDownYPx = PIXEL_9A_VOLUME_DOWN_Y_PX,
                        screenHeightPx = PIXEL_9A_SCREEN_HEIGHT_PX,
                    ),
                sides = ButtonSides(power = ButtonSide.RIGHT, volume = ButtonSide.RIGHT),
                source = "Measured on real Pixel 9a hardware (1080x2424 px); context/spec.md#L337",
            ),
        )

    override fun findExactModel(deviceInfo: DeviceInfo): VerifiedButtonModel? {
        if (ManufacturerButtonRules.isEmulator(deviceInfo)) return null
        val manufacturer = deviceInfo.manufacturer.normalizedToken()
        val brand = deviceInfo.brand.normalizedToken()
        val model = deviceInfo.model.normalizedToken()
        val device = deviceInfo.device.normalizedToken()
        return verifiedModels.firstOrNull { entry ->
            val entryVendor = entry.identity.manufacturer.normalizedToken()
            val vendorMatches = entryVendor == manufacturer || entryVendor == brand
            val deviceMatches = device.isNotEmpty() && entry.identity.devices.any { it.normalizedToken() == device }
            val modelMatches = model.isNotEmpty() && entry.identity.models.any { it.normalizedToken() == model }
            vendorMatches && (deviceMatches || modelMatches)
        }
    }

    override fun findSiblingModel(deviceInfo: DeviceInfo): VerifiedButtonModel? {
        val series = extractSeries(deviceInfo) ?: return null
        val manufacturer = deviceInfo.manufacturer.normalizedToken()
        val brand = deviceInfo.brand.normalizedToken()
        return verifiedModels.firstOrNull { entry ->
            val entryVendor = entry.identity.manufacturer.normalizedToken()
            val vendorMatches = entryVendor == manufacturer || entryVendor == brand
            vendorMatches && entry.identity.series.normalizedToken() == series
        }
    }

    override fun resolveManufacturerRule(deviceInfo: DeviceInfo): ManufacturerRule? =
        ManufacturerButtonRules.resolve(deviceInfo)

    private fun extractSeries(deviceInfo: DeviceInfo): String? {
        val isGooglePhone =
            !ManufacturerButtonRules.isEmulator(deviceInfo) &&
                !ManufacturerButtonRules.isTablet(deviceInfo) &&
                ManufacturerButtonRules.matchesVendor(
                    deviceInfo.manufacturer.normalizedToken(),
                    deviceInfo.brand.normalizedToken(),
                    "google",
                )
        return if (isGooglePhone) {
            PIXEL_SERIES_REGEX.find(deviceInfo.model.normalizedToken())?.let { match ->
                "pixel-${match.groupValues[1]}"
            }
        } else {
            null
        }
    }
}

internal fun String.normalizedToken(): String = trim().lowercase(Locale.US)
