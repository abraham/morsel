package fyi.morsel.ui.common

import androidx.compose.animation.CapturedAnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import fyi.morsel.R
import kotlinx.coroutines.delay

private const val DEFAULT_LOADING_DELAY_MS = 150L

/**
 * Quiet loading placeholder that fades in an accessible progress indicator after [delayMillis],
 * keeping instant local reads visually calm while still giving feedback on slow loads.
 */
@Composable
fun MorselDelayedLoadingIndicator(
    modifier: Modifier = Modifier,
    contentDescription: String = stringResource(R.string.loading_content_cd),
    delayMillis: Long = DEFAULT_LOADING_DELAY_MS
) {
    var visible by remember(delayMillis) { mutableStateOf(delayMillis <= 0L) }
    LaunchedEffect(delayMillis) {
        if (delayMillis > 0L) {
            delay(delayMillis)
            visible = true
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CapturedAnimatedVisibility(
            visible = visible,
            enter = fadeIn()
        ) {
            CircularProgressIndicator(
                modifier = Modifier.semantics {
                    this.contentDescription = contentDescription
                    liveRegion = LiveRegionMode.Polite
                }
            )
        }
    }
}

/**
 * Centered recoverable failure state shown when a screen's initial data load fails.
 */
@Composable
fun MorselLoadErrorState(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.load_error_title),
    body: String = stringResource(R.string.load_error_body)
) {
    MorselEmptyState(
        title = title,
        body = body,
        primaryActionLabel = stringResource(R.string.action_retry),
        onPrimaryAction = onRetry,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}
