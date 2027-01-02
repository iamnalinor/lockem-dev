package dev.nalinor.lockem.gallery

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.components.ActionRow
import dev.nalinor.lockem.ui.components.AppIcon
import dev.nalinor.lockem.ui.components.AppTile
import dev.nalinor.lockem.ui.components.AppTileState
import dev.nalinor.lockem.ui.components.BackBar
import dev.nalinor.lockem.ui.components.BigRow
import dev.nalinor.lockem.ui.components.BulletItem
import dev.nalinor.lockem.ui.components.ButtonKind
import dev.nalinor.lockem.ui.components.CheckboxRow
import dev.nalinor.lockem.ui.components.ChoiceRow
import dev.nalinor.lockem.ui.components.CodeBlock
import dev.nalinor.lockem.ui.components.ComboBlock
import dev.nalinor.lockem.ui.components.ComboBlocks
import dev.nalinor.lockem.ui.components.ComboKey
import dev.nalinor.lockem.ui.components.ComboRow
import dev.nalinor.lockem.ui.components.Icon
import dev.nalinor.lockem.ui.components.KeyValueRow
import dev.nalinor.lockem.ui.components.LinkRow
import dev.nalinor.lockem.ui.components.ListRow
import dev.nalinor.lockem.ui.components.LockemButton
import dev.nalinor.lockem.ui.components.LockemIcons
import dev.nalinor.lockem.ui.components.LockemScreen
import dev.nalinor.lockem.ui.components.LockemText
import dev.nalinor.lockem.ui.components.NumberedRow
import dev.nalinor.lockem.ui.components.OptionRow
import dev.nalinor.lockem.ui.components.RoundIcon
import dev.nalinor.lockem.ui.components.ScreenHeader
import dev.nalinor.lockem.ui.components.ScreenScope
import dev.nalinor.lockem.ui.components.SectionLabel
import dev.nalinor.lockem.ui.components.SetupStep
import dev.nalinor.lockem.ui.components.StepProgress
import dev.nalinor.lockem.ui.components.StepState
import dev.nalinor.lockem.ui.components.SwitchRow
import dev.nalinor.lockem.ui.theme.LockemShapes
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

@Composable
private fun ComponentPage(
    page: GalleryPage,
    onBack: () -> Unit,
    content: ScreenScope.() -> Unit,
) {
    LockemScreen(
        topBar = { BackBar(onBack) },
        header = { ScreenHeader(stringResource(page.title)) },
        content = content,
    )
}

private fun ScreenScope.label(
    @StringRes text: Int,
) = block { SectionLabel(stringResource(text)) }

@Composable
internal fun IndexPage(
    onOpen: (GalleryPage) -> Unit,
    onBack: () -> Unit,
) {
    val listed = GalleryPage.entries.filter { it.listed && it != GalleryPage.Index }
    val (screens, components) = listed.partition { it.mockup != null }
    LockemScreen(
        topBar = { BackBar(onBack) },
        header = {
            ScreenHeader(stringResource(R.string.gallery), supporting = stringResource(R.string.gallery_intro))
        },
    ) {
        label(R.string.gallery_components)
        blocks(components) { LinkRow(stringResource(it.title), onClick = { onOpen(it) }) }
        label(R.string.gallery_screens)
        blocks(screens) { LinkRow(stringResource(it.title), onClick = { onOpen(it) }, supporting = it.mockup) }
    }
}

private val TextSamples: List<Pair<Int, TextStyle>> =
    listOf(
        R.string.gallery_text_screen_title to LockemType.screenTitle,
        R.string.gallery_text_sheet_title to LockemType.sheetTitle,
        R.string.gallery_text_section_title to LockemType.sectionTitle,
        R.string.gallery_text_big_row to LockemType.bigRowTitle,
        R.string.gallery_text_row to LockemType.rowTitle,
        R.string.gallery_text_body to LockemType.body,
        R.string.gallery_text_supporting to LockemType.supporting,
        R.string.gallery_text_small to LockemType.small,
        R.string.gallery_text_label to LockemType.label,
        R.string.gallery_text_tile to LockemType.tile,
        R.string.gallery_text_code to LockemType.code,
    )

@Composable
internal fun TextsPage(onBack: () -> Unit) {
    val colors = LockemTheme.colors
    val palette =
        listOf(
            R.string.gallery_color_background to colors.background,
            R.string.gallery_color_ink to colors.ink,
            R.string.gallery_color_muted to colors.muted,
            R.string.gallery_color_surface to colors.surface,
            R.string.gallery_color_line to colors.line,
            R.string.gallery_color_outline to colors.outline,
            R.string.gallery_color_accent to colors.accent,
            R.string.gallery_color_button to colors.button,
            R.string.gallery_color_amber to colors.amber,
            R.string.gallery_color_red to colors.red,
        )
    ComponentPage(GalleryPage.Texts, onBack) {
        blocks(TextSamples) { (text, style) ->
            LockemText(stringResource(text), Modifier.padding(vertical = 5.dp), style = style)
        }
        blocks(palette) { (name, color) -> Swatch(stringResource(name), color) }
    }
}

