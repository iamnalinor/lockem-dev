package dev.nalinor.lockem

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.nalinor.lockem.ui.theme.LockemTheme

/** The single screen host. Empty until the screens of the later steps. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LockemTheme {}
        }
    }
}
