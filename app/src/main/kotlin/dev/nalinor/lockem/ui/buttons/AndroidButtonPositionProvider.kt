package dev.nalinor.lockem.ui.buttons

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import android.view.WindowManager
import kotlin.math.roundToInt

private const val ANDROID_PACKAGE = "android"
private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
private const val GOOGLE_SYSTEM_UI_PACKAGE = "com.google.android.systemui"
private const val GOOGLE_CONFIG_OVERLAY_PACKAGE = "com.google.android.overlay.googleconfig"
private const val PIXEL_TIPS_PACKAGE = "com.google.android.apps.tips"

private const val POWER_Y_RESOURCE = "physical_power_button_center_screen_location_y"
private const val VOLUME_UP_Y_RESOURCE = "physical_volume_up_button_center_screen_location_y"
private const val VOLUME_DOWN_Y_RESOURCE = "physical_volume_down_button_center_screen_location_y"
private const val AUDIO_PANEL_LEFT_RESOURCE = "config_audioPanelOnLeftSide"

private const val TYPE_DIMEN = "dimen"
private const val TYPE_INTEGER = "integer"
private const val TYPE_BOOL = "bool"

private data class ResourceCandidate(
    val packageName: String,
    val resourceName: String,
)

private val POWER_CANDIDATES =
    listOf(
        ResourceCandidate(SYSTEM_UI_PACKAGE, POWER_Y_RESOURCE),
        ResourceCandidate(GOOGLE_SYSTEM_UI_PACKAGE, POWER_Y_RESOURCE),
        ResourceCandidate(ANDROID_PACKAGE, POWER_Y_RESOURCE),
    )

private val VOLUME_UP_CANDIDATES =
    listOf(
        ResourceCandidate(SYSTEM_UI_PACKAGE, VOLUME_UP_Y_RESOURCE),
        ResourceCandidate(GOOGLE_SYSTEM_UI_PACKAGE, VOLUME_UP_Y_RESOURCE),
        ResourceCandidate(GOOGLE_CONFIG_OVERLAY_PACKAGE, VOLUME_UP_Y_RESOURCE),
        ResourceCandidate(PIXEL_TIPS_PACKAGE, VOLUME_UP_Y_RESOURCE),
        ResourceCandidate(ANDROID_PACKAGE, VOLUME_UP_Y_RESOURCE),
    )

private val VOLUME_DOWN_CANDIDATES =
    listOf(
        ResourceCandidate(SYSTEM_UI_PACKAGE, VOLUME_DOWN_Y_RESOURCE),
        ResourceCandidate(GOOGLE_SYSTEM_UI_PACKAGE, VOLUME_DOWN_Y_RESOURCE),
        ResourceCandidate(GOOGLE_CONFIG_OVERLAY_PACKAGE, VOLUME_DOWN_Y_RESOURCE),
        ResourceCandidate(PIXEL_TIPS_PACKAGE, VOLUME_DOWN_Y_RESOURCE),
        ResourceCandidate(ANDROID_PACKAGE, VOLUME_DOWN_Y_RESOURCE),
    )

private val VOLUME_LEFT_CANDIDATES =
    listOf(
        ResourceCandidate(SYSTEM_UI_PACKAGE, AUDIO_PANEL_LEFT_RESOURCE),
        ResourceCandidate(GOOGLE_SYSTEM_UI_PACKAGE, AUDIO_PANEL_LEFT_RESOURCE),
    )

/**
 * Android adapter that gathers [DeviceInfo] and raw [SystemButtonReadings] from [Build],
 * [WindowManager], and system/OEM [Resources], then delegates all tiering and fallback logic
 * to the pure [ButtonPositionResolver].
 */
class AndroidButtonPositionProvider(
    private val context: Context,
    private val resolver: ButtonPositionResolver = ButtonPositionResolver(),
) {
    fun resolve(): ButtonLayout = resolver.resolve(readDeviceInfo(), readSystemReadings())

    fun readDeviceInfo(): DeviceInfo =
        DeviceInfo(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            screenHeightPx = readPortraitScreenHeightPx(),
        )

    fun readSystemReadings(): SystemButtonReadings =
        SystemButtonReadings(
            powerYPx = probeCoordinate(POWER_CANDIDATES),
            volumeUpYPx = probeCoordinate(VOLUME_UP_CANDIDATES),
            volumeDownYPx = probeCoordinate(VOLUME_DOWN_CANDIDATES),
            volumeOnLeftSide = probeBoolean(VOLUME_LEFT_CANDIDATES),
        )

    private fun readPortraitScreenHeightPx(): Int {
        val windowManager = context.getSystemService(WindowManager::class.java)
        val bounds = windowManager?.maximumWindowMetrics?.bounds
        val windowHeight = if (bounds != null) maxOf(bounds.width(), bounds.height()) else 0
        return if (windowHeight > 0) {
            windowHeight
        } else {
            val metrics = context.resources.displayMetrics
            maxOf(metrics.widthPixels, metrics.heightPixels)
        }
    }

    private fun probeCoordinate(candidates: List<ResourceCandidate>): Int? {
        var fallbackSentinel: Int? = null
        for (candidate in candidates) {
            val value = readPixelResource(candidate) ?: continue
            val isSentinel =
                value == ButtonPositionResolver.SENTINEL_UNSET_PX ||
                    value == ButtonPositionResolver.SENTINEL_AOSP_DEFAULT_POWER_PX
            if (!isSentinel && value > 0) return value
            if (fallbackSentinel == null) fallbackSentinel = value
        }
        return fallbackSentinel
    }

    private fun probeBoolean(candidates: List<ResourceCandidate>): Boolean? =
        candidates.firstNotNullOfOrNull(::readBooleanResource)

    private fun readPixelResource(candidate: ResourceCandidate): Int? {
        val resources = loadPackageResources(candidate.packageName) ?: return null
        val dimenId = findResourceId(resources, candidate.resourceName, TYPE_DIMEN, candidate.packageName)
        return try {
            if (dimenId != 0) {
                resources.getDimension(dimenId).roundToInt()
            } else {
                val intId = findResourceId(resources, candidate.resourceName, TYPE_INTEGER, candidate.packageName)
                if (intId != 0) resources.getInteger(intId) else null
            }
        } catch (_: Resources.NotFoundException) {
            null
        }
    }

    private fun readBooleanResource(candidate: ResourceCandidate): Boolean? {
        val resources = loadPackageResources(candidate.packageName) ?: return null
        val boolId = findResourceId(resources, candidate.resourceName, TYPE_BOOL, candidate.packageName)
        return if (boolId == 0) {
            null
        } else {
            try {
                resources.getBoolean(boolId)
            } catch (_: Resources.NotFoundException) {
                null
            }
        }
    }

    private fun loadPackageResources(packageName: String): Resources? =
        if (packageName == ANDROID_PACKAGE) {
            Resources.getSystem()
        } else {
            try {
                context.packageManager.getResourcesForApplication(packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }

    // Foreign system packages (SystemUI, Google overlays) are not compiled into our R class,
    // so dynamic lookup by resource name is the only way to inspect OEM button coordinates.
    @SuppressLint("DiscouragedApi")
    private fun findResourceId(
        resources: Resources,
        name: String,
        type: String,
        packageName: String,
    ): Int = resources.getIdentifier(name, type, packageName)
}
