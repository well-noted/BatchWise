package io.github.wellnoted.batchwise.debug

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.ui.theme.BatchWiseTheme

private const val EGGS = "103020312"      // Great Value White Large Eggs, 12 ct
private const val SALT = "10448316"       // Great Value Iodized Salt, 26 oz
private const val JALAPENO = "44391018"   // Fresh Jalapenos, each

/** 26 distinct low-cost grocery items for the max-items check. */
private val MANY = listOf(
    EGGS, SALT, JALAPENO, "116554230", "172844767", "102842271", "49463949", "10452739",
    "10532813", "48319448", "49409707", "133610861", "10448311", "10448936", "10318919",
    "17283322", "10849554", "19476939", "5212491452", "46575469", "10416458", "10290671",
    "51258916", "592682060", "44390945", "430906516",
)

private const val AFFIL = "https://affil.walmart.com/cart/addToCart"
private const val WWW = "https://www.walmart.com/cart/addToCart"

private data class Variant(val title: String, val expect: String, val url: String)

private fun link(base: String, items: List<Pair<String, Int>>, encodePipe: Boolean): String {
    val sep = if (encodePipe) "%7C" else "|"
    return base + "?items=" + items.joinToString(",") { (id, qty) -> "$id$sep$qty" }
}

private val variants = listOf(
    Variant("1. affil, eggs ×1", "Start with an empty cart. Expect eggs ×1.",
        link(AFFIL, listOf(EGGS to 1), false)),
    Variant("2. affil, salt ×1", "Is the eggs line kept, or is the cart replaced?",
        link(AFFIL, listOf(SALT to 1), false)),
    Variant("3. affil, 3 items, jalapeño ×3", "Eggs 1, salt 1, jalapeño 3. Do the quantities add to what's there or replace it?",
        link(AFFIL, listOf(EGGS to 1, SALT to 1, JALAPENO to 3), false)),
    Variant("4. affil, %7C encoded", "Same items as 3, with the pipe encoded.",
        link(AFFIL, listOf(EGGS to 1, SALT to 1, JALAPENO to 3), true)),
    Variant("5. www, raw pipe", "Same items as 3, on www.walmart.com.",
        link(WWW, listOf(EGGS to 1, SALT to 1, JALAPENO to 3), false)),
    Variant("6. www, %7C encoded", "Same items as 3, www, with the pipe encoded.",
        link(WWW, listOf(EGGS to 1, SALT to 1, JALAPENO to 3), true)),
    Variant("7. affil, 26 items (optional)", "How many of the 26 arrive? Clear them from the cart afterwards.",
        link(AFFIL, MANY.map { it to 1 }, false)),
)

class WalmartLinkTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BatchWiseTheme {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().safeDrawingPadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        Text("Walmart link test", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "Tap a variant, note what opens (app or browser), what lands in the cart, " +
                                "and come back here for the next one.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    itemsIndexed(variants) { _, v ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(v.title, style = MaterialTheme.typography.titleMedium)
                                Text(v.expect, style = MaterialTheme.typography.bodyMedium)
                                Text(v.url, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { open(v.url) }) { Text("Open") }
                                    OutlinedButton(onClick = { copy(v.url) }) { Text("Copy") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun open(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Nothing can open this link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copy(url: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", url))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }
}
