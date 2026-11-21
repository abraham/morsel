package fyi.morsel

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import fyi.morsel.ui.theme.MorselTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Recents thumbnails are stored unencrypted, so keep meal photos and notes out of them.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        val container = (application as MorselApplication).container
        setContent {
            MorselTheme {
                MorselApp(
                    mealRepository = container.mealRepository,
                    photoStore = container.photoStore,
                    imageLoader = container.imageLoader,
                    clock = container.clock
                )
            }
        }
    }
}
