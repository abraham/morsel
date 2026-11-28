package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.PersonalPhraseOverride
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MealBalanceSettingsUiState(
    val mealBalanceHighlightsEnabled: Boolean = true,
    val personalPlateRules: List<PersonalPhraseOverride> = emptyList()
)

class MealBalanceSettingsViewModel(
    private val mealBalancePreferencesStore: MealBalancePreferencesStore,
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null
) : ViewModel() {
    val uiState: StateFlow<MealBalanceSettingsUiState> = combine(
        mealBalancePreferencesStore.preferences,
        mealBalanceOverrideRepository?.observeOverrides()?.map { it.phraseOverrides } ?: flowOf(emptyList())
    ) { prefs, rules ->
        MealBalanceSettingsUiState(
            mealBalanceHighlightsEnabled = prefs.highlightsEnabled,
            personalPlateRules = rules
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = MealBalanceSettingsUiState(
            mealBalanceHighlightsEnabled = mealBalancePreferencesStore.preferences.value.highlightsEnabled
        )
    )

    init {
        viewModelScope.launch {
            mealBalancePreferencesStore.getPreferences()
        }
    }

    fun onMealBalanceHighlightsChanged(enabled: Boolean) {
        viewModelScope.launch {
            mealBalancePreferencesStore.setHighlightsEnabled(enabled)
        }
    }

    fun onDeletePersonalPlateRule(rule: PersonalPhraseOverride) {
        val repo = mealBalanceOverrideRepository ?: return
        viewModelScope.launch {
            repo.deletePhraseOverride(rule.normalizedPhrase)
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