@Composable
private fun Swatch(
    name: String,
    color: Color,
) {
    ListRow(
        title = name,
        leading = {
            Spacer(
                Modifier
                    .size(34.dp)
                    .background(color, LockemShapes.control)
                    .border(1.dp, LockemTheme.colors.line, LockemShapes.control),
            )
        },
    )
}

private val AllIcons =
    with(LockemIcons) {
        listOf(
            Back,
            Forward,
            Check,
            Search,
            Settings,
            Close,
            Fingerprint,
            Edit,
            Show,
            Hide,
            Unlock,
            Lock,
            Volume,
            Delete,
            Apps,
            Computer,
            Buttons,
            Notifications,
            Power,
            Warning,
        )
    }

@Composable
internal fun IconsPage(onBack: () -> Unit) {
    ComponentPage(GalleryPage.Icons, onBack) {
        block {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalArrangement = Arrangement.spacedBy(26.dp),
            ) {
                AllIcons.forEach { Icon(it, contentDescription = null, size = 48.dp) }
            }
        }
    }
}

@Composable
internal fun ControlsPage(onBack: () -> Unit) {
    var choice by remember { mutableIntStateOf(0) }
    ComponentPage(GalleryPage.Controls, onBack) {
        block { ButtonSamples() }
        label(R.string.gallery_control_progress)
        block { StepProgress(current = 2, total = 6) }
        label(R.string.gallery_controls)
        block { SwitchSamples() }
        block { CheckboxSamples() }
        block {
            ChoiceRow(
                title = stringResource(R.string.gallery_control_choice),
                options =
                    listOf(
                        stringResource(R.string.gallery_settings_auto_never),
                        stringResource(R.string.gallery_settings_auto_screen),
                        stringResource(R.string.gallery_settings_auto_idle),
                    ),
                selectedIndex = choice,
                onSelect = { choice = it },
            )
        }
    }
}

@Composable
private fun ButtonSamples() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LockemButton(stringResource(R.string.gallery_control_primary), onClick = {})
        LockemButton(stringResource(R.string.gallery_control_icon), onClick = {}, icon = LockemIcons.Lock)
        LockemButton(stringResource(R.string.gallery_control_secondary), onClick = {}, kind = ButtonKind.Secondary)
        LockemButton(stringResource(R.string.gallery_control_danger), onClick = {}, kind = ButtonKind.Danger)
        LockemButton(stringResource(R.string.gallery_control_disabled), onClick = {}, enabled = false)
    }
}

@Composable
private fun SwitchSamples() {
    var on by remember { mutableStateOf(true) }
    var off by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(true) }
    Column {
        SwitchRow(stringResource(R.string.gallery_control_switch_on), on, { on = it })
        SwitchRow(stringResource(R.string.gallery_control_switch_off), off, { off = it })
        SwitchRow(stringResource(R.string.gallery_control_switch_paused), paused, { paused = it }, warning = true)
        SwitchRow(stringResource(R.string.gallery_control_switch_disabled), checked = true, {}, enabled = false)
    }
}

@Composable
private fun CheckboxSamples() {
    var on by remember { mutableStateOf(true) }
    var off by remember { mutableStateOf(false) }
    Column {
        CheckboxRow(stringResource(R.string.gallery_control_checkbox_on), on, { on = it })
        CheckboxRow(stringResource(R.string.gallery_control_checkbox_off), off, { off = it })
    }
}

@Composable
internal fun RowsPage(onBack: () -> Unit) {
    val second = R.string.gallery_rows_second_line
    ComponentPage(GalleryPage.Rows, onBack) {
        block { LinkRow(stringResource(R.string.gallery_rows_link), onClick = {}) }
        block { SampleAppRow(SampleApp.Signal) }
        block {
            ActionRow(
                title = SampleApp.Telegram.label,
                action = stringResource(R.string.gallery_control_small),
                onAction = {},
                leading = { AppIcon(SampleApp.Telegram.painter) },
            )
        }
        block { BigRow(stringResource(R.string.gallery_rows_big), onClick = {}, supporting = stringResource(second)) }
        label(R.string.gallery_rows_numbers)
        block { NumberedRow(1, stringResource(R.string.gallery_reset_1), supporting = stringResource(second)) }
        block { NumberedRow(2, stringResource(R.string.gallery_reset_2)) }
        label(R.string.gallery_rows_values)
        block {
            KeyValueRow(stringResource(R.string.gallery_diagnostics_adb), stringResource(R.string.gallery_rows_ok))
        }
        block {
            val bad = stringResource(R.string.gallery_rows_bad)
            KeyValueRow(stringResource(R.string.gallery_diagnostics_adb), bad, problem = true)
        }
        label(R.string.gallery_setup)
        blocks(StepState.entries) { SetupStep(it.name, it, supporting = stringResource(second)) }
    }
}

private fun click(vararg keys: ComboKey) = ComboBlock(keys.toList())

private fun hold(
    key: ComboKey,
    vararg inside: ComboBlock,
) = ComboBlock(key, hold = true, inside = inside.toList())

