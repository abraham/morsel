package fyi.morsel.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.morselScaffoldWindowInsets

@Composable
fun SyncSetupScreen(
    uiState: SyncSetupUiState,
    onBaseUrlChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onTestConnection: () -> Unit,
    onCreateVault: () -> Unit,
    onChangeServer: () -> Unit,
    onBackupRecoveryPhrase: () -> Unit,
    onPairAnotherDevice: () -> Unit,
    onJoinWithRecoveryPhrase: () -> Unit,
    onJoinWithQrCode: () -> Unit,
    onDone: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onContinueWithUrl: () -> Unit = onTestConnection,
    onOpenBrowserAgain: () -> Unit = {},
    onUsePasswordInstead: () -> Unit = {}
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.sync_setup_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (uiState.step) {
                    SyncSetupStep.CONNECT -> ConnectStepContent(
                        uiState = uiState,
                        onBaseUrlChanged = onBaseUrlChanged,
                        onUsernameChanged = onUsernameChanged,
                        onPasswordChanged = onPasswordChanged,
                        onTogglePasswordVisibility = onTogglePasswordVisibility,
                        onContinueWithUrl = onContinueWithUrl,
                        onOpenBrowserAgain = onOpenBrowserAgain,
                        onUsePasswordInstead = onUsePasswordInstead,
                        onTestConnection = onTestConnection
                    )

                    SyncSetupStep.CREATE_READY -> CreateReadyStepContent(
                        uiState = uiState,
                        onCreateVault = onCreateVault,
                        onChangeServer = onChangeServer
                    )

                    SyncSetupStep.EXISTING_VAULT_FOUND -> ExistingVaultStepContent(
                        uiState = uiState,
                        onJoinWithRecoveryPhrase = onJoinWithRecoveryPhrase,
                        onJoinWithQrCode = onJoinWithQrCode,
                        onChangeServer = onChangeServer
                    )

                    SyncSetupStep.CREATED -> CreatedStepContent(
                        onBackupRecoveryPhrase = onBackupRecoveryPhrase,
                        onPairAnotherDevice = onPairAnotherDevice,
                        onDone = onDone
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectStepContent(
    uiState: SyncSetupUiState,
    onBaseUrlChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onContinueWithUrl: () -> Unit,
    onOpenBrowserAgain: () -> Unit,
    onUsePasswordInstead: () -> Unit,
    onTestConnection: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Text(
            text = stringResource(R.string.sync_setup_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp)
        )
    }

    IncognitoTextInput {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = uiState.baseUrl,
                onValueChange = onBaseUrlChanged,
                label = { Text(stringResource(R.string.sync_setup_url_label)) },
                placeholder = { Text(stringResource(R.string.sync_setup_url_placeholder)) },
                singleLine = true,
                enabled = !uiState.isBusy,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = if (uiState.authStage == WebDavAuthStage.BASIC_CREDENTIALS) {
                        ImeAction.Next
                    } else {
                        ImeAction.Done
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            )

            if (uiState.authStage == WebDavAuthStage.BASIC_CREDENTIALS) {
                if (uiState.showBasicFallbackHint) {
                    Text(
                        text = stringResource(R.string.sync_setup_basic_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedTextField(
                    value = uiState.username,
                    onValueChange = onUsernameChanged,
                    label = { Text(stringResource(R.string.sync_setup_username_label)) },
                    singleLine = true,
                    enabled = !uiState.isBusy,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Next
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = uiState.passwordOrToken,
                    onValueChange = onPasswordChanged,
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
                                    if (uiState.passwordVisible) {
                                        R.drawable.ic_visibility_off
                                    } else {
                                        R.drawable.ic_visibility
                                    }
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
    }

    if (uiState.authStage == WebDavAuthStage.OAUTH_PENDING) {
        OAuthWaitingCard(host = uiState.connectedHost.orEmpty())
    }

    uiState.error?.let { error ->
        SyncSetupErrorBanner(error = error)
    }

    when (uiState.authStage) {
        WebDavAuthStage.URL_ONLY -> {
            Button(
                onClick = onContinueWithUrl,
                enabled = !uiState.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        if (uiState.isBusy) R.string.sync_setup_checking_server else R.string.sync_setup_continue
                    )
                )
            }
        }

        WebDavAuthStage.OAUTH_PENDING -> {
            Button(
                onClick = onOpenBrowserAgain,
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
        }

        WebDavAuthStage.BASIC_CREDENTIALS -> {
            Button(
                onClick = onTestConnection,
                enabled = !uiState.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        if (uiState.isBusy) {
                            R.string.sync_setup_testing_connection
                        } else {
                            R.string.sync_setup_test_connection
                        }
                    )
                )
            }
        }
    }
}

@Composable
internal fun OAuthWaitingCard(host: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_setup_oauth_waiting_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_setup_oauth_waiting_body, host),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CreateReadyStepContent(uiState: SyncSetupUiState, onCreateVault: () -> Unit, onChangeServer: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_setup_connected_title, uiState.connectedHost.orEmpty()),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_setup_create_ready_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    uiState.error?.let { error ->
        SyncSetupErrorBanner(error = error)
    }

    Button(
        onClick = onCreateVault,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(
            text = stringResource(
                if (uiState.isBusy) R.string.sync_setup_creating_vault else R.string.sync_setup_create_vault_action
            )
        )
    }

    TextButton(
        onClick = onChangeServer,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_change_server))
    }
}

@Composable
private fun ExistingVaultStepContent(
    uiState: SyncSetupUiState,
    onJoinWithRecoveryPhrase: () -> Unit,
    onJoinWithQrCode: () -> Unit,
    onChangeServer: () -> Unit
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
                text = stringResource(R.string.sync_setup_existing_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            val prefix = uiState.existingVaultIdPrefix
            val host = uiState.connectedHost.orEmpty()
            Text(
                text = if (prefix != null) {
                    stringResource(R.string.sync_setup_existing_body, prefix, host)
                } else {
                    stringResource(R.string.sync_setup_existing_body_unknown, host)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Button(
        onClick = onJoinWithRecoveryPhrase,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_join_with_phrase_action))
    }

    OutlinedButton(
        onClick = onJoinWithQrCode,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_join_with_qr_action))
    }

    TextButton(
        onClick = onChangeServer,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_change_server))
    }
}

@Composable
private fun CreatedStepContent(
    onBackupRecoveryPhrase: () -> Unit,
    onPairAnotherDevice: () -> Unit,
    onDone: () -> Unit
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
                text = stringResource(R.string.sync_setup_created_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_setup_created_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Button(
        onClick = onBackupRecoveryPhrase,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_backup_phrase_action))
    }

    OutlinedButton(
        onClick = onPairAnotherDevice,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_pair_device_action))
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
private fun SyncSetupErrorBanner(error: SyncSetupError) {
    Text(
        text = stringResource(error.toStringRes()),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}
