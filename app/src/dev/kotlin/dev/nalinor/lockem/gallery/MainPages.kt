package dev.nalinor.lockem.gallery

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.components.BackBar
import dev.nalinor.lockem.ui.components.BigRow
import dev.nalinor.lockem.ui.components.BrandBar
import dev.nalinor.lockem.ui.components.ButtonKind
import dev.nalinor.lockem.ui.components.ChoiceRow
import dev.nalinor.lockem.ui.components.ComboRow
import dev.nalinor.lockem.ui.components.EditButton
import dev.nalinor.lockem.ui.components.HeaderTone
import dev.nalinor.lockem.ui.components.IconButton
import dev.nalinor.lockem.ui.components.KeyValueRow
import dev.nalinor.lockem.ui.components.LockemButton
import dev.nalinor.lockem.ui.components.LockemIcons
import dev.nalinor.lockem.ui.components.LockemScreen
import dev.nalinor.lockem.ui.components.NumberedRow
import dev.nalinor.lockem.ui.components.ScreenHeader
import dev.nalinor.lockem.ui.components.ScreenScope
import dev.nalinor.lockem.ui.components.SectionLabel
import dev.nalinor.lockem.ui.components.SwitchRow
import dev.nalinor.lockem.ui.components.hangOut

private val LockedApps = listOf(SampleApp.Photos, SampleApp.Signal, SampleApp.Telegram, SampleApp.Tinder)

/** The main button of each home page opens the next state of the home screen. */
@Composable
internal fun HomePage(onOpen: (GalleryPage) -> Unit) {
    HomeScreen(
        header = {
            ScreenHeader(
                stringResource(R.string.gallery_home_title),
                supporting = stringResource(R.string.gallery_home_text),
            )
        },
        onOpen = onOpen,
    ) {
        LockemButton(
            stringResource(R.string.gallery_home_lock),
            onClick = { onOpen(GalleryPage.HomeLocked) },
            icon = LockemIcons.Lock,
        )
    }
}

@Composable
internal fun HomeLockedPage(onOpen: (GalleryPage) -> Unit) {
    HomeScreen(
        header = {
            ScreenHeader(
                stringResource(R.string.gallery_home_locked_title),
                tone = HeaderTone.Locked,
                supporting = stringResource(R.string.gallery_home_locked_text),
            )
        },
        onOpen = onOpen,
    ) {
        LockemButton(
            stringResource(R.string.gallery_home_unlock),
            onClick = { onOpen(GalleryPage.HomeNoAdb) },
            icon = LockemIcons.Unlock,
        )
    }
}

@Composable
internal fun HomeNoAdbPage(onOpen: (GalleryPage) -> Unit) {
    HomeScreen(
        header = {
            ScreenHeader(
                stringResource(R.string.gallery_home_no_adb_title),
                tone = HeaderTone.Problem,
                supporting = stringResource(R.string.gallery_home_no_adb_text),
            )
        },
        onOpen = onOpen,
    ) {
        LockemButton(stringResource(R.string.gallery_home_no_adb_connect), onClick = { onOpen(GalleryPage.Home) })
        LockemButton(
            stringResource(R.string.gallery_home_lock),
            onClick = { onOpen(GalleryPage.HomeLocked) },
            kind = ButtonKind.Secondary,
            icon = LockemIcons.Lock,
        )
    }
}

@Composable
private fun HomeScreen(
    header: @Composable () -> Unit,
    onOpen: (GalleryPage) -> Unit,
    footer: @Composable ColumnScope.() -> Unit,
) {
    LockemScreen(
        topBar = {
            BrandBar {
                IconButton(
                    icon = LockemIcons.Settings,
                    contentDescription = stringResource(R.string.gallery_home_settings),
                    onClick = { onOpen(GalleryPage.Settings) },
                    modifier = Modifier.hangOut(end = 13.dp),
                )
            }
        },
        header = header,
        footer = footer,
    ) {
        block { SectionLabel(stringResource(R.string.gallery_home_combos)) }
        block {
            ComboRow(stringResource(R.string.gallery_home_lock), LockCombo) {
                EditButton(
                    stringResource(R.string.gallery_home_change_lock),
                    onClick = { onOpen(GalleryPage.Recording) },
                )
            }
        }
        block { UnlockComboRow() }
        block {
            BigRow(
                title = stringResource(R.string.gallery_home_practice),
                onClick = {},
                supporting = stringResource(R.string.gallery_home_practice_text),
            )
        }
        block {
            SectionLabel(stringResource(R.string.gallery_home_apps)) {
                EditButton(stringResource(R.string.gallery_home_change_apps), onClick = { onOpen(GalleryPage.Apps) })
            }
        }
        block { SelfRow() }
        blocks(LockedApps) { SampleAppRow(it) }
    }
}

@Composable
private fun UnlockComboRow() {
    var shown by remember { mutableStateOf(false) }
    ComboRow(stringResource(R.string.gallery_home_unlock), if (shown) TogetherCombo else null) {
        IconButton(
            icon = if (shown) LockemIcons.Hide else LockemIcons.Show,
            contentDescription = stringResource(if (shown) R.string.gallery_home_hide else R.string.gallery_home_show),
            onClick = { shown = !shown },
            size = 44.dp,
            iconSize = 20.dp,
        )
        EditButton(stringResource(R.string.gallery_home_change_unlock), onClick = {})
    }
}

