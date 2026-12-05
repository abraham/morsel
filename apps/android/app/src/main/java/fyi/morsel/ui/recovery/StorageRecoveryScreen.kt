package fyi.morsel.ui.recovery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.theme.MorselPreviewLightDark

/**
 * Shown instead of the app when encrypted storage can't be opened. Data is never deleted without the user
 * explicitly choosing (and confirming) a reset.
 */
@Composable
fun StorageRecoveryScreen(
    unrecoverable: Boolean,
    onRetry: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
    onResetAndRestoreFromSync: (() -> Unit)? = null
) {
    var showResetDialog by rememberSaveable { mutableStateOf(false) }
    var showRestoreDialog by rememberSaveable { mutableStateOf(false) }
    val busyCd = stringResource(R.string.storage_loading_cd)

    Surface(modifier = modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.safeDrawingPadding()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .widthIn(max = MaxContentWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
            ) {
                Text(
                    text = stringResource(R.string.storage_error_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = stringResource(
                        if (unrecoverable) R.string.storage_error_unrecoverable_body else R.string.storage_error_body
                    ),
                    style = MaterialTheme.typography.bodyLarge
                )
                if (isBusy) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = busyCd
                                liveRegion = LiveRegionMode.Polite
                            }
                    )
                }
                Button(
                    onClick = onRetry,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(text = stringResource(R.string.action_retry))
                }
                if (unrecoverable) {
                    if (onResetAndRestoreFromSync != null) {
                        OutlinedButton(
                            onClick = { showRestoreDialog = true },
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(text = stringResource(R.string.action_reset_and_restore_sync))
                        }
                    }
                    OutlinedButton(
                        onClick = { showResetDialog = true },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = stringResource(R.string.action_reset_storage))
                    }
                }
            }
        }
    }

    if (showResetDialog && !isBusy) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text(text = stringResource(R.string.storage_reset_title)) },
            text = { Text(text = stringResource(R.string.storage_reset_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetDialog = false
                        onReset()
                    }
                ) {
                    Text(text = stringResource(R.string.action_delete_everything))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showRestoreDialog && !isBusy && onResetAndRestoreFromSync != null) {
        AlertDialog(
            onDismissRequest = { showRestoreDialog = false },
            title = { Text(text = stringResource(R.string.storage_reset_restore_title)) },
            text = { Text(text = stringResource(R.string.storage_reset_restore_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestoreDialog = false
                        onResetAndRestoreFromSync()
                    }
                ) {
                    Text(text = stringResource(R.string.action_reset_and_restore_sync))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreDialog = false }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@MorselPreviewLightDark
@Composable
private fun StorageRecoveryScreenPreview() {
    StorageRecoveryScreen(
        unrecoverable = true,
        onRetry = {},
        onReset = {}
    )
}
