package fyi.morsel.ui.shopping

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.ai.ShoppingListAiOrganizer
import fyi.morsel.data.ai.ShoppingListAiResult
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteRequest
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.shopping.OrganizedShoppingList
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingListItem
import fyi.morsel.data.shopping.ShoppingListMetadata
import fyi.morsel.data.shopping.ShoppingListOrganizer
import fyi.morsel.data.shopping.ShoppingListOrganizerMode
import fyi.morsel.data.shopping.ShoppingListRepository
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ShoppingTimeContext(val zoneId: ZoneId, val revision: Long)

private data class ShoppingTransientState(
    val isGenerating: Boolean = false,
    val isOrganizingWithAi: Boolean = false,
    val aiAvailable: Boolean = false,
    val aiError: Boolean = false,
    val actionError: Boolean = false,
    val checkedSectionExpanded: Boolean = true,
    val pendingUndo: ShoppingListUndo? = null,
    val autocompleteSuggestions: List<FoodAutocompleteSuggestion> = emptyList()
)

data class ShoppingListCategorySection(val category: ShoppingCategory, val items: List<ShoppingListItem>)

sealed interface ShoppingListUndo {
    val eventId: Long

    data class SingleItem(override val eventId: Long, val item: ShoppingListItem) : ShoppingListUndo

    data class ClearedChecked(override val eventId: Long, val items: List<ShoppingListItem>) : ShoppingListUndo
}

/**
 * In-memory Shopping List UI state. Never written to `SavedStateHandle` or `SharedPreferences`.
 */
data class ShoppingListUiState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val metadata: ShoppingListMetadata? = null,
    val uncheckedSections: List<ShoppingListCategorySection> = emptyList(),
    val checkedItems: List<ShoppingListItem> = emptyList(),
    val checkedSectionExpanded: Boolean = true,
    val upcomingPlannedMealCount: Int = 0,
    val hasPlansDrifted: Boolean = false,
    val isGenerating: Boolean = false,
    val isOrganizingWithAi: Boolean = false,
    val canOrganizeWithAi: Boolean = false,
    val aiError: Boolean = false,
    val actionError: Boolean = false,
    val pendingUndo: ShoppingListUndo? = null,
    val autocompleteSuggestions: List<FoodAutocompleteSuggestion> = emptyList()
) {
    val uncheckedCount: Int
        get() = uncheckedSections.sumOf { it.items.size }

    val checkedCount: Int
        get() = checkedItems.size

    val totalCount: Int
        get() = uncheckedCount + checkedCount

    val isEmpty: Boolean
        get() = totalCount == 0

    val allItemsChecked: Boolean
        get() = totalCount > 0 && uncheckedCount == 0
}

