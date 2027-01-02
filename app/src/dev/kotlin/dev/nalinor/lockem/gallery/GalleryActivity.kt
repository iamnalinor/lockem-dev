package dev.nalinor.lockem.gallery

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.nalinor.lockem.ui.navigation.LockemNavigation
import dev.nalinor.lockem.ui.navigation.rememberBackStack
import dev.nalinor.lockem.ui.theme.LockemTheme

/** Every shared component, and a few screens of the mockup built from them. Only in dev builds. */
class GalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val first = intent.getStringExtra(PAGE)?.let(GalleryPage::valueOf) ?: GalleryPage.Index
        setContent {
            LockemTheme {
                val backStack = rememberBackStack(first)
                LockemNavigation(backStack) { page ->
                    GalleryScreen(page, onOpen = backStack::open, onBack = { if (!backStack.back()) finish() })
                }
            }
        }
    }

    companion object {
        private const val PAGE = "page"

        fun intent(
            context: Context,
            page: GalleryPage,
        ): Intent = Intent(context, GalleryActivity::class.java).putExtra(PAGE, page.name)
    }
}
