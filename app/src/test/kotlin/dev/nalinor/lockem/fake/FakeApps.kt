package dev.nalinor.lockem.fake

import android.graphics.drawable.Drawable
import dev.nalinor.lockem.apps.AppCatalog
import dev.nalinor.lockem.apps.AppEntry
import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Hider
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.flow.MutableStateFlow

class FakeAppCatalog(
    initial: List<AppEntry>? = emptyList(),
) : AppCatalog {
    override val apps = MutableStateFlow(initial)
    val icons = mutableMapOf<String, Drawable>()

    override suspend fun protection(packageName: String): Protection =
        apps.value?.find { it.packageName == packageName }?.protection ?: Protection.UNKNOWN

    override suspend fun icon(packageName: String): Drawable? = icons[packageName]
}

/** Put an app into [failures] to make it refuse to hide or come back. */
class FakeHider(
    installed: Set<String> = emptySet(),
) : Hider {
    val apps = installed.associateWithTo(mutableMapOf()) { Presence.VISIBLE }
    val failures = mutableMapOf<String, HideResult>()

    override suspend fun hide(packageName: String): HideResult = move(packageName, Presence.HIDDEN)

    override suspend fun show(packageName: String): HideResult = move(packageName, Presence.VISIBLE)

    override suspend fun presence(packageName: String): Presence = apps[packageName] ?: Presence.GONE

    private fun move(
        packageName: String,
        to: Presence,
    ): HideResult {
        if (packageName !in apps) return HideResult.Gone
        failures[packageName]?.let { return it }
        apps[packageName] = to
        return HideResult.Done
    }
}
