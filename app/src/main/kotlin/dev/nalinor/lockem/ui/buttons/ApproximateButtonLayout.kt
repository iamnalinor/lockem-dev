package dev.nalinor.lockem.ui.buttons

import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_COORDINATE_PX = 1
private const val MIN_SPACING_RATIO = 0.01
private const val MIN_CLAMPED_SPAN_DIVISOR = 2

internal data class SanitizedReadings(
    val powerYPx: Int?,
    val volumeUpYPx: Int?,
    val volumeDownYPx: Int?,
    val volumeOnLeftSide: Boolean?,
)

private data class RawCoordinates(
    val powerY: Int,
    val volumeUpY: Int,
    val volumeDownY: Int,
)

private data class ApproximateTemplate(
    val coordinates: ButtonCoordinates,
    val sides: ButtonSides,
    val order: ButtonOrder,
    val volUpDeltaFromPowerPx: Int,
    val volDownDeltaFromPowerPx: Int,
    val source: ButtonLayoutSource,
)

/**
 * Tier 3 approximate coordinate calculator: scales sibling models or manufacturer profiles to the
 * actual screen height, anchors missing buttons to any exact Tier 2 system coordinates, and falls
 * back to [ButtonLayout.Neutral] if the relative order of power and volume cannot be preserved.
 */
internal object ApproximateButtonLayout {
    fun fromSibling(
        sibling: VerifiedButtonModel,
        readings: SanitizedReadings,
        screenHeightPx: Int,
    ): ButtonLayout {
        val coords = sibling.coordinates
        val scaled =
            ButtonCoordinates(
                powerYPx = scaleCoordinate(coords.powerYPx, coords.screenHeightPx, screenHeightPx),
                volumeUpYPx = scaleCoordinate(coords.volumeUpYPx, coords.screenHeightPx, screenHeightPx),
                volumeDownYPx = scaleCoordinate(coords.volumeDownYPx, coords.screenHeightPx, screenHeightPx),
                screenHeightPx = screenHeightPx,
            )
        val order =
            when {
                sibling.sides.power != sibling.sides.volume -> ButtonOrder.SPLIT_SIDES
                coords.powerYPx < coords.volumeUpYPx -> ButtonOrder.POWER_ABOVE_VOLUME
                else -> ButtonOrder.VOLUME_ABOVE_POWER
            }
        val volUpDelta = scaleDelta(coords.volumeUpYPx - coords.powerYPx, coords.screenHeightPx, screenHeightPx)
        val volDownDelta = scaleDelta(coords.volumeDownYPx - coords.powerYPx, coords.screenHeightPx, screenHeightPx)
        val template =
            ApproximateTemplate(
                coordinates = scaled,
                sides = sibling.sides,
                order = order,
                volUpDeltaFromPowerPx = volUpDelta,
                volDownDeltaFromPowerPx = volDownDelta,
                source = ButtonLayoutSource.SIBLING_MODEL,
            )
        return applyTemplate(template, readings, screenHeightPx)
    }

    fun fromProfile(
        profile: LayoutProfile,
        readings: SanitizedReadings,
        screenHeightPx: Int,
    ): ButtonLayout {
        val scaled =
            ButtonCoordinates(
                powerYPx = ratioToPx(profile.powerRatio, screenHeightPx),
                volumeUpYPx = ratioToPx(profile.volumeUpRatio, screenHeightPx),
                volumeDownYPx = ratioToPx(profile.volumeDownRatio, screenHeightPx),
                screenHeightPx = screenHeightPx,
            )
        val volUpDelta = ((profile.volumeUpRatio - profile.powerRatio) * screenHeightPx).roundToInt()
        val volDownDelta = ((profile.volumeDownRatio - profile.powerRatio) * screenHeightPx).roundToInt()
        val template =
            ApproximateTemplate(
                coordinates = scaled,
                sides = profile.sides,
                order = profile.order,
                volUpDeltaFromPowerPx = volUpDelta,
                volDownDeltaFromPowerPx = volDownDelta,
                source = ButtonLayoutSource.MANUFACTURER_LAYOUT,
            )
        return applyTemplate(template, readings, screenHeightPx)
    }

