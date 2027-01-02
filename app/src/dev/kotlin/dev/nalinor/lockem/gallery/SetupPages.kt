package dev.nalinor.lockem.gallery

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.nalinor.lockem.R
import dev.nalinor.lockem.ui.components.ActionRow
import dev.nalinor.lockem.ui.components.AppIcon
import dev.nalinor.lockem.ui.components.BackBar
import dev.nalinor.lockem.ui.components.BottomSheet
import dev.nalinor.lockem.ui.components.BulletItem
import dev.nalinor.lockem.ui.components.ButtonKind
import dev.nalinor.lockem.ui.components.FilterRow
import dev.nalinor.lockem.ui.components.LockemButton
import dev.nalinor.lockem.ui.components.LockemIcons
import dev.nalinor.lockem.ui.components.LockemScreen
import dev.nalinor.lockem.ui.components.LockemText
import dev.nalinor.lockem.ui.components.OptionRow
import dev.nalinor.lockem.ui.components.RoundIcon
import dev.nalinor.lockem.ui.components.ScreenHeader
import dev.nalinor.lockem.ui.components.ScreenScope
import dev.nalinor.lockem.ui.components.SearchField
import dev.nalinor.lockem.ui.components.SetupStep
import dev.nalinor.lockem.ui.components.SheetHeader
import dev.nalinor.lockem.ui.components.StepActionRow
import dev.nalinor.lockem.ui.components.StepProgress
import dev.nalinor.lockem.ui.components.StepState
import dev.nalinor.lockem.ui.components.TitleApp
import dev.nalinor.lockem.ui.components.topLine
import dev.nalinor.lockem.ui.theme.LockemTheme
import dev.nalinor.lockem.ui.theme.LockemType

private const val SETUP_STEPS = 6

@Composable
private fun SetupBar(
    step: Int,
    onBack: () -> Unit,
) {
    BackBar(onBack) { StepProgress(step, SETUP_STEPS) }
}

private class Mode(
    @get:StringRes val title: Int,
    @get:StringRes val uses: Int,
    @get:StringRes val action: Int,
    val good: List<Int> = emptyList(),
    val other: List<Int> = emptyList(),
)

private val Modes =
    listOf(
        Mode(
            R.string.gallery_mode_full,
            R.string.gallery_mode_full_uses,
            R.string.gallery_mode_full_set_up,
            good = listOf(R.string.gallery_mode_full_1, R.string.gallery_mode_full_2),
            other = listOf(R.string.gallery_mode_full_3, R.string.gallery_mode_full_4, R.string.gallery_mode_full_5),
        ),
        Mode(
            R.string.gallery_mode_light,
            R.string.gallery_mode_light_uses,
            R.string.gallery_mode_light_set_up,
            good = listOf(R.string.gallery_mode_light_1),
            other = listOf(R.string.gallery_mode_light_2, R.string.gallery_mode_light_3),
        ),
        Mode(R.string.gallery_mode_root, R.string.gallery_mode_root_uses, R.string.gallery_mode_root_set_up),
    )

@Composable
internal fun ModePage(onBack: () -> Unit) {
    LockemScreen(
        topBar = { SetupBar(step = 1, onBack) },
        header = { ScreenHeader(stringResource(R.string.gallery_mode_title)) },
    ) {
        blocks(Modes) { ModeBlock(it, first = it === Modes.first()) }
        block {
            LockemText(
                stringResource(R.string.gallery_mode_note),
                Modifier.padding(top = 18.dp),
                style = LockemType.label,
                color = LockemTheme.colors.muted,
            )
        }
    }
}

