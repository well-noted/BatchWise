package io.github.wellnoted.batchwise

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import io.github.wellnoted.batchwise.data.Pairing
import io.github.wellnoted.batchwise.ui.JoinServerDialog
import io.github.wellnoted.batchwise.ui.theme.BatchWiseTheme
import io.github.wellnoted.batchwise.ui.toast

/** Opened by a `batchwise://pair?…` link, e.g. when the camera app scans a pairing QR. */
class PairActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.dataString?.let(Pairing::parse)
        if (link == null) {
            toast("That isn't a BatchWise pairing code.")
            finish()
            return
        }
        setContent {
            BatchWiseTheme {
                Surface(Modifier.fillMaxSize()) {
                    JoinServerDialog(link) { joined ->
                        if (joined) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                        finish()
                    }
                }
            }
        }
    }
}
