package dev.nalinor.lockem.gallery

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import dev.nalinor.lockem.R

/**
 * [mockup] is the picture in `context/design/screens` that the page repeats, if there is one.
 * A page that is not [listed] opens from the home page instead of the list.
 */
enum class GalleryPage(
    @get:StringRes val title: Int,
    val mockup: String? = null,
    val listed: Boolean = true,
) {
    Index(R.string.gallery),
    Texts(R.string.gallery_texts),
    Icons(R.string.gallery_icons),
    Controls(R.string.gallery_controls),
    Rows(R.string.gallery_rows),
    Combos(R.string.gallery_combos),
    Panels(R.string.gallery_panels),
    Mode(R.string.gallery_mode, "02-Mode"),
    Setup(R.string.gallery_setup, "10-Owner4"),
    SetupWorking(R.string.gallery_setup_working, "11-Owner5"),
    SignBack(R.string.gallery_sign_back, "13-SignBack"),
    Apps(R.string.gallery_apps, "24-Apps"),
    Recovery(R.string.gallery_recovery, "39-HelpFirst"),
    Sheet(R.string.gallery_sheet, "40-NoRoot"),
    Home(R.string.gallery_home, "46-Home"),
    HomeLocked(R.string.gallery_home_locked_title, "63-HomeLocked", listed = false),
    HomeNoAdb(R.string.gallery_home_no_adb_title, "51-HomeNoAdb", listed = false),
    Recording(R.string.gallery_recording, listed = false),
    Settings(R.string.gallery_settings, "54-Prefs"),
    Diagnostics(R.string.gallery_diagnostics, "59-DiagBad"),
    Reset(R.string.gallery_reset, "60-Reset"),
    Problem(R.string.gallery_problem, "75-St-account"),
}

// One line for every page: there is nothing complex in it.
@Suppress("CyclomaticComplexMethod")
@Composable
internal fun GalleryScreen(
    page: GalleryPage,
    onOpen: (GalleryPage) -> Unit,
    onBack: () -> Unit,
) {
    when (page) {
        GalleryPage.Index -> IndexPage(onOpen, onBack)
        GalleryPage.Texts -> TextsPage(onBack)
        GalleryPage.Icons -> IconsPage(onBack)
        GalleryPage.Controls -> ControlsPage(onBack)
        GalleryPage.Rows -> RowsPage(onBack)
        GalleryPage.Combos -> CombosPage(onBack)
        GalleryPage.Panels -> PanelsPage(onBack)
        GalleryPage.Mode -> ModePage(onBack)
        GalleryPage.Setup -> SetupPage(onBack)
        GalleryPage.SetupWorking -> SetupWorkingPage(onBack)
        GalleryPage.SignBack -> SignBackPage(onBack)
        GalleryPage.Apps -> AppsPage(onBack)
        GalleryPage.Recovery -> RecoveryPage(onBack)
        GalleryPage.Sheet -> SheetPage(onBack)
        GalleryPage.Home -> HomePage(onOpen)
        GalleryPage.HomeLocked -> HomeLockedPage(onOpen)
        GalleryPage.HomeNoAdb -> HomeNoAdbPage(onOpen)
        GalleryPage.Recording -> RecordingPage(onBack)
        GalleryPage.Settings -> SettingsPage(onOpen, onBack)
        GalleryPage.Diagnostics -> DiagnosticsPage(onBack)
        GalleryPage.Reset -> ResetPage(onBack)
        GalleryPage.Problem -> ProblemPage(onBack)
    }
}