@Composable
private fun ModeBlock(
    mode: Mode,
    first: Boolean,
) {
    val colors = LockemTheme.colors
    val separated =
        if (first) Modifier else Modifier.padding(top = 18.dp).topLine(colors.line).padding(top = 18.dp)
    Column(separated.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LockemText(stringResource(mode.title), style = LockemType.sectionTitle)
            LockemText(stringResource(mode.uses), style = LockemType.label, color = colors.muted)
        }
        mode.good.forEach { BulletItem(stringResource(it), good = true) }
        mode.other.forEach { BulletItem(stringResource(it)) }
        LockemButton(
            stringResource(mode.action),
            onClick = {},
            modifier = Modifier.padding(top = 4.dp),
            kind = if (first) ButtonKind.Primary else ButtonKind.Secondary,
        )
    }
}

private val FirstSteps =
    listOf(
        R.string.gallery_setup_developer,
        R.string.gallery_setup_debugging,
        R.string.gallery_setup_notifications,
        R.string.gallery_setup_pair,
    )

private fun ScreenScope.doneSteps(steps: List<Int>) = blocks(steps) { SetupStep(stringResource(it), StepState.Done) }

@Composable
internal fun SetupPage(onBack: () -> Unit) {
    LockemScreen(
        topBar = { SetupBar(step = 2, onBack) },
        header = { ScreenHeader(stringResource(R.string.gallery_mode_full_set_up)) },
        staggered = false,
        footer = {
            LockemButton(stringResource(R.string.gallery_setup_open_accounts), onClick = {})
            LockemButton(
                stringResource(R.string.gallery_setup_use_light),
                onClick = {},
                kind = ButtonKind.Secondary,
            )
        },
    ) {
        doneSteps(FirstSteps)
        block { SignOutStep() }
        block { SetupStep(stringResource(R.string.gallery_setup_itself), StepState.Pending) }
        block { SetupStep(stringResource(R.string.gallery_setup_sign_back), StepState.Pending) }
    }
}

@Composable
private fun SignOutStep() {
    SetupStep(
        title = stringResource(R.string.gallery_setup_sign_out),
        state = StepState.Current,
        supporting = stringResource(R.string.gallery_setup_sign_out_text),
    ) {
        Column {
            listOf(SampleApp.Google, SampleApp.Telegram).forEach { app ->
                StepActionRow(
                    title = app.label,
                    action = stringResource(R.string.gallery_setup_sign_out_action),
                    onClick = {},
                    modifier = Modifier.padding(top = 8.dp),
                    leading = { AppIcon(app.painter, size = 30.dp, corner = 6.dp, ring = false) },
                )
            }
        }
    }
}

@Composable
internal fun SetupWorkingPage(onBack: () -> Unit) {
    LockemScreen(
        topBar = { SetupBar(step = 2, onBack) },
        header = { ScreenHeader(stringResource(R.string.gallery_mode_full_set_up)) },
        staggered = false,
    ) {
        doneSteps(FirstSteps + R.string.gallery_setup_sign_out)
        block {
            SetupStep(
                title = stringResource(R.string.gallery_setup_itself),
                state = StepState.Working,
                supporting = stringResource(R.string.gallery_setup_itself_text),
            )
        }
        block { SetupStep(stringResource(R.string.gallery_setup_sign_back), StepState.Pending) }
    }
}

@Composable
internal fun SignBackPage(onBack: () -> Unit) {
    LockemScreen(
        topBar = { SetupBar(step = 2, onBack) },
        header = {
            ScreenHeader(
                stringResource(R.string.gallery_sign_back_title),
                supporting = stringResource(R.string.gallery_sign_back_text),
            )
        },
        footer = {
            LockemButton(stringResource(R.string.gallery_sign_back_skip), onClick = {}, kind = ButtonKind.Secondary)
        },
    ) {
        blocks(listOf(SampleApp.Google, SampleApp.Telegram)) { app ->
            ActionRow(
                title = app.label,
                action = stringResource(R.string.gallery_sign_back_open),
                onAction = {},
                done = app == SampleApp.Google,
                leading = { AppIcon(app.painter) },
            )
        }
    }
}

