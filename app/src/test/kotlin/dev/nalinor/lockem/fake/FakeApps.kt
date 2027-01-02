package dev.nalinor.lockem.fake

import android.graphics.drawable.Drawable
import dev.nalinor.lockem.apps.AppEntry
import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.core.RecoveryPlatform
import dev.nalinor.lockem.hide.HideResult
import dev.nalinor.lockem.hide.Hider
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.flow.MutableStateFlow

class FakeAppCatalog(
    initial: List<AppEntry>? = emptyList(),
) : RecoveryPlatform {
    override val packageName = "app.lockem"
    override var isOwner = false
    var visible = true
    var restoreFails = false

    override suspend fun refresh(): Boolean = apps.value != null

    override fun launcherVisible() = visible

    override fun restoreLauncher(): Boolean {
        if (restoreFails) return false
        visible = true
        return visible
    }

    override val apps = MutableStateFlow(initial)
    val icons = mutableMapOf<String, Drawable>()
    val roles = mutableMapOf<String, Protection>()

    override suspend fun protection(packageName: String): Protection =
        roles[packageName] ?: apps.value?.find { it.packageName == packageName }?.protection ?: Protection.UNKNOWN

    override suspend fun icon(packageName: String): Drawable? = icons[packageName]
}

/** Put an app into [failures] to make it refuse to hide or come back. */
class FakeHider(
    installed: Set<String> = emptySet(),
) : Hider {
    val apps = installed.associateWithTo(mutableMapOf()) { Presence.VISIBLE }
    val failures = mutableMapOf<String, HideResult>()
    val commands = mutableListOf<String>()
    var afterMove: ((String, Presence) -> Unit)? = null

    override suspend fun hide(packageName: String): HideResult = move(packageName, Presence.HIDDEN)

    override suspend fun show(packageName: String): HideResult = move(packageName, Presence.VISIBLE)

    override suspend fun presence(packageName: String): Presence = apps[packageName] ?: Presence.GONE

    private fun move(
        packageName: String,
        to: Presence,
    ): HideResult {
        commands += packageName
        if (packageName !in apps) return HideResult.Gone
        failures[packageName]?.let { return it }
        apps[packageName] = to
        afterMove?.invoke(packageName, to)
        return HideResult.Done
    }
}
