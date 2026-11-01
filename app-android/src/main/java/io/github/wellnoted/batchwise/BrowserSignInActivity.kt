package io.github.wellnoted.batchwise

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import io.github.wellnoted.batchwise.data.BrowserSignIn
import io.github.wellnoted.batchwise.ui.BrowserSignInDialog
import io.github.wellnoted.batchwise.ui.theme.BatchWiseTheme
import io.github.wellnoted.batchwise.ui.toast

/** Opened by a `batchwise://browser?…` link, when the camera app scans the web app's sign-in QR. */
class BrowserSignInActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.dataString?.let(BrowserSignIn::parse)
        if (link == null) {
            toast("That isn't a BatchWise web app sign-in code.")
            finish()
            return
        }
        setContent {
            BatchWiseTheme {
                Surface(Modifier.fillMaxSize()) {
                    BrowserSignInDialog(link) { finish() }
                }
            }
        }
    }
}