@Composable
internal fun AppsPage(onBack: () -> Unit) {
    val search = rememberTextFieldState()
    val chosen = remember { mutableStateSetOf(SampleApp.Photos, SampleApp.Signal, SampleApp.Telegram) }
    var self by remember { mutableStateOf(true) }
    var system by remember { mutableStateOf(false) }
    val found = SampleApp.entries.filter { it.label.contains(search.text, ignoreCase = true) }
    LockemScreen(
        topBar = { SetupBar(step = 3, onBack) },
        header = {
            Column {
                ScreenHeader(stringResource(R.string.gallery_apps_title), Modifier.padding(bottom = 16.dp))
                SearchField(search, stringResource(R.string.gallery_apps_search))
            }
        },
        footer = {
            val count = chosen.size + if (self) 1 else 0
            val text = pluralStringResource(R.plurals.gallery_apps_next, count, count)
            LockemButton(text, onClick = {}, enabled = count > 0)
        },
    ) {
        block(key = "system") {
            FilterRow(stringResource(R.string.gallery_apps_system), system, onCheckedChange = { system = it })
        }
        if (search.text.isEmpty()) block(key = "self") { SelfCheckboxRow(self, onCheckedChange = { self = it }) }
        blocks(found, key = { it.id }) { app ->
            SampleCheckboxRow(
                app = app,
                checked = app in chosen,
                onCheckedChange = { if (it) chosen += app else chosen -= app },
            )
        }
    }
}

@Composable
internal fun RecoveryPage(onBack: () -> Unit) {
    LockemScreen(
        topBar = { SetupBar(step = SETUP_STEPS, onBack) },
        header = {
            ScreenHeader(
                title = stringResource(R.string.gallery_recovery_title),
                supporting = stringResource(R.string.gallery_recovery_text),
                note = stringResource(R.string.gallery_recovery_note),
            )
        },
        footer = { LockemButton(stringResource(R.string.gallery_recovery_done), onClick = {}) },
    ) {
        block {
            OptionRow(
                icon = LockemIcons.Volume,
                title = stringResource(R.string.gallery_recovery_hold),
                text = stringResource(R.string.gallery_recovery_hold_text),
            )
        }
        block {
            OptionRow(
                icon = LockemIcons.Delete,
                title = stringResource(R.string.gallery_recovery_factory),
                text = stringResource(R.string.gallery_recovery_factory_text),
            )
        }
    }
}

@Composable
internal fun SheetPage(onBack: () -> Unit) {
    var open by remember { mutableStateOf(true) }
    ModePage(onBack)
    if (open) {
        BottomSheet(onDismissRequest = { open = false }) {
            SheetHeader(
                icon = LockemIcons.Close,
                title = stringResource(R.string.gallery_sheet_title),
                text = stringResource(R.string.gallery_sheet_text, stringResource(R.string.system_name)),
            )
            Spacer(Modifier.height(24.dp))
            LockemButton(stringResource(R.string.gallery_sheet_again), onClick = { open = false })
            LockemButton(
                text = stringResource(R.string.gallery_sheet_other),
                onClick = { open = false },
                modifier = Modifier.padding(top = 8.dp),
                kind = ButtonKind.Secondary,
            )
        }
    }
}

@Composable
internal fun ProblemPage(onBack: () -> Unit) {
    val app = SampleApp.Google
    LockemScreen(
        topBar = { BackBar(onBack) },
        header = {
            ScreenHeader(
                title = stringResource(R.string.gallery_problem_title, app.label),
                titleApp = TitleApp(app.label, app.painter),
                supporting = stringResource(R.string.gallery_problem_text),
                icon = { RoundIcon(LockemIcons.Warning, warning = true) },
            )
        },
        footer = {
            LockemButton(stringResource(R.string.gallery_setup_open_accounts), onClick = {})
            LockemButton(
                stringResource(R.string.gallery_setup_use_light),
                onClick = {},
                kind = ButtonKind.Secondary,
            )
        },
    ) {}
}
