package fyi.morsel.ui.shopping

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingListItem
import fyi.morsel.data.shopping.ShoppingListMetadata
import fyi.morsel.data.shopping.ShoppingListOrganizerMode
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.FoodAutocompleteChipStrip
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselEmptyState
import fyi.morsel.ui.common.MorselFloatingTab
import fyi.morsel.ui.common.MorselFloatingToolbar
import fyi.morsel.ui.common.MorselSpacing
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

@Immutable
data class ShoppingListCallbacks(
    val onToggleItemChecked: (itemId: Long, checked: Boolean) -> Unit = { _, _ -> },
    val onManualInputChange: (String) -> Unit = {},
    val onManualInputFocusChanged: (Boolean) -> Unit = {},
    val onSelectManualSuggestion: (String) -> Unit = {},
    val onAddManualItem: (String) -> Boolean = { false },
    val onDeleteItem: (Long) -> Unit = {},
    val onClearCheckedItems: () -> Unit = {},
    val onClearAll: () -> Unit = {},
    val onUndo: () -> Unit = {},
    val onDismissUndo: (Long) -> Unit = {},
    val onRegenerateFromPlans: () -> Unit = {},
    val onOrganizeWithAi: () -> Unit = {},
    val onCancelAiOrganization: () -> Unit = {},
    val onDismissAiError: () -> Unit = {},
    val onToggleCheckedSectionExpanded: () -> Unit = {},
    val onPlanMeal: (() -> Unit)? = null,
    val onPlanNextWeek: (() -> Unit)? = null,
    val onNavigateBack: () -> Unit = {}
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShoppingListScreen(uiState: ShoppingListUiState, callbacks: ShoppingListCallbacks, modifier: Modifier = Modifier) {
    val locale = LocalLocale.current.platformLocale
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val undoLabel = stringResource(R.string.action_undo)
    val itemRemovedMessage = stringResource(R.string.shopping_list_snackbar_item_removed)

    // Manual input stays in RAM only (not rememberSaveable) to avoid putting grocery text in SavedStateHandle.
    var manualInput by remember { mutableStateOf("") }
    var overflowExpanded by remember { mutableStateOf(false) }
    var showClearConfirmDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(uiState.pendingUndo?.eventId) {
        val pending = uiState.pendingUndo ?: return@LaunchedEffect
        val message = when (pending) {
            is ShoppingListUndo.SingleItem -> itemRemovedMessage

            is ShoppingListUndo.ClearedChecked -> {
                val countLabel = resources.getQuantityString(
                    R.plurals.shopping_list_checked_items_count,
                    pending.items.size,
                    pending.items.size
                )
                resources.getString(R.string.shopping_list_snackbar_checked_cleared, countLabel)
            }
        }
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> callbacks.onUndo()
            SnackbarResult.Dismissed -> callbacks.onDismissUndo(pending.eventId)
        }
    }

    val requestClearList: () -> Unit = {
        if (uiState.uncheckedCount > 0) {
            showClearConfirmDialog = true
        } else {
            callbacks.onClearAll()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.shopping_list_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = callbacks.onNavigateBack,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                },
                actions = {
                    if (uiState.canOrganizeWithAi && !uiState.isOrganizingWithAi) {
                        IconButton(
                            onClick = callbacks.onOrganizeWithAi,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_sparkle),
                                contentDescription = stringResource(R.string.shopping_list_organize_ai_cd)
                            )
                        }
                    }
                    if (uiState.upcomingPlannedMealCount > 0 && !uiState.isGenerating) {
                        IconButton(
                            onClick = callbacks.onRegenerateFromPlans,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.shopping_list_regenerate_cd)
                            )
                        }
                    }
                    if (!uiState.isEmpty) {
                        Box {
                            IconButton(
                                onClick = { overflowExpanded = true },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = stringResource(R.string.shopping_list_more_options_cd)
                                )
                            }
                            DropdownMenu(
                                expanded = overflowExpanded,
                                onDismissRequest = { overflowExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.shopping_list_clear_checked)) },
                                    enabled = uiState.checkedCount > 0,
                                    onClick = {
                                        overflowExpanded = false
                                        callbacks.onClearCheckedItems()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.shopping_list_clear_list)) },
                                    enabled = uiState.totalCount > 0,
                                    onClick = {
                                        overflowExpanded = false
                                        requestClearList()
                                    }
                                )
                            }
                        }
                    }
                }
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = 80.dp)
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            when {
                uiState.isLoading || (uiState.isEmpty && uiState.isGenerating) -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }

                uiState.isEmpty -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ManualAddBar(
                            inputText = manualInput,
                            onInputChange = { updated ->
                                manualInput = updated
                                callbacks.onManualInputChange(updated)
                            },
                            onFocusChanged = callbacks.onManualInputFocusChanged,
                            onSubmit = {
                                if (callbacks.onAddManualItem(manualInput)) {
                                    manualInput = ""
                                }
                            }
                        )
                        if (uiState.autocompleteSuggestions.isNotEmpty()) {
                            FoodAutocompleteChipStrip(
                                suggestions = uiState.autocompleteSuggestions,
                                onSelect = { suggestion ->
                                    manualInput = suggestion.insertText
                                    callbacks.onSelectManualSuggestion(suggestion.insertText)
                                },
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                modifier = Modifier.widthIn(max = MaxContentWidth)
                            )
                        }
                        EmptyShoppingListState(
                            hasUpcomingPlans = uiState.upcomingPlannedMealCount > 0,
                            onBuildFromPlans = callbacks.onRegenerateFromPlans,
                            onPlanMeal = callbacks.onPlanMeal,
                            onPlanNextWeek = callbacks.onPlanNextWeek,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(bottom = 88.dp)
                        )
                    }
                }

                else -> {
                    val summaryText = formatSourceSummary(uiState.metadata, locale)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ManualAddBar(
                            inputText = manualInput,
                            onInputChange = { updated ->
                                manualInput = updated
                                callbacks.onManualInputChange(updated)
                            },
                            onFocusChanged = callbacks.onManualInputFocusChanged,
                            onSubmit = {
                                if (callbacks.onAddManualItem(manualInput)) {
                                    manualInput = ""
                                }
                            }
                        )
                        if (uiState.autocompleteSuggestions.isNotEmpty()) {
                            FoodAutocompleteChipStrip(
                                suggestions = uiState.autocompleteSuggestions,
                                onSelect = { suggestion ->
                                    manualInput = suggestion.insertText
                                    callbacks.onSelectManualSuggestion(suggestion.insertText)
                                },
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                modifier = Modifier.widthIn(max = MaxContentWidth)
                            )
                        }
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            contentPadding = PaddingValues(
                                start = MorselSpacing.Large,
                                top = MorselSpacing.ExtraSmall,
                                end = MorselSpacing.Large,
                                bottom = MorselSpacing.FloatingListBottomPadding
                            ),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (summaryText != null) {
                                item(key = "source_summary") {
                                    Text(
                                        text = summaryText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .widthIn(max = MaxContentWidth)
                                            .padding(bottom = 4.dp)
                                    )
                                }
                            }

                            if (uiState.isOrganizingWithAi) {
                                item(key = "ai_organizing") {
                                    AiOrganizingBanner(
                                        onCancel = callbacks.onCancelAiOrganization,
                                        modifier = Modifier
                                            .widthIn(max = MaxContentWidth)
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            }

                            if (uiState.aiError) {
                                item(key = "ai_error") {
                                    AiErrorBanner(
                                        onDismiss = callbacks.onDismissAiError,
                                        modifier = Modifier
                                            .widthIn(max = MaxContentWidth)
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            }

                            if (uiState.hasPlansDrifted && !uiState.isOrganizingWithAi) {
                                item(key = "stale_plans") {
                                    StalePlansBanner(
                                        onUpdate = callbacks.onRegenerateFromPlans,
                                        modifier = Modifier
                                            .widthIn(max = MaxContentWidth)
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            }

                            if (uiState.allItemsChecked) {
                                item(key = "all_checked") {
                                    AllCheckedCard(
                                        onClearList = callbacks.onClearAll,
                                        modifier = Modifier
                                            .widthIn(max = MaxContentWidth)
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            }

                            for (section in uiState.uncheckedSections) {
                                item(key = "cat_${section.category.name}") {
                                    ShoppingCategoryHeader(
                                        category = section.category,
                                        modifier = Modifier.widthIn(max = MaxContentWidth)
                                    )
                                }
                                items(
                                    items = section.items,
                                    key = { item -> "item_${item.id}" }
                                ) { item ->
                                    ShoppingListItemRow(
                                        item = item,
                                        onToggleChecked = { checked ->
                                            callbacks.onToggleItemChecked(item.id, checked)
                                        },
                                        onDelete = { callbacks.onDeleteItem(item.id) },
                                        modifier = Modifier.widthIn(max = MaxContentWidth)
                                    )
                                }
                            }

                            if (uiState.checkedItems.isNotEmpty()) {
                                item(key = "checked_header") {
                                    CheckedSectionHeader(
                                        checkedCount = uiState.checkedCount,
                                        expanded = uiState.checkedSectionExpanded,
                                        onToggleExpanded = callbacks.onToggleCheckedSectionExpanded,
                                        onClearChecked = callbacks.onClearCheckedItems,
                                        modifier = Modifier.widthIn(max = MaxContentWidth)
                                    )
                                }
                                if (uiState.checkedSectionExpanded) {
                                    items(
                                        items = uiState.checkedItems,
                                        key = { item -> "checked_${item.id}" }
                                    ) { item ->
                                        ShoppingListItemRow(
                                            item = item,
                                            onToggleChecked = { checked ->
                                                callbacks.onToggleItemChecked(item.id, checked)
                                            },
                                            onDelete = { callbacks.onDeleteItem(item.id) },
                                            modifier = Modifier.widthIn(max = MaxContentWidth)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            MorselFloatingToolbar(
                selectedTab = MorselFloatingTab.SHOPPING,
                onSelectLog = callbacks.onNavigateBack,
                onSelectShopping = {},
                shoppingBadgeCount = uiState.uncheckedCount,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(start = 16.dp, bottom = FloatingToolbarDefaults.ScreenOffset)
            )
        }
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text(text = stringResource(R.string.shopping_list_clear_dialog_title)) },
            text = { Text(text = stringResource(R.string.shopping_list_clear_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        callbacks.onClearAll()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.shopping_list_clear_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirmDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun formatSourceSummary(metadata: ShoppingListMetadata?, locale: Locale): String? {
    if (metadata == null || metadata.sourceMealCount <= 0) return null
    val mealsLabel = pluralStringResource(
        R.plurals.shopping_list_planned_meals_count,
        metadata.sourceMealCount,
        metadata.sourceMealCount
    )
    val start = metadata.sourceStartDate
    val end = metadata.sourceEndDate
    val base = if (start != null && end != null) {
        val dateText = if (start == end) {
            DateTimeFormatting.formatMonthDay(start, includeYear = false, locale = locale)
        } else {
            DateTimeFormatting.formatWeekRange(start, end, currentYear = start.year, locale = locale)
        }
        stringResource(R.string.shopping_list_source_summary_range, mealsLabel, dateText)
    } else {
        stringResource(R.string.shopping_list_source_summary_count_only, mealsLabel)
    }
    return if (metadata.organizerMode == ShoppingListOrganizerMode.GEMMA_AI) {
        stringResource(R.string.shopping_list_source_summary_ai, base)
    } else {
        base
    }
}

@Composable
private fun EmptyShoppingListState(
    hasUpcomingPlans: Boolean,
    onBuildFromPlans: () -> Unit,
    onPlanMeal: (() -> Unit)?,
    onPlanNextWeek: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    MorselEmptyState(
        title = stringResource(
            if (hasUpcomingPlans) {
                R.string.shopping_list_empty_has_plans_title
            } else {
                R.string.shopping_list_empty_title
            }
        ),
        body = stringResource(
            if (hasUpcomingPlans) {
                R.string.shopping_list_empty_has_plans_body
            } else {
                R.string.shopping_list_empty_body
            }
        ),
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_shopping_cart),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp)
            )
        },
        primaryActionLabel = when {
            hasUpcomingPlans -> stringResource(R.string.shopping_list_empty_generate_cta)
            onPlanMeal != null -> stringResource(R.string.shopping_list_empty_plan_cta)
            else -> null
        },
        onPrimaryAction = when {
            hasUpcomingPlans -> onBuildFromPlans
            onPlanMeal != null -> onPlanMeal
            else -> null
        },
        extraContent = if (!hasUpcomingPlans && onPlanNextWeek != null) {
            {
                TextButton(
                    onClick = onPlanNextWeek,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_plan_next_week))
                }
            }
        } else {
            null
        },
        modifier = modifier
    )
}

@PreviewLightDark
@Composable
private fun ShoppingListPopulatedPreview() {
    val now = Instant.parse("2026-11-22T09:00:00Z")
    val item = { id: Long, name: String, cat: ShoppingCategory, count: Int, checked: Boolean, manual: Boolean ->
        ShoppingListItem(
            id = id,
            name = name,
            normalizedName = name.lowercase(Locale.ROOT),
            category = cat,
            mealCount = count,
            isChecked = checked,
            isManual = manual,
            position = id.toInt(),
            createdAt = now,
            updatedAt = now
        )
    }
    MorselTheme(dynamicColor = false) {
        ShoppingListScreen(
            uiState = ShoppingListUiState(
                isLoading = false,
                metadata = ShoppingListMetadata(
                    sourcePlanFingerprint = "fp",
                    sourceMealCount = 9,
                    sourceStartDate = LocalDate.of(2026, 11, 22),
                    sourceEndDate = LocalDate.of(2026, 11, 28),
                    organizerMode = ShoppingListOrganizerMode.DETERMINISTIC,
                    generatedAt = now,
                    updatedAt = now
                ),
                uncheckedSections = listOf(
                    ShoppingListCategorySection(
                        ShoppingCategory.PRODUCE,
                        listOf(
                            item(1, "Broccoli", ShoppingCategory.PRODUCE, 3, false, false),
                            item(2, "Asparagus", ShoppingCategory.PRODUCE, 1, false, false)
                        )
                    ),
                    ShoppingListCategorySection(
                        ShoppingCategory.BAKERY_AND_GRAINS,
                        listOf(item(3, "Granola", ShoppingCategory.BAKERY_AND_GRAINS, 7, false, false))
                    )
                ),
                checkedItems = listOf(
                    item(4, "Olive oil", ShoppingCategory.PANTRY, 0, true, true)
                ),
                upcomingPlannedMealCount = 9,
                hasPlansDrifted = true,
                canOrganizeWithAi = true
            ),
            callbacks = ShoppingListCallbacks()
        )
    }
}

@PreviewLightDark
@Composable
private fun ShoppingListEmptyPreview() {
    MorselTheme(dynamicColor = false) {
        ShoppingListScreen(
            uiState = ShoppingListUiState(isLoading = false),
            callbacks = ShoppingListCallbacks(onPlanMeal = {})
        )
    }
}
