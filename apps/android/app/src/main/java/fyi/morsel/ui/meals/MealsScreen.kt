package fyi.morsel.ui.meals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.meals.MealSummary
import fyi.morsel.ui.balance.MiniPlateIndicator
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselEmptyState
import fyi.morsel.ui.common.MorselFloatingTab
import fyi.morsel.ui.common.MorselFloatingToolbar
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@Immutable
data class MealsCallbacks(
    val onFilterChange: (MealsFilter) -> Unit = {},
    val onOpenSearch: () -> Unit = {},
    val onCloseSearch: () -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onClearSearch: () -> Unit = {},
    val onToggleFavorite: (MealSummary) -> Unit = {},
    val onOpenSheet: (MealSummary) -> Unit = {},
    val onDismissSheet: () -> Unit = {},
    val onSheetNameChange: (String) -> Unit = {},
    val onSheetDescriptionChange: (String) -> Unit = {},
    val onSheetFavoriteChange: (Boolean) -> Unit = {},
    val onSheetSlotChange: (EntrySlot?) -> Unit = {},
    val onSheetPreparationChange: (Preparation?) -> Unit = {},
    val onSaveSheet: () -> Unit = {},
    val onRemoveSavedMeal: () -> Unit = {},
    val onUndoDelete: () -> Unit = {},
    val onDismissUndo: (Long) -> Unit = {},
    val onLogNow: (SavedMealSheetDraft) -> Unit = {},
    val onPlanMeal: (SavedMealSheetDraft) -> Unit = {},
    val onLogFood: () -> Unit = {},
    val onSelectLog: () -> Unit = {},
    val onSelectShopping: (() -> Unit)? = null,
    val onOpenSettings: (() -> Unit)? = null,
    val onRetryLoad: () -> Unit = {}
)

@Composable
fun MealsScreen(
    uiState: MealsUiState,
    clock: Clock,
    zoneId: ZoneId,
    canPlanMeal: Boolean,
    callbacks: MealsCallbacks,
    modifier: Modifier = Modifier
) {
    val locale = LocalLocale.current.platformLocale
    val today = remember(clock, zoneId) { clock.instant().atZone(zoneId).toLocalDate() }
    val snackbarHostState = remember { SnackbarHostState() }
    val undoLabel = stringResource(R.string.action_undo)
    val removedFavoriteMsg = stringResource(R.string.meals_snackbar_favorite_removed)
    val removedSavedMsg = stringResource(R.string.meals_snackbar_saved_removed)

    val pendingUndo = uiState.pendingUndo
    LaunchedEffect(pendingUndo?.token) {
        if (pendingUndo != null) {
            val result = snackbarHostState.showSnackbar(
                message = if (pendingUndo.wasRemovedFromFavorites) removedFavoriteMsg else removedSavedMsg,
                actionLabel = undoLabel,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                callbacks.onUndoDelete()
            } else {
                callbacks.onDismissUndo(pendingUndo.token)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = 84.dp)
            )
        },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.meals_title)) },
                actions = {
                    if (uiState.totalMealCount > 0) {
                        IconButton(
                            onClick = {
                                if (uiState.isSearchActive) {
                                    callbacks.onCloseSearch()
                                } else {
                                    callbacks.onOpenSearch()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (uiState.isSearchActive) Icons.Filled.Close else Icons.Filled.Search,
                                contentDescription = stringResource(
                                    if (uiState.isSearchActive) {
                                        R.string.meals_search_close_cd
                                    } else {
                                        R.string.meals_search_open_cd
                                    }
                                )
                            )
                        }
                    }
                    callbacks.onOpenSettings?.let { openSettings ->
                        IconButton(onClick = openSettings) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = stringResource(R.string.settings_title)
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .align(Alignment.TopCenter)
                    .widthIn(max = MaxContentWidth)
            ) {
                if (uiState.isSearchActive) {
                    MealsSearchField(
                        query = uiState.searchQuery,
                        onQueryChange = callbacks.onSearchQueryChange,
                        onClear = callbacks.onClearSearch,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                if (uiState.totalMealCount > 0) {
                    MealsFilterBar(
                        selectedFilter = uiState.selectedFilter,
                        onFilterChange = callbacks.onFilterChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }

                when {
                    uiState.isLoading -> {
                        MorselDelayedLoadingIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }

                    uiState.loadError -> {
                        MorselLoadErrorState(
                            onRetry = callbacks.onRetryLoad,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(bottom = 88.dp)
                        )
                    }

                    uiState.totalMealCount == 0 -> {
                        MorselEmptyState(
                            title = stringResource(R.string.meals_empty_title),
                            body = stringResource(R.string.meals_empty_subtitle),
                            icon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_meals),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(36.dp)
                                )
                            },
                            primaryActionLabel = stringResource(R.string.action_log_food),
                            onPrimaryAction = callbacks.onLogFood,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(bottom = 88.dp)
                        )
                    }

                    !uiState.hasVisibleMeals -> {
                        MealsFilteredEmptyState(
                            filter = uiState.selectedFilter,
                            hasSearchQuery = uiState.searchQuery.isNotBlank(),
                            onClearSearch = callbacks.onClearSearch,
                            onShowAll = { callbacks.onFilterChange(MealsFilter.ALL) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(bottom = 88.dp)
                        )
                    }

                    else -> {
                        MealsContentList(
                            uiState = uiState,
                            today = today,
                            zoneId = zoneId,
                            locale = locale,
                            callbacks = callbacks,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
            }

            MorselFloatingToolbar(
                selectedTab = MorselFloatingTab.MEALS,
                onSelectLog = callbacks.onSelectLog,
                onSelectMeals = {},
                onSelectShopping = callbacks.onSelectShopping,
                shoppingBadgeCount = uiState.activeShoppingListUncheckedCount,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(start = 16.dp, bottom = FloatingToolbarDefaults.ScreenOffset)
            )
        }
    }

    uiState.sheetDraft?.let { draft ->
        SavedMealSheet(
            draft = draft,
            isSaving = uiState.isSavingSheet,
            canPlanMeal = canPlanMeal,
            callbacks = callbacks
        )
    }
}

@Composable
private fun MealsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state = rememberSyncedTextFieldState(text = query, onTextChange = onQueryChange)
    IncognitoTextInput {
        OutlinedTextField(
            state = state,
            placeholder = { Text(stringResource(R.string.meals_search_placeholder)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            shape = MaterialTheme.shapes.medium,
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = onClear) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.meals_search_clear_cd)
                        )
                    }
                }
            } else {
                null
            },
            modifier = modifier
        )
    }
}

