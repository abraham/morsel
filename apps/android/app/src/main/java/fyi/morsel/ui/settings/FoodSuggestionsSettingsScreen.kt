package fyi.morsel.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark

@Composable
fun FoodSuggestionsSettingsScreen(
    bundledFoodSuggestionsEnabled: Boolean,
    onBundledFoodSuggestionsChange: (Boolean) -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_food_suggestions_title),
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        if (isLoading) {
            MorselDelayedLoadingIndicator(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            SettingsSectionGroup(
                title = stringResource(R.string.food_suggestions_section_preferences)
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_autocomplete_title),
                    summary = stringResource(
                        if (bundledFoodSuggestionsEnabled) {
                            R.string.settings_autocomplete_summary_on
                        } else {
                            R.string.settings_autocomplete_summary_off
                        }
                    ),
                    checked = bundledFoodSuggestionsEnabled,
                    onCheckedChange = onBundledFoodSuggestionsChange
                )
            }

            SettingsSectionGroup(
                title = stringResource(R.string.food_suggestions_section_privacy)
            ) {
                Text(
                    text = stringResource(R.string.food_suggestions_privacy_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                )
            }
        }
    }
}

@MorselPreviewLightDark
@Composable
private fun FoodSuggestionsSettingsScreenPreview() {
    FoodSuggestionsSettingsScreen(
        bundledFoodSuggestionsEnabled = true,
        onBundledFoodSuggestionsChange = {},
        onNavigateBack = {}
    )
}
