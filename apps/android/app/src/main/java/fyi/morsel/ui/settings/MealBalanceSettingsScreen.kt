package fyi.morsel.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.balance.PersonalPhraseOverride
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.ui.balance.HealthyEatingPlateAboutSheet
import fyi.morsel.ui.balance.labelRes
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.Instant

@Composable
fun MealBalanceSettingsScreen(
    mealBalanceHighlightsEnabled: Boolean,
    onMealBalanceHighlightsChange: (Boolean) -> Unit,
    personalPlateRules: List<PersonalPhraseOverride>,
    onDeletePersonalPlateRule: (PersonalPhraseOverride) -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    loadError: Boolean = false,
    onRetryLoad: () -> Unit = {}
) {
    var showAboutSheet by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_meal_balance_row_title),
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
        if (loadError) {
            MorselLoadErrorState(
                onRetry = onRetryLoad,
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
                title = stringResource(R.string.meal_balance_settings_section_display)
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_meal_balance_title),
                    summary = stringResource(
                        if (mealBalanceHighlightsEnabled) {
                            R.string.settings_meal_balance_summary_on
                        } else {
                            R.string.settings_meal_balance_summary_off
                        }
                    ),
                    checked = mealBalanceHighlightsEnabled,
                    onCheckedChange = onMealBalanceHighlightsChange
                )
                SettingsNavigationRow(
                    title = stringResource(R.string.meal_balance_settings_about_title),
                    summary = stringResource(R.string.meal_balance_settings_about_summary),
                    isErrorSummary = false,
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = { showAboutSheet = true }
                )
            }

            SettingsSectionGroup(
                title = stringResource(R.string.settings_meal_balance_rules_title)
            ) {
                if (personalPlateRules.isEmpty()) {
                    Text(
                        text = stringResource(R.string.meal_balance_settings_rules_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                    )
                } else {
                    personalPlateRules.forEach { rule ->
                        PersonalPlateRuleRow(
                            rule = rule,
                            onDelete = { onDeletePersonalPlateRule(rule) }
                        )
                    }
                }
            }
        }
    }

    if (showAboutSheet) {
        HealthyEatingPlateAboutSheet(onDismiss = { showAboutSheet = false })
    }
}

@Composable
private fun PersonalPlateRuleRow(rule: PersonalPhraseOverride, onDelete: () -> Unit) {
    val categoriesText = if (rule.categories.isEmpty()) {
        stringResource(R.string.settings_meal_balance_rules_ignored)
    } else {
        rule.categories.map { stringResource(it.labelRes()) }.joinToString(", ")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = rule.displayPhrase,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = categoriesText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(
                    R.string.settings_meal_balance_rules_delete_cd,
                    rule.displayPhrase
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@MorselPreviewLightDark
@Composable
private fun MealBalanceSettingsScreenPreview() {
    MealBalanceSettingsScreen(
        mealBalanceHighlightsEnabled = true,
        onMealBalanceHighlightsChange = {},
        personalPlateRules = listOf(
            PersonalPhraseOverride(
                normalizedPhrase = "sourdough toast",
                displayPhrase = "Sourdough toast",
                categories = listOf(PlateCategory.WHOLE_GRAINS),
                updatedAt = Instant.EPOCH
            )
        ),
        onDeletePersonalPlateRule = {},
        onNavigateBack = {}
    )
}
