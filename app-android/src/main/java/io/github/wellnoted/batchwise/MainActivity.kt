package io.github.wellnoted.batchwise

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.wellnoted.batchwise.ui.BatchWiseApp
import io.github.wellnoted.batchwise.ui.theme.BatchWiseTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BatchWiseTheme {
                BatchWiseApp()
            }
        }
    }
}
