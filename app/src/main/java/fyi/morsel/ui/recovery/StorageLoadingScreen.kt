package fyi.morsel.ui.recovery

import androidx.compose.animation.CapturedAnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.theme.MorselTheme
import kotlinx.coroutines.delay

private const val CHECKING_INDICATOR_DELAY_MS = 150L

/**
 * Shown while encrypted storage is opening or running Room database migrations after an app update.
 * When [migrating] is true, the loading animation and update message appear immediately; otherwise
 * the indicator fades in after a short delay so instant opens stay visually quiet.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StorageLoadingScreen(migrating: Boolean, modifier: Modifier = Modifier) {
    var showIndicator by remember(migrating) { mutableStateOf(migrating) }
    LaunchedEffect(migrating) {
        if (!migrating) {
            delay(CHECKING_INDICATOR_DELAY_MS)
            showIndicator = true
        }
    }

    val loadingCd = stringResource(
        if (migrating) R.string.storage_migrating_title else R.string.storage_loading_cd
    )

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            CapturedAnimatedVisibility(
                visible = showIndicator,
                enter = fadeIn()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .widthIn(max = MaxContentWidth)
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 24.dp)
                ) {
                    LoadingIndicator(
                        modifier = Modifier
                            .size(56.dp)
                            .semantics {
                                contentDescription = loadingCd
                                liveRegion = LiveRegionMode.Polite
                            }
                    )
                    if (migrating) {
                        Text(
                            text = stringResource(R.string.storage_migrating_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            text = stringResource(R.string.storage_migrating_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun StorageMigratingScreenPreview() {
    MorselTheme(dynamicColor = false) {
        StorageLoadingScreen(migrating = true)
    }
}
