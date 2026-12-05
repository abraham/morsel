package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.PersonalPhraseOverride
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MealBalanceSettingsUiState(
    val isLoading: Boolean = false,
    val loadError: Boolean = false,
    val mealBalanceHighlightsEnabled: Boolean = true,
    val personalPlateRules: List<PersonalPhraseOverride> = emptyList()
)

class MealBalanceSettingsViewModel(
    private val mealBalancePreferencesStore: MealBalancePreferencesStore,
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null
) : ViewModel() {
    private val prefsLoaded = MutableStateFlow(false)
    private val retryTrigger = MutableStateFlow(0L)

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<MealBalanceSettingsUiState> = retryTrigger.flatMapLatest {
        combine(
            mealBalancePreferencesStore.preferences,
            mealBalanceOverrideRepository?.observeOverrides()?.map { it.phraseOverrides } ?: flowOf(emptyList()),
            prefsLoaded
        ) { prefs, rules, loaded ->
            MealBalanceSettingsUiState(
                isLoading = !loaded,
                loadError = false,
                mealBalanceHighlightsEnabled = prefs.highlightsEnabled,
                personalPlateRules = rules
            )
        }.catch { e ->
            if (e is CancellationException) throw e
            emit(MealBalanceSettingsUiState(isLoading = false, loadError = true))
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = MealBalanceSettingsUiState(
            isLoading = true,
            mealBalanceHighlightsEnabled = mealBalancePreferencesStore.preferences.value.highlightsEnabled
        )
    )

    init {
        loadPreferences()
    }

    fun onRetryLoad() {
        prefsLoaded.value = false
        retryTrigger.update { it + 1L }
        loadPreferences()
    }

    private fun loadPreferences() {
        viewModelScope.launch {
            try {
                mealBalancePreferencesStore.getPreferences()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep defaults usable if preference read fails.
            } finally {
                prefsLoaded.value = true
            }
        }
    }

    fun onMealBalanceHighlightsChanged(enabled: Boolean) {
        viewModelScope.launch {
            try {
                mealBalancePreferencesStore.setHighlightsEnabled(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort preference write.
            }
        }
    }

    fun onDeletePersonalPlateRule(rule: PersonalPhraseOverride) {
        val repo = mealBalanceOverrideRepository ?: return
        viewModelScope.launch {
            try {
                repo.deletePhraseOverride(rule.normalizedPhrase)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort rule removal.
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            mealBalancePreferencesStore: MealBalancePreferencesStore,
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                MealBalanceSettingsViewModel(
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository
                )
            }
        }
    }
}
