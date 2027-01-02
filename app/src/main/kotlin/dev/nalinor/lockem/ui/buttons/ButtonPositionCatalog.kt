package dev.nalinor.lockem.ui.buttons

private const val MIN_RATIO = 0.0
private const val MAX_RATIO = 1.0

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

/** Default catalog stub until implementation is added. */
object DefaultButtonCatalog : ButtonCatalog {
    override val verifiedModels: List<VerifiedButtonModel> = emptyList()

    override fun findExactModel(deviceInfo: DeviceInfo): VerifiedButtonModel? = null

    override fun findSiblingModel(deviceInfo: DeviceInfo): VerifiedButtonModel? = null

    override fun resolveManufacturerRule(deviceInfo: DeviceInfo): ManufacturerRule? = null
}
