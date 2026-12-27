package fyi.morsel.benchmark

import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import fyi.morsel.MorselApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fills the encrypted log with synthetic data. Only compiled into benchmark builds. */
class SeedLogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply { text = "Seeding" }
        setContentView(status)
        val container = (application as MorselApplication).container
        lifecycleScope.launch {
            status.text = try {
                withContext(Dispatchers.Default) { SyntheticLog(container, filesDir).seedOnce() }
                "Seeded"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Seeding failed: $e"
            }
        }
    }
}