internal val ClickCombo = listOf(click(ComboKey.VolumeUp), click(ComboKey.VolumeUp), click(ComboKey.VolumeDown))
internal val LockCombo =
    listOf(click(ComboKey.VolumeUp), click(ComboKey.Power), click(ComboKey.VolumeUp), hold(ComboKey.VolumeDown))
internal val NestedCombo =
    listOf(
        hold(ComboKey.VolumeDown, click(ComboKey.VolumeUp), click(ComboKey.VolumeUp)),
        click(ComboKey.VolumeUp),
    )
internal val TogetherCombo =
    listOf(
        click(ComboKey.VolumeUp, ComboKey.VolumeDown),
        click(ComboKey.VolumeUp),
        click(ComboKey.VolumeUp, ComboKey.VolumeDown),
    )
private val NestedTogetherCombo =
    listOf(hold(ComboKey.Power, click(ComboKey.VolumeUp, ComboKey.VolumeDown)), click(ComboKey.VolumeUp))
internal val DeepCombo =
    listOf(hold(ComboKey.VolumeDown, hold(ComboKey.VolumeUp), click(ComboKey.Power)), click(ComboKey.VolumeUp))
private val LongCombo = LockCombo + NestedCombo + LockCombo + click(ComboKey.Power)

@Composable
internal fun CombosPage(onBack: () -> Unit) {
    val samples =
        listOf(
            R.string.gallery_combo_row_clicks to ClickCombo,
            R.string.gallery_combo_row_hold to LockCombo,
            R.string.gallery_combo_row_nested to NestedCombo,
            R.string.gallery_combo_row_together to TogetherCombo,
            R.string.gallery_combo_row_nested_together to NestedTogetherCombo,
            R.string.gallery_combo_row_deep to DeepCombo,
            R.string.gallery_combo_row_long to LongCombo,
            R.string.gallery_combo_row_empty to emptyList(),
            R.string.gallery_combo_row_covered to null,
        )
    ComponentPage(GalleryPage.Combos, onBack) {
        blocks(samples) { (title, combo) -> ComboRow(stringResource(title), combo) }
    }
}

/** Combos that still need presses, under the text of an error. */
@Composable
internal fun RecordingPage(onBack: () -> Unit) {
    val samples =
        listOf(
            R.string.gallery_recording_0 to emptyList(),
            R.string.gallery_recording_1 to ClickCombo.take(1),
            R.string.gallery_recording_2 to TogetherCombo.take(1),
            R.string.gallery_recording_3 to NestedCombo.take(1),
        )
    LockemScreen(
        topBar = { BackBar(onBack) },
        header = {
            ScreenHeader(
                stringResource(R.string.gallery_recording),
                supporting = stringResource(R.string.gallery_recording_error),
                supportingProblem = true,
            )
        },
    ) {
        blocks(samples) { (title, combo) ->
            Column(Modifier.padding(bottom = 8.dp)) {
                SectionLabel(stringResource(title))
                ComboBlocks(combo, minimumPresses = 3)
            }
        }
    }
}

@Composable
internal fun PanelsPage(onBack: () -> Unit) {
    ComponentPage(GalleryPage.Panels, onBack) {
        label(R.string.gallery_panels_icons)
        block {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundIcon(LockemIcons.Close, iconSize = 24.dp, strokeWidth = 2.2f)
                RoundIcon(LockemIcons.Warning, warning = true)
                RoundIcon(LockemIcons.Volume, size = 40.dp, iconSize = 20.dp)
            }
        }
        label(R.string.gallery_panels_tiles)
        block { TileSamples() }
        block {
            OptionRow(
                icon = LockemIcons.Computer,
                title = stringResource(R.string.gallery_panels_option),
                text = stringResource(R.string.gallery_panels_option_text),
            ) { CodeBlock(stringResource(R.string.gallery_text_code), Modifier.padding(top = 8.dp)) }
        }
        block { BulletItem(stringResource(R.string.gallery_mode_light_1), good = true) }
        block { BulletItem(stringResource(R.string.gallery_mode_light_2)) }
    }
}

@Composable
private fun TileSamples() {
    var hidden by remember { mutableStateOf(true) }
    Column(Modifier.padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val tile = Modifier.weight(1f)
            AppTile(SampleApp.Keep.label, SampleApp.Keep.painter, AppTileState.Other, index = 0, tile)
            AppTile(SampleApp.Photos.label, SampleApp.Photos.painter, AppTileState.Chosen, index = 1, tile)
            val state = if (hidden) AppTileState.Hidden else AppTileState.Chosen
            AppTile(SampleApp.Maps.label, SampleApp.Maps.painter, state, index = 2, tile)
            AppTile(SampleApp.Gmail.label, SampleApp.Gmail.painter, AppTileState.Other, index = 3, tile)
        }
        LockemButton(
            text = stringResource(if (hidden) R.string.gallery_home_unlock else R.string.gallery_home_lock),
            onClick = { hidden = !hidden },
            kind = ButtonKind.Secondary,
        )
    }
}
