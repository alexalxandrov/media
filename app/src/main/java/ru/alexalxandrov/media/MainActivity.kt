package ru.alexalxandrov.media

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import ru.alexalxandrov.media.ui.MediaApp
import ru.alexalxandrov.media.ui.MediaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MediaTheme {
                MediaApp()
            }
        }
    }
}
