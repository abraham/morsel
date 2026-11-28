package fyi.morsel.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.rememberSyncedTextFieldState

@Composable
internal fun GeocodingServerDialog(
    urlInput: String,
    hasError: Boolean,
    onUrlInputChange: (String) -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.locations_server_dialog_title)) },
        text = {
            ExcludeModalWindowFromAutofill()
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.locations_server_dialog_body),
                    style = MaterialTheme.typography.bodyMedium
                )
                val urlState = rememberSyncedTextFieldState(
                    text = urlInput,
                    onTextChange = onUrlInputChange
                )
                IncognitoTextInput {
                    OutlinedTextField(
                        state = urlState,
                        shape = MaterialTheme.shapes.medium,
                        label = { Text(text = stringResource(R.string.locations_server_url_label)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        isError = hasError,
                        supportingText = if (hasError) {
                            { Text(text = stringResource(R.string.locations_server_url_error)) }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                TextButton(
                    onClick = onReset,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.locations_server_reset))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSave,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.action_cancel))
            }
        }
    )
}
