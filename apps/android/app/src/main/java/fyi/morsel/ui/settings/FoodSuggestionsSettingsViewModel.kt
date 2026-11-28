package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.autocomplete.AutocompletePreferencesStore
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class FoodSuggestionsSettingsUiState(val bundledFoodSuggestionsEnabled: Boolean = true)

class FoodSuggestionsSettingsViewModel(private val autocompletePreferencesStore: AutocompletePreferencesStore) :
    ViewModel() {
    val uiState: StateFlow<FoodSuggestionsSettingsUiState> = autocompletePreferencesStore.preferences
        .map { prefs ->
            FoodSuggestionsSettingsUiState(
                bundledFoodSuggestionsEnabled = prefs.bundledCatalogEnabled
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = FoodSuggestionsSettingsUiState(
                bundledFoodSuggestionsEnabled = autocompletePreferencesStore.preferences.value.bundledCatalogEnabled
            )
        )

    init {
        viewModelScope.launch {
            autocompletePreferencesStore.getPreferences()
        }
    }

    fun onBundledFoodSuggestionsChanged(enabled: Boolean) {
        viewModelScope.launch {
            autocompletePreferencesStore.setBundledCatalogEnabled(enabled)
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(autocompletePreferencesStore: AutocompletePreferencesStore): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    FoodSuggestionsSettingsViewModel(
                        autocompletePreferencesStore = autocompletePreferencesStore
                    )
                }
            }
    }
}