class ShoppingListViewModel(
    private val shoppingListRepository: ShoppingListRepository,
    private val plannedEntryRepository: PlannedEntryRepository?,
    private val shoppingListAiOrganizer: ShoppingListAiOrganizer? = null,
    private val foodAutocompleteRepository: FoodAutocompleteRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
    initialZoneId: ZoneId = ZoneId.systemDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val timeContext = MutableStateFlow(ShoppingTimeContext(zoneId = initialZoneId, revision = 0L))
    private val transientState = MutableStateFlow(ShoppingTransientState())
    private val retryTrigger = MutableStateFlow(0L)
    private val manualQueryFlow = MutableStateFlow("")
    private val manualInputFocused = MutableStateFlow(false)
    private val suppressedManualQuery = MutableStateFlow<String?>(null)

    private var latestUpcomingPlans: List<PlannedEntry> = emptyList()
    private var latestToday: LocalDate = clock.instant().atZone(initialZoneId).toLocalDate()
    private var suppressAutoGenerate = false
    private var autoGenerateAttempted = false
    private var nextUndoEventId = 0L
    private var aiJob: Job? = null
    private var regenerateJob: Job? = null
    private var autoGenerateObserverJob: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val upcomingPlansFlow = timeContext.flatMapLatest { time ->
        val today = clock.instant().atZone(time.zoneId).toLocalDate()
        plannedEntryRepository?.observeUpcomingPlannedEntries(today) ?: flowOf(emptyList())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<ShoppingListUiState> = retryTrigger.flatMapLatest {
        combine(
            shoppingListRepository.observeShoppingList(),
            upcomingPlansFlow,
            transientState
        ) { snapshot, upcomingPlans, transient ->
            val currentFingerprint = ShoppingListOrganizer.computeSourceFingerprint(upcomingPlans)
            val hasPlansDrifted = !snapshot.isEmpty &&
                snapshot.metadata?.sourcePlanFingerprint != currentFingerprint &&
                (currentFingerprint != null || snapshot.items.any { !it.isManual })

            val uncheckedByCategory = snapshot.items
                .filter { !it.isChecked }
                .groupBy { it.category }
            val uncheckedSections = ShoppingCategory.entries.mapNotNull { category ->
                val categoryItems = uncheckedByCategory[category] ?: return@mapNotNull null
                ShoppingListCategorySection(category = category, items = categoryItems)
            }
            val checkedItems = snapshot.items.filter { it.isChecked }

            ShoppingListUiState(
                isLoading = false,
                loadError = false,
                metadata = snapshot.metadata,
                uncheckedSections = uncheckedSections,
                checkedItems = checkedItems,
                checkedSectionExpanded = transient.checkedSectionExpanded,
                upcomingPlannedMealCount = upcomingPlans.size,
                hasPlansDrifted = hasPlansDrifted,
                isGenerating = transient.isGenerating,
                isOrganizingWithAi = transient.isOrganizingWithAi,
                canOrganizeWithAi = transient.aiAvailable && upcomingPlans.isNotEmpty(),
                aiError = transient.aiError,
                actionError = transient.actionError,
                pendingUndo = transient.pendingUndo,
                autocompleteSuggestions = transient.autocompleteSuggestions
            )
        }
            .flowOn(computationDispatcher)
            .catch { e ->
                if (e is CancellationException) throw e
                emit(ShoppingListUiState(isLoading = false, loadError = true))
            }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = ShoppingListUiState(isLoading = true)
    )

    init {
        val aiOrganizer = shoppingListAiOrganizer
        if (aiOrganizer != null) {
            viewModelScope.launch {
                val available = try {
                    aiOrganizer.isAvailable()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                transientState.update { it.copy(aiAvailable = available) }
            }
        }
        observeAutoGeneration()
        observeManualAutocomplete()
    }

    fun retryLoad() {
        retryTrigger.update { it + 1L }
        observeAutoGeneration()
    }

    private fun observeAutoGeneration() {
        autoGenerateObserverJob?.cancel()
        autoGenerateObserverJob = viewModelScope.launch {
            combine(
                shoppingListRepository.observeShoppingList(),
                upcomingPlansFlow,
                timeContext
            ) { snapshot, upcomingPlans, time ->
                Triple(snapshot, upcomingPlans, clock.instant().atZone(time.zoneId).toLocalDate())
            }
                .catch { e ->
                    if (e is CancellationException) throw e
                }
                .collect { (snapshot, upcomingPlans, today) ->
                    latestToday = today
                    latestUpcomingPlans = upcomingPlans
                    if (snapshot.isEmpty &&
                        snapshot.metadata == null &&
                        upcomingPlans.isNotEmpty() &&
                        !suppressAutoGenerate &&
                        !autoGenerateAttempted &&
                        !transientState.value.isGenerating
                    ) {
                        autoGenerateAttempted = true
                        triggerDeterministicRegeneration(upcomingPlans, today)
                    }
                }
        }
    }

    private fun observeManualAutocomplete() {
        val repo = foodAutocompleteRepository ?: return
        viewModelScope.launch {
            val requestFlow = combine(
                manualQueryFlow,
                manualInputFocused,
                suppressedManualQuery
            ) { query, focused, suppressed ->
                val trimmed = query.trim()
                if (!focused || trimmed.length < 2 || (suppressed != null && suppressed == query)) {
                    null
                } else {
                    FoodAutocompleteRequest(
                        query = query,
                        context = FoodAutocompleteQueryContext(
                            itemType = null,
                            slot = null,
                            surface = FoodAutocompleteSurface.SHOPPING_LIST,
                            limit = FoodAutocompleteQueryContext.DEFAULT_LIMIT
                        )
                    )
                }
            }
            repo.observeSuggestionsFor(requestFlow)
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(emptyList())
                }
                .collect { suggestions ->
                    transientState.update { it.copy(autocompleteSuggestions = suggestions) }
                }
        }
    }

    fun onManualInputFocusChanged(focused: Boolean) {
        manualInputFocused.value = focused
    }

    fun onManualInputQueryChange(query: String) {
        if (suppressedManualQuery.value != query) {
            suppressedManualQuery.value = null
        }
        manualInputFocused.value = true
        manualQueryFlow.value = query
    }

    fun onManualAutocompleteSelected(insertText: String) {
        suppressedManualQuery.value = insertText
        manualQueryFlow.value = insertText
        transientState.update { it.copy(autocompleteSuggestions = emptyList()) }
    }

    /** Rebuilds and merges the list deterministically from current upcoming planned meals. */
    fun regenerateFromPlans() {
        suppressAutoGenerate = false
        aiJob?.cancel()
        aiJob = null
        transientState.update { it.copy(isOrganizingWithAi = false, aiError = false) }
        triggerDeterministicRegeneration(latestUpcomingPlans, latestToday)
    }

    /** Organizes current upcoming planned meals locally via on-device Gemma, preserving checkmarks & manual items. */
    fun organizeWithAi() {
        val aiOrganizer = shoppingListAiOrganizer ?: return
        val plans = latestUpcomingPlans
        if (plans.isEmpty() || !transientState.value.aiAvailable) return

        suppressAutoGenerate = false
        regenerateJob?.cancel()
        aiJob?.cancel()
        transientState.update { it.copy(isOrganizingWithAi = true, isGenerating = false, aiError = false) }

        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val today = latestToday
                val upcoming = withContext(computationDispatcher) {
                    ShoppingListOrganizer.filterUpcomingPlans(plans, today)
                }
                if (upcoming.isEmpty()) {
                    return@launch
                }

                when (val result = aiOrganizer.organize(upcoming)) {
                    is ShoppingListAiResult.Success -> {
                        val organized = withContext(computationDispatcher) {
                            val sortedDates = upcoming.map { it.plannedDate }.sorted()
                            OrganizedShoppingList(
                                items = result.items,
                                sourcePlanFingerprint = ShoppingListOrganizer.computeSourceFingerprint(upcoming),
                                sourceMealCount = upcoming.size,
                                sourceStartDate = sortedDates.firstOrNull(),
                                sourceEndDate = sortedDates.lastOrNull(),
                                organizerMode = ShoppingListOrganizerMode.GEMMA_AI
                            )
                        }
                        shoppingListRepository.replaceFromOrganizedList(organized)
                        transientState.update { it.copy(aiError = false) }
                    }

                    ShoppingListAiResult.Unavailable,
                    ShoppingListAiResult.Failed -> {
                        // Non-destructive fallback: existing list and checkmarks remain completely intact.
                        transientState.update { it.copy(aiError = true) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(aiError = true) }
            } finally {
                if (aiJob === job) {
                    aiJob = null
                    transientState.update { it.copy(isOrganizingWithAi = false) }
                }
            }
        }
        aiJob = job
    }

    fun cancelAiOrganization() {
        aiJob?.cancel()
        aiJob = null
        transientState.update { it.copy(isOrganizingWithAi = false) }
    }

    fun dismissAiError() {
        transientState.update { it.copy(aiError = false) }
    }

    fun dismissActionError() {
        transientState.update { it.copy(actionError = false) }
    }

    fun toggleItemChecked(itemId: Long, isChecked: Boolean) {
        viewModelScope.launch {
            try {
                shoppingListRepository.setItemChecked(itemId, isChecked)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun addManualItem(rawName: String): Boolean {
        if (ShoppingListOrganizer.normalizeName(rawName).isEmpty()) return false
        suppressAutoGenerate = true
        suppressedManualQuery.value = null
        manualQueryFlow.value = ""
        transientState.update { it.copy(autocompleteSuggestions = emptyList(), actionError = false) }
        viewModelScope.launch {
            try {
                val catalogLookup = foodAutocompleteRepository?.getCatalogCategoryLookup() ?: { null }
                shoppingListRepository.addManualItem(rawName, catalogLookup)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
        return true
    }

    fun deleteItem(itemId: Long) {
        viewModelScope.launch {
            try {
                val deleted = shoppingListRepository.deleteItem(itemId) ?: return@launch
                suppressAutoGenerate = true
                nextUndoEventId += 1L
                transientState.update {
                    it.copy(pendingUndo = ShoppingListUndo.SingleItem(nextUndoEventId, deleted), actionError = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun clearCheckedItems() {
        viewModelScope.launch {
            try {
                val cleared = shoppingListRepository.clearCheckedItems()
                if (cleared.isEmpty()) return@launch
                suppressAutoGenerate = true
                nextUndoEventId += 1L
                transientState.update {
                    it.copy(
                        pendingUndo = ShoppingListUndo.ClearedChecked(nextUndoEventId, cleared),
                        actionError = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun undo() {
        val current = transientState.value.pendingUndo ?: return
        transientState.update { it.copy(pendingUndo = null) }
        viewModelScope.launch {
            try {
                when (current) {
                    is ShoppingListUndo.SingleItem -> shoppingListRepository.restoreItem(current.item)
                    is ShoppingListUndo.ClearedChecked -> shoppingListRepository.restoreItems(current.items)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun dismissUndo(eventId: Long) {
        transientState.update { state ->
            if (state.pendingUndo?.eventId == eventId) state.copy(pendingUndo = null) else state
        }
    }

    fun clearAll() {
        suppressAutoGenerate = true
        aiJob?.cancel()
        aiJob = null
        regenerateJob?.cancel()
        regenerateJob = null
        transientState.update {
            it.copy(
                isGenerating = false,
                isOrganizingWithAi = false,
                aiError = false,
                actionError = false,
                pendingUndo = null
            )
        }
        viewModelScope.launch {
            try {
                shoppingListRepository.clearAll()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun toggleCheckedSectionExpanded() {
        transientState.update { it.copy(checkedSectionExpanded = !it.checkedSectionExpanded) }
    }

    fun onTimeChanged(zoneId: ZoneId) {
        timeContext.update { ShoppingTimeContext(zoneId = zoneId, revision = it.revision + 1L) }
    }

    private fun triggerDeterministicRegeneration(plans: List<PlannedEntry>, today: LocalDate) {
        regenerateJob?.cancel()
        transientState.update { it.copy(isGenerating = true, actionError = false) }
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val catalogLookup = foodAutocompleteRepository?.getCatalogCategoryLookup() ?: { null }
                val organized = withContext(computationDispatcher) {
                    ShoppingListOrganizer.organize(plans, today, catalogLookup)
                }
                shoppingListRepository.replaceFromOrganizedList(organized)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            } finally {
                if (regenerateJob === job) {
                    regenerateJob = null
                    transientState.update { it.copy(isGenerating = false) }
                }
            }
        }
        regenerateJob = job
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            shoppingListRepository: ShoppingListRepository,
            plannedEntryRepository: PlannedEntryRepository?,
            shoppingListAiOrganizer: ShoppingListAiOrganizer? = null,
            foodAutocompleteRepository: FoodAutocompleteRepository? = null,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                ShoppingListViewModel(
                    shoppingListRepository = shoppingListRepository,
                    plannedEntryRepository = plannedEntryRepository,
                    shoppingListAiOrganizer = shoppingListAiOrganizer,
                    foodAutocompleteRepository = foodAutocompleteRepository,
                    clock = clock,
                    initialZoneId = zoneId
                )
            }
        }
    }
}
