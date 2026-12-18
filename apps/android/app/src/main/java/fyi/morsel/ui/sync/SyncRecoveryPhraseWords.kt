package fyi.morsel.ui.sync

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.sync.Bip39Codec

@Composable
internal fun SyncRecoveryPhraseWords(words: List<String>, onStartVerify3Words: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val phraseLabel = stringResource(R.string.sync_phrase_view_title)
    val hasCompletePhrase = words.size == Bip39Codec.WORD_COUNT

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Text(
            text = stringResource(R.string.sync_phrase_warning),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp)
        )
    }

    OutlinedButton(
        onClick = {
            val clip = ClipData.newPlainText(phraseLabel, words.joinToString(" "))
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        },
        enabled = hasCompletePhrase,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_phrase_copy_action))
    }

    val half = (words.size + 1) / 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in 0 until half) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WordCard(
                    number = row + 1,
                    word = words[row],
                    modifier = Modifier.weight(1f)
                )
                val rightIndex = row + half
                if (rightIndex < words.size) {
                    WordCard(
                        number = rightIndex + 1,
                        word = words[rightIndex],
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    Button(
        onClick = onStartVerify3Words,
        enabled = hasCompletePhrase,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_phrase_verify_3_words_action))
    }

    TextButton(
        onClick = onDone,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_done_action))
    }
}

@Composable
private fun WordCard(number: Int, word: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$number.",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = word,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
