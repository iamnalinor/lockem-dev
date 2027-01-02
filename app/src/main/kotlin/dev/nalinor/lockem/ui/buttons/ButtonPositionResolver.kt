package dev.nalinor.lockem.ui.buttons

private const val MIN_COORDINATE_PX = 1

/**
 * Pure physical button position resolver implementing Lockem's four-tier lookup order:
 * 1. Exact measurements from the verified model table (scaled to actual screen height if needed).
 * 2. Exact coordinates from Android system/OEM resources (discarding 0, 620, and out-of-bounds).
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
        val screenHeight = deviceInfo.screenHeightPx
        return if (screenHeight <= 0) {
            ButtonLayout.Neutral(NeutralReason.INVALID_SCREEN_HEIGHT)
        } else {
            val exactModel = catalog.findExactModel(deviceInfo)
            if (exactModel != null) {
                resolveFromVerifiedModel(exactModel, screenHeight)
            } else {
                val sanitized = sanitizeReadings(systemReadings, screenHeight)
                resolveFromSystemResources(deviceInfo, sanitized)
                    ?: resolveApproximateOrNeutral(deviceInfo, sanitized)
            }
        }
    }

    private fun resolveFromVerifiedModel(
        model: VerifiedButtonModel,
        screenHeightPx: Int,
    ): ButtonLayout.Anchored {
        val coords = model.coordinates
        val powerY = ApproximateButtonLayout.scaleCoordinate(coords.powerYPx, coords.screenHeightPx, screenHeightPx)
        val volUpY = ApproximateButtonLayout.scaleCoordinate(coords.volumeUpYPx, coords.screenHeightPx, screenHeightPx)
        val volDownY =
            ApproximateButtonLayout.scaleCoordinate(coords.volumeDownYPx, coords.screenHeightPx, screenHeightPx)
        return ButtonLayout.Anchored(
            power = ButtonPosition(powerY, model.sides.power),
            volumeUp = ButtonPosition(volUpY, model.sides.volume),
            volumeDown = ButtonPosition(volDownY, model.sides.volume),
            confidence = LayoutConfidence.EXACT,
            source = ButtonLayoutSource.MODEL_TABLE,
        )
    }

    private fun resolveFromSystemResources(
        deviceInfo: DeviceInfo,
        readings: SanitizedReadings,
    ): ButtonLayout.Anchored? {
        val powerY = readings.powerYPx
        val volUpY = readings.volumeUpYPx
        val volDownY = readings.volumeDownYPx
        return if (powerY != null && volUpY != null && volDownY != null) {
            val sides = resolveSystemSides(deviceInfo, readings.volumeOnLeftSide)
            ButtonLayout.Anchored(
                power = ButtonPosition(powerY, sides.power),
                volumeUp = ButtonPosition(volUpY, sides.volume),
                volumeDown = ButtonPosition(volDownY, sides.volume),
                confidence = LayoutConfidence.EXACT,
                source = ButtonLayoutSource.SYSTEM_RESOURCES,
            )
        } else {
            null
        }
    }

    private fun resolveApproximateOrNeutral(
        deviceInfo: DeviceInfo,
        readings: SanitizedReadings,
    ): ButtonLayout {
        val screenHeight = deviceInfo.screenHeightPx
        val sibling = catalog.findSiblingModel(deviceInfo)
        return if (sibling != null) {
            ApproximateButtonLayout.fromSibling(sibling, readings, screenHeight)
        } else {
            when (val rule = catalog.resolveManufacturerRule(deviceInfo)) {
                is ManufacturerRule.Known -> {
                    ApproximateButtonLayout.fromProfile(rule.profile, readings, screenHeight)
                }

                is ManufacturerRule.Ambiguous -> {
                    ButtonLayout.Neutral(NeutralReason.AMBIGUOUS_ORDER_OR_SIDE)
                }

                null -> {
                    ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE)
                }
            }
        }
    }

    private fun resolveSystemSides(
        deviceInfo: DeviceInfo,
        volumeOnLeftSide: Boolean?,
    ): ButtonSides {
        val knownSides =
            catalog.findSiblingModel(deviceInfo)?.sides
                ?: (catalog.resolveManufacturerRule(deviceInfo) as? ManufacturerRule.Known)?.profile?.sides
        val basePower = knownSides?.power ?: ButtonSide.RIGHT
        val baseVolume = knownSides?.volume ?: ButtonSide.RIGHT
        val resolvedVolume =
            when (volumeOnLeftSide) {
                true -> ButtonSide.LEFT
                false -> ButtonSide.RIGHT
                null -> baseVolume
            }
        return ButtonSides(power = basePower, volume = resolvedVolume)
    }

    private fun sanitizeReadings(
        raw: SystemButtonReadings,
        screenHeightPx: Int,
    ): SanitizedReadings {
        val power = sanitizeValue(raw.powerYPx, screenHeightPx)
        val rawVolUp = sanitizeValue(raw.volumeUpYPx, screenHeightPx)
        val rawVolDown = sanitizeValue(raw.volumeDownYPx, screenHeightPx)
        val volumesConsistent = rawVolUp == null || rawVolDown == null || rawVolUp < rawVolDown
        return SanitizedReadings(
            powerYPx = power,
            volumeUpYPx = if (volumesConsistent) rawVolUp else null,
            volumeDownYPx = if (volumesConsistent) rawVolDown else null,
            volumeOnLeftSide = raw.volumeOnLeftSide,
        )
    }

    private fun sanitizeValue(
        value: Int?,
        screenHeightPx: Int,
    ): Int? =
        when {
            value == null -> null
            value == SENTINEL_UNSET_PX -> null
            value == SENTINEL_AOSP_DEFAULT_POWER_PX -> null
            value !in MIN_COORDINATE_PX until screenHeightPx -> null
            else -> value
        }

    companion object {
        /** Unset resource value returned by Android when a resource is missing or unconfigured. */
        const val SENTINEL_UNSET_PX: Int = 0

        /** Unoverridden AOSP default in SystemUI `physical_power_button_center_screen_location_y`. */
        const val SENTINEL_AOSP_DEFAULT_POWER_PX: Int = 620
    }
}
