package dev.nalinor.lockem.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.components.AppIcon
import dev.nalinor.lockem.ui.components.CheckboxRow
import dev.nalinor.lockem.ui.components.ListRow
import dev.nalinor.lockem.ui.components.LockemLogo

/** The apps of the mockup. Plain colours stand in for their icons, which belong to other companies. */
internal enum class SampleApp(
    val label: String,
    val id: String,
    private val color: Long,
) {
    Chrome("Chrome", "com.android.chrome", color = 0xFFDB4437),
    Discord("Discord", "com.discord", color = 0xFF5865F2),
    Gmail("Gmail", "com.google.android.gm", color = 0xFFEA4335),
    Google("Google", "com.google.android.googlequicksearchbox", color = 0xFF4285F4),
    Keep("Google Keep", "com.google.android.keep", color = 0xFFFBBC04),
    Photos("Google Photos", "com.google.android.apps.photos", color = 0xFF34A853),
    Instagram("Instagram", "com.instagram.android", color = 0xFFC13584),
    Maps("Maps", "com.google.android.apps.maps", color = 0xFF1E8E3E),
    Reddit("Reddit", "com.reddit.frontpage", color = 0xFFFF4500),
    Signal("Signal", "org.thoughtcrime.securesms", color = 0xFF3A46FF),
    Telegram("Telegram", "org.telegram.messenger", color = 0xFF2AABEE),
    Tinder("Tinder", "com.tinder", color = 0xFFD0021B),
    ;

    val painter: Painter get() = ColorPainter(Color(color))
}

@Composable
internal fun SampleAppRow(app: SampleApp) {
    ListRow(app.label, supporting = app.id, leading = { AppIcon(app.painter) })
}

@Composable
internal fun SampleCheckboxRow(
    app: SampleApp,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    CheckboxRow(
        title = app.label,
        checked = checked,
        onCheckedChange = onCheckedChange,
        supporting = app.id,
        leading = { AppIcon(app.painter) },
    )
}

/** Lockem itself is always the first app in a list. */
@Composable
internal fun SelfRow() {
    ListRow(stringResource(R.string.app_name), supporting = selfText(), leading = { LockemLogo(size = 34.dp) })
}

@Composable
internal fun SelfCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    CheckboxRow(
        title = stringResource(R.string.app_name),
        checked = checked,
        onCheckedChange = onCheckedChange,
        supporting = selfText(),
        leading = { LockemLogo(size = 34.dp) },
    )
}

@Composable
@ReadOnlyComposable
private fun selfText() = stringResource(R.string.gallery_app_self_text, stringResource(R.string.system_name))