    fun scaleCoordinate(
        valuePx: Int,
        referenceHeightPx: Int,
        actualHeightPx: Int,
    ): Int =
        if (referenceHeightPx == actualHeightPx) {
            valuePx
        } else {
            (valuePx.toDouble() * actualHeightPx / referenceHeightPx)
                .roundToInt()
                .coerceIn(MIN_COORDINATE_PX, actualHeightPx - 1)
        }

    private fun applyTemplate(
        template: ApproximateTemplate,
        readings: SanitizedReadings,
        screenHeightPx: Int,
    ): ButtonLayout {
        // Known hardware sides from sibling/manufacturer rules take priority over custom-ROM UI prefs.
        val powerSide = template.sides.power
        val volumeSide = template.sides.volume
        val effectiveOrder = template.order

        val clamped =
            if (partialReadingsMatchOrder(readings, effectiveOrder)) {
                clampPreservingOrder(computeAnchoredCoordinates(template, readings), effectiveOrder, screenHeightPx)
            } else {
                null
            }

        return if (clamped == null) {
            ButtonLayout.Neutral(NeutralReason.INCONSISTENT_SYSTEM_VALUES)
        } else {
            ButtonLayout.Anchored(
                power = ButtonPosition(clamped.powerY, powerSide),
                volumeUp = ButtonPosition(clamped.volumeUpY, volumeSide),
                volumeDown = ButtonPosition(clamped.volumeDownY, volumeSide),
                confidence = LayoutConfidence.APPROXIMATE,
                source = template.source,
            )
        }
    }

    private fun computeAnchoredCoordinates(
        template: ApproximateTemplate,
        readings: SanitizedReadings,
    ): RawCoordinates {
        val coords = template.coordinates
        val volSpan = coords.volumeDownYPx - coords.volumeUpYPx
        return when {
            readings.powerYPx != null -> {
                RawCoordinates(
                    powerY = readings.powerYPx,
                    volumeUpY = readings.volumeUpYPx ?: (readings.powerYPx + template.volUpDeltaFromPowerPx),
                    volumeDownY = readings.volumeDownYPx ?: (readings.powerYPx + template.volDownDeltaFromPowerPx),
                )
            }

            readings.volumeUpYPx != null && readings.volumeDownYPx != null -> {
                RawCoordinates(
                    powerY = readings.volumeUpYPx - template.volUpDeltaFromPowerPx,
                    volumeUpY = readings.volumeUpYPx,
                    volumeDownY = readings.volumeDownYPx,
                )
            }

            readings.volumeUpYPx != null -> {
                RawCoordinates(
                    powerY = readings.volumeUpYPx - template.volUpDeltaFromPowerPx,
                    volumeUpY = readings.volumeUpYPx,
                    volumeDownY = readings.volumeUpYPx + volSpan,
                )
            }

            readings.volumeDownYPx != null -> {
                RawCoordinates(
                    powerY = readings.volumeDownYPx - template.volDownDeltaFromPowerPx,
                    volumeUpY = readings.volumeDownYPx - volSpan,
                    volumeDownY = readings.volumeDownYPx,
                )
            }

            else -> {
                RawCoordinates(
                    powerY = coords.powerYPx,
                    volumeUpY = coords.volumeUpYPx,
                    volumeDownY = coords.volumeDownYPx,
                )
            }
        }
    }

