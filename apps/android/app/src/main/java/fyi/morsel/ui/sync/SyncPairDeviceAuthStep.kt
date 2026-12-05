package fyi.morsel.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.IncognitoTextInput

@Composable
internal fun PairDeviceAuthContent(
    uiState: SyncPairUiState,
    onUsernameInputChanged: (String) -> Unit,
    onPasswordInputChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onStartOrRetryOAuthSignIn: () -> Unit,
    onUsePasswordInstead: () -> Unit,
    onSubmitPassword: () -> Unit,
    onCancel: () -> Unit,
    errorBanner: @Composable (SyncPairError) -> Unit
) {
    if (uiState.authStage == WebDavAuthStage.OAUTH_PENDING) {
        PairDeviceOAuthPrompt(
            uiState = uiState,
            onStartOrRetryOAuthSignIn = onStartOrRetryOAuthSignIn,
            onUsePasswordInstead = onUsePasswordInstead,
            onCancel = onCancel,
            errorBanner = errorBanner
        )
        return
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_password_prompt_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(
                    R.string.sync_pair_password_prompt_body,
                    uiState.scannedHost.orEmpty(),
                    uiState.scannedUsername.orEmpty()
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    IncognitoTextInput {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (uiState.scannedUsername.isNullOrBlank()) {
                OutlinedTextField(
                    value = uiState.usernameInput,
                    onValueChange = onUsernameInputChanged,
                    label = { Text(stringResource(R.string.sync_setup_username_label)) },
                    singleLine = true,
                    enabled = !uiState.isBusy,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Next
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = uiState.passwordInput,
                onValueChange = onPasswordInputChanged,
                label = { Text(stringResource(R.string.sync_setup_password_label)) },
                singleLine = true,
                enabled = !uiState.isBusy,
                visualTransformation = if (uiState.passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                trailingIcon = {
                    IconButton(onClick = onTogglePasswordVisibility) {
                        Icon(
                            painter = painterResource(
                                if (uiState.passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                            ),
                            contentDescription = stringResource(
                                if (uiState.passwordVisible) {
                                    R.string.sync_setup_hide_password_cd
                                } else {
                                    R.string.sync_setup_show_password_cd
                                }
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    uiState.error?.let { errorBanner(it) }

    Button(
        onClick = onSubmitPassword,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(
            text = stringResource(
                if (uiState.isBusy) R.string.sync_pair_verifying else R.string.sync_pair_continue_action
            )
        )
    }

    TextButton(
        onClick = onCancel,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.action_cancel))
    }
}

@Composable
private fun PairDeviceOAuthPrompt(
    uiState: SyncPairUiState,
    onStartOrRetryOAuthSignIn: () -> Unit,
    onUsePasswordInstead: () -> Unit,
    onCancel: () -> Unit,
    errorBanner: @Composable (SyncPairError) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(
                    if (uiState.oauthAwaitingCallback) {
                        R.string.sync_setup_oauth_waiting_title
                    } else {
                        R.string.sync_setup_oauth_sign_in_browser
                    }
                ),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_pair_oauth_prompt_body, uiState.scannedHost.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    uiState.error?.let { errorBanner(it) }
    Button(
        onClick = onStartOrRetryOAuthSignIn,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(
            text = stringResource(
                when {
                    uiState.isBusy -> R.string.sync_setup_oauth_completing
                    uiState.oauthAwaitingCallback -> R.string.sync_setup_oauth_open_browser_again
                    else -> R.string.sync_setup_oauth_sign_in_browser
                }
            )
        )
    }
    TextButton(
        onClick = onUsePasswordInstead,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_use_password_instead))
    }
    TextButton(
        onClick = onCancel,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.action_cancel))
    }
}
