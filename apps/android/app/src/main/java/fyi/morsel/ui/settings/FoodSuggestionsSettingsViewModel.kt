package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.autocomplete.AutocompletePreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class FoodSuggestionsSettingsUiState(
    val isLoading: Boolean = false,
    val bundledFoodSuggestionsEnabled: Boolean = true
)

class FoodSuggestionsSettingsViewModel(private val autocompletePreferencesStore: AutocompletePreferencesStore) :
    ViewModel() {
    private val prefsLoaded = MutableStateFlow(false)

    val uiState: StateFlow<FoodSuggestionsSettingsUiState> = combine(
        autocompletePreferencesStore.preferences,
        prefsLoaded
    ) { prefs, loaded ->
        FoodSuggestionsSettingsUiState(
            isLoading = !loaded,
            bundledFoodSuggestionsEnabled = prefs.bundledCatalogEnabled
        )
    }
        .catch { e ->
            if (e is CancellationException) throw e
            emit(FoodSuggestionsSettingsUiState(isLoading = false))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = FoodSuggestionsSettingsUiState(
                isLoading = true,
                bundledFoodSuggestionsEnabled = autocompletePreferencesStore.preferences.value.bundledCatalogEnabled
            )
        )

    init {
        viewModelScope.launch {
            try {
                autocompletePreferencesStore.getPreferences()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep default toggle usable if preference read fails.
            } finally {
                prefsLoaded.value = true
            }
        }
    }

    fun onBundledFoodSuggestionsChanged(enabled: Boolean) {
        viewModelScope.launch {
            try {
                autocompletePreferencesStore.setBundledCatalogEnabled(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort preference write.
            }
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