/** Text of a switch on the settings page, and whether it starts on. */
private enum class Setting(
    val title: Int,
    val supporting: Int? = null,
    val on: Boolean = true,
) {
    Pause(R.string.gallery_settings_pause, R.string.gallery_settings_pause_text, on = false),
    Vibrate(R.string.gallery_settings_vibrate),
    Developer(R.string.gallery_settings_developer, R.string.gallery_settings_developer_text),
    PrivateSpace(R.string.gallery_settings_private),
    Pin(R.string.gallery_settings_pin, on = false),
    ScreenLock(R.string.gallery_settings_screen_lock),
    Practice(R.string.gallery_settings_practice, R.string.gallery_settings_practice_text),
}

@Composable
internal fun SettingsPage(
    onOpen: (GalleryPage) -> Unit,
    onBack: () -> Unit,
) {
    val on = remember { mutableStateSetOf<Setting>().apply { addAll(Setting.entries.filter { it.on }) } }
    var auto by remember { mutableIntStateOf(0) }

    fun ScreenScope.switch(setting: Setting) =
        block {
            SwitchRow(
                title = stringResource(setting.title),
                checked = setting in on,
                onCheckedChange = { if (it) on += setting else on -= setting },
                supporting = setting.supporting?.let { stringResource(it) },
                warning = setting == Setting.Pause,
            )
        }

    LockemScreen(
        topBar = { BackBar(onBack) },
        header = { ScreenHeader(stringResource(R.string.gallery_settings)) },
        footer = {
            LockemButton(
                stringResource(R.string.gallery_settings_reset),
                onClick = { onOpen(GalleryPage.Reset) },
                kind = ButtonKind.Danger,
            )
        },
    ) {
        block { SectionLabel(stringResource(R.string.gallery_settings_locking)) }
        switch(Setting.Pause)
        block { AutoLockRow(auto, onSelect = { auto = it }) }
        switch(Setting.Vibrate)
        block { SectionLabel(stringResource(R.string.gallery_settings_when)) }
        switch(Setting.Developer)
        switch(Setting.PrivateSpace)
        switch(Setting.Pin)
        block { SectionLabel(stringResource(R.string.gallery_settings_access)) }
        switch(Setting.ScreenLock)
        switch(Setting.Practice)
    }
}

@Composable
private fun AutoLockRow(
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    ChoiceRow(
        title = stringResource(R.string.gallery_settings_auto),
        options =
            listOf(
                stringResource(R.string.gallery_settings_auto_never),
                stringResource(R.string.gallery_settings_auto_screen),
                stringResource(R.string.gallery_settings_auto_idle),
            ),
        selectedIndex = selected,
        onSelect = onSelect,
    )
}

@Composable
internal fun DiagnosticsPage(onBack: () -> Unit) {
    val problems =
        listOf(
            R.string.gallery_diagnostics_adb to R.string.gallery_diagnostics_adb_value,
            R.string.gallery_diagnostics_process to R.string.gallery_diagnostics_process_value,
        )
    val fine =
        listOf(
            R.string.gallery_diagnostics_accessibility to R.string.gallery_diagnostics_on,
            R.string.gallery_diagnostics_owner to R.string.gallery_diagnostics_on,
            R.string.gallery_diagnostics_battery to R.string.gallery_diagnostics_battery_value,
            R.string.gallery_diagnostics_combos to R.string.gallery_diagnostics_combos_value,
        )
    LockemScreen(
        topBar = { BackBar(onBack) },
        header = { ScreenHeader(stringResource(R.string.gallery_diagnostics_title)) },
        footer = {
            LockemButton(stringResource(R.string.gallery_diagnostics_share), onClick = {})
            LockemButton(
                stringResource(R.string.gallery_diagnostics_copy),
                onClick = {},
                kind = ButtonKind.Secondary,
            )
        },
    ) {
        blocks(problems) { (label, value) ->
            KeyValueRow(stringResource(label), stringResource(value), problem = true)
        }
        blocks(fine) { (label, value) -> KeyValueRow(stringResource(label), stringResource(value)) }
        block { KeyValueRow(stringResource(R.string.gallery_diagnostics_press), "22:14") }
        block { KeyValueRow(stringResource(R.string.gallery_diagnostics_apps), "4") }
        block {
            KeyValueRow(
                stringResource(R.string.gallery_diagnostics_mode),
                stringResource(R.string.gallery_diagnostics_mode_value),
            )
        }
        block { KeyValueRow(stringResource(R.string.app_name), "1.0") }
        block { KeyValueRow(stringResource(R.string.gallery_diagnostics_phone), SAMPLE_PHONE) }
        block { KeyValueRow(stringResource(R.string.gallery_diagnostics_android), SAMPLE_BUILD) }
    }
}

// The values of the mockup. The real screen asks Android for them.
private const val SAMPLE_PHONE = "Google Pixel 9"
private const val SAMPLE_BUILD = "16, BP4A.251205.006"

private val ResetSteps =
    listOf(
        R.string.gallery_reset_1,
        R.string.gallery_reset_2,
        R.string.gallery_reset_3,
        R.string.gallery_reset_4,
        R.string.gallery_reset_5,
    )

@Composable
internal fun ResetPage(onBack: () -> Unit) {
    LockemScreen(
        topBar = { BackBar(onBack) },
        header = {
            ScreenHeader(
                stringResource(R.string.gallery_reset_title),
                supporting = stringResource(R.string.gallery_reset_text),
            )
        },
        footer = {
            LockemButton(stringResource(R.string.gallery_reset_do), onClick = {}, kind = ButtonKind.Danger)
            LockemButton(stringResource(R.string.gallery_reset_cancel), onBack, kind = ButtonKind.Secondary)
        },
    ) {
        blocks(ResetSteps.withIndex().toList()) { (index, text) -> NumberedRow(index + 1, stringResource(text)) }
    }
}