    private fun clampPreservingOrder(
        raw: RawCoordinates,
        order: ButtonOrder,
        screenHeightPx: Int,
    ): RawCoordinates? {
        val maxCoord = screenHeightPx - 1
        if (raw.powerY !in MIN_COORDINATE_PX..maxCoord) return null
        val minSpacing = maxOf(MIN_COORDINATE_PX, (screenHeightPx * MIN_SPACING_RATIO).roundToInt())
        val adjusted =
            when (order) {
                ButtonOrder.VOLUME_ABOVE_POWER -> {
                    val volDown = raw.volumeDownY.coerceAtLeast(MIN_COORDINATE_PX + minSpacing)
                    val volUp = raw.volumeUpY.coerceAtLeast(MIN_COORDINATE_PX)
                    if (volDown <= raw.powerY - minSpacing && volUp <= volDown - minSpacing) {
                        RawCoordinates(raw.powerY, volUp, volDown)
                    } else {
                        null
                    }
                }

                ButtonOrder.POWER_ABOVE_VOLUME -> {
                    val volUp = raw.volumeUpY.coerceAtMost(maxCoord - minSpacing)
                    val volDown = raw.volumeDownY.coerceAtMost(maxCoord)
                    if (volUp >= raw.powerY + minSpacing && volDown >= volUp + minSpacing) {
                        RawCoordinates(raw.powerY, volUp, volDown)
                    } else {
                        null
                    }
                }

                ButtonOrder.SPLIT_SIDES -> {
                    val volUp = raw.volumeUpY.coerceIn(MIN_COORDINATE_PX, maxCoord - minSpacing)
                    val volDown = raw.volumeDownY.coerceIn(volUp + minSpacing, maxCoord)
                    RawCoordinates(raw.powerY, volUp, volDown)
                }
            }
        return adjusted?.takeIf { coords ->
            val naturalSpan = maxOf(MIN_COORDINATE_PX, raw.volumeDownY - raw.volumeUpY)
            val shiftUp = abs(coords.volumeUpY - raw.volumeUpY)
            val shiftDown = abs(coords.volumeDownY - raw.volumeDownY)
            val clampedSpan = coords.volumeDownY - coords.volumeUpY
            val withinDistortionBudget =
                shiftUp <= naturalSpan &&
                    shiftDown <= naturalSpan &&
                    clampedSpan * MIN_CLAMPED_SPAN_DIVISOR >= naturalSpan
            withinDistortionBudget && isValidLayout(coords, order, screenHeightPx)
        }
    }

    private fun isValidLayout(
        coords: RawCoordinates,
        order: ButtonOrder,
        screenHeightPx: Int,
    ): Boolean {
        val inBounds =
            coords.powerY in MIN_COORDINATE_PX until screenHeightPx &&
                coords.volumeUpY in MIN_COORDINATE_PX until screenHeightPx &&
                coords.volumeDownY in MIN_COORDINATE_PX until screenHeightPx &&
                coords.volumeUpY < coords.volumeDownY
        return inBounds &&
            when (order) {
                ButtonOrder.POWER_ABOVE_VOLUME -> coords.powerY < coords.volumeUpY
                ButtonOrder.VOLUME_ABOVE_POWER -> coords.volumeDownY < coords.powerY
                ButtonOrder.SPLIT_SIDES -> true
            }
    }

    private fun partialReadingsMatchOrder(
        readings: SanitizedReadings,
        order: ButtonOrder,
    ): Boolean {
        val power = readings.powerYPx ?: return true
        val volUp = readings.volumeUpYPx
        val volDown = readings.volumeDownYPx
        return when (order) {
            ButtonOrder.POWER_ABOVE_VOLUME -> {
                (volUp == null || power < volUp) && (volDown == null || power < volDown)
            }

            ButtonOrder.VOLUME_ABOVE_POWER -> {
                (volUp == null || volUp < power) && (volDown == null || volDown < power)
            }

            ButtonOrder.SPLIT_SIDES -> {
                true
            }
        }
    }

    private fun scaleDelta(
        deltaPx: Int,
        referenceHeightPx: Int,
        actualHeightPx: Int,
    ): Int =
        if (referenceHeightPx == actualHeightPx) {
            deltaPx
        } else {
            (deltaPx.toDouble() * actualHeightPx / referenceHeightPx).roundToInt()
        }

    private fun ratioToPx(
        ratio: Double,
        screenHeightPx: Int,
    ): Int = (ratio * screenHeightPx).roundToInt().coerceIn(MIN_COORDINATE_PX, screenHeightPx - 1)
}