@Composable
private fun MealsFilterBar(
    selectedFilter: MealsFilter,
    onFilterChange: (MealsFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    val filters = listOf(
        MealsFilter.ALL to stringResource(R.string.meals_filter_all),
        MealsFilter.FAVORITES to stringResource(R.string.meals_filter_favorites),
        MealsFilter.NAMED to stringResource(R.string.meals_filter_named)
    )
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        filters.forEachIndexed { index, (filter, label) ->
            val shapes = when (index) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                filters.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            ToggleButton(
                checked = selectedFilter == filter,
                onCheckedChange = { onFilterChange(filter) },
                shapes = shapes,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun MealsContentList(
    uiState: MealsUiState,
    today: LocalDate,
    zoneId: ZoneId,
    locale: Locale,
    callbacks: MealsCallbacks,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (uiState.isShowingSections) {
            if (uiState.favoriteSection.isNotEmpty()) {
                item(key = "section_favorites") {
                    MealsSectionHeader(title = stringResource(R.string.meals_section_favorites))
                }
                items(items = uiState.favoriteSection, key = { "fav:${it.normalizedKey}" }) { summary ->
                    MealSummaryCard(
                        summary = summary,
                        parsedBalance = uiState.parsedBalancesByKey[summary.normalizedKey],
                        showBalance = uiState.showBalanceHighlights,
                        today = today,
                        zoneId = zoneId,
                        locale = locale,
                        onClick = { callbacks.onOpenSheet(summary) },
                        onToggleFavorite = { callbacks.onToggleFavorite(summary) }
                    )
                }
            }
            if (uiState.mostLoggedSection.isNotEmpty()) {
                if (uiState.favoriteSection.isNotEmpty()) {
                    item(key = "section_most_logged") {
                        MealsSectionHeader(
                            title = stringResource(R.string.meals_section_most_logged),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
                items(items = uiState.mostLoggedSection, key = { "logged:${it.normalizedKey}" }) { summary ->
                    MealSummaryCard(
                        summary = summary,
                        parsedBalance = uiState.parsedBalancesByKey[summary.normalizedKey],
                        showBalance = uiState.showBalanceHighlights,
                        today = today,
                        zoneId = zoneId,
                        locale = locale,
                        onClick = { callbacks.onOpenSheet(summary) },
                        onToggleFavorite = { callbacks.onToggleFavorite(summary) }
                    )
                }
            }
        } else {
            items(items = uiState.flatResults, key = { "flat:${it.normalizedKey}" }) { summary ->
                MealSummaryCard(
                    summary = summary,
                    parsedBalance = uiState.parsedBalancesByKey[summary.normalizedKey],
                    showBalance = uiState.showBalanceHighlights,
                    today = today,
                    zoneId = zoneId,
                    locale = locale,
                    onClick = { callbacks.onOpenSheet(summary) },
                    onToggleFavorite = { callbacks.onToggleFavorite(summary) }
                )
            }
        }
    }
}

@Composable
private fun MealsSectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .padding(vertical = 4.dp)
            .semantics { heading() }
    )
}

@Composable
private fun MealSummaryCard(
    summary: MealSummary,
    parsedBalance: ParsedItemBalance?,
    showBalance: Boolean,
    today: LocalDate,
    zoneId: ZoneId,
    locale: Locale,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    val favoriteCd = stringResource(
        if (summary.isFavorite) R.string.meals_favorite_remove_cd else R.string.meals_favorite_add_cd,
        summary.displayTitle
    )
    val frequencyBadgeText = if (summary.useCount > 0) {
        stringResource(R.string.meals_frequency_badge, summary.useCount)
    } else {
        null
    }
    val frequencyCd = if (summary.useCount > 0) {
        pluralStringResource(R.plurals.meals_frequency_cd, summary.useCount, summary.useCount)
    } else {
        null
    }
    val lastLoggedText = summary.lastUsedAt?.let { instant ->
        formatLastLogged(instant, today, zoneId, locale)
    } ?: stringResource(R.string.meals_saved_not_yet_logged)

    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = summary.displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (summary.hasDistinctName) {
                    Text(
                        text = summary.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    if (frequencyBadgeText != null) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.semantics {
                                if (frequencyCd != null) contentDescription = frequencyCd
                            }
                        ) {
                            Text(
                                text = frequencyBadgeText,
                                style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    summary.effectiveSlot?.let { slot ->
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ) {
                            Text(
                                text = stringResource(slot.labelRes()),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (showBalance && parsedBalance != null) {
                        val categories = parsedBalance.spans.flatMapTo(HashSet()) { it.categories }
                        val coveredSections = categories.mapNotNullTo(HashSet()) { it.plateSection }
                        if (coveredSections.isNotEmpty()) {
                            MiniPlateIndicator(
                                coveredSections = coveredSections,
                                hasVegetables = PlateCategory.VEGETABLES in categories,
                                hasFruits = PlateCategory.FRUITS in categories,
                                size = 18.dp,
                                includeSemantics = false
                            )
                        }
                    }
                    Text(
                        text = lastLoggedText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }

            IconButton(
                onClick = onToggleFavorite,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Icon(
                    painter = painterResource(
                        if (summary.isFavorite) R.drawable.ic_star else R.drawable.ic_star_border
                    ),
                    contentDescription = favoriteCd,
                    tint = if (summary.isFavorite) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

@Composable
private fun formatLastLogged(instant: Instant, today: LocalDate, zoneId: ZoneId, locale: Locale): String {
    val date = instant.atZone(zoneId).toLocalDate()
    val dateLabel = when (DateTimeFormatting.dayHeader(date, today)) {
        DayHeaderLabel.Today -> stringResource(R.string.day_today)

        DayHeaderLabel.Yesterday -> stringResource(R.string.day_yesterday)

        is DayHeaderLabel.Date -> DateTimeFormatting.formatMonthDay(
            date = date,
            includeYear = date.year != today.year,
            locale = locale
        )
    }
    return stringResource(R.string.meals_last_logged, dateLabel)
}

@Composable
private fun MealsFilteredEmptyState(
    filter: MealsFilter,
    hasSearchQuery: Boolean,
    onClearSearch: () -> Unit,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val titleRes = when {
        hasSearchQuery -> R.string.meals_empty_search_title
        filter == MealsFilter.FAVORITES -> R.string.meals_empty_favorites_title
        else -> R.string.meals_empty_named_title
    }
    val subtitleRes = when {
        hasSearchQuery -> R.string.meals_empty_search_subtitle
        filter == MealsFilter.FAVORITES -> R.string.meals_empty_favorites_subtitle
        else -> R.string.meals_empty_named_subtitle
    }
    MorselEmptyState(
        title = stringResource(titleRes),
        body = stringResource(subtitleRes),
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_meals),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
        },
        primaryActionLabel = stringResource(
            if (hasSearchQuery) R.string.meals_action_clear_search else R.string.action_show_all
        ),
        onPrimaryAction = if (hasSearchQuery) onClearSearch else onShowAll,
        modifier = modifier
    )
}
