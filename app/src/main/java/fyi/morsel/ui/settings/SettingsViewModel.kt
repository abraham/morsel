package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.ai.AiModelCatalog
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.GemmaModelArtifact
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.ModelDownloadState
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.autocomplete.AutocompletePreferencesStore
import fyi.morsel.data.autocomplete.InMemoryAutocompletePreferencesStore
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.PersonalPhraseOverride
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.location.InMemoryLocationPreferencesStore
import fyi.morsel.data.location.LocationPreferencesStore
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.signals.InMemorySignalsPreferencesStore
import fyi.morsel.data.signals.SignalsPreferencesStore
import fyi.morsel.data.sync.InMemorySyncPreferencesStore
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncEngineStatus
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.data.sync.SyncPreferences
import fyi.morsel.data.sync.SyncPreferencesStore
import java.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val enabledReminderCount: Int = 0,
    val notificationsBlocked: Boolean = false,
    val aiStatus: SettingsAiStatus = SettingsAiStatus.Checking,
    val signalsActionCollectionEnabled: Boolean = true,
    val activeGoalCount: Int = 0,
    val bundledFoodSuggestionsEnabled: Boolean = true,
    val mealBalanceHighlightsEnabled: Boolean = true,
    val personalPlateRules: List<PersonalPhraseOverride> = emptyList(),
    val savedPlaceCount: Int = 0,
    val locationsOfflineOnly: Boolean = false,
    val syncStatus: SettingsSyncStatus = SettingsSyncStatus.Disabled
)

class SettingsViewModel(
    private val mealReminderStore: MealReminderStore,
    private val aiPreferencesStore: AiPreferencesStore,
    private val npuCapabilityDetector: NpuCapabilityDetector,
    private val downloader: GemmaModelDownloader?,
    initialNotificationsAllowed: Boolean,
    private val signalsPreferencesStore: SignalsPreferencesStore = InMemorySignalsPreferencesStore(),
    private val goalRepository: GoalRepository? = null,
    private val autocompletePreferencesStore: AutocompletePreferencesStore = InMemoryAutocompletePreferencesStore(),
    private val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val savedPlaceRepository: SavedPlaceRepository? = null,
    private val locationPreferencesStore: LocationPreferencesStore = InMemoryLocationPreferencesStore(),
    private val syncPreferencesStore: SyncPreferencesStore = InMemorySyncPreferencesStore(),
    private val syncEngine: SyncEngine? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val artifactResolver: (NpuCapability.Supported) -> GemmaModelArtifact? = AiModelCatalog::findForCapability
) : ViewModel() {
    private val notificationsAllowed = MutableStateFlow(initialNotificationsAllowed)
    private val npuCapability = MutableStateFlow<NpuCapability?>(null)
    private val fallbackDownloadState = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle)
    private val fallbackSyncEngineStatus = MutableStateFlow<SyncEngineStatus>(SyncEngineStatus.Idle)

    val uiState: StateFlow<SettingsUiState> = combine(
        combine(
            mealReminderStore.schedule,
            notificationsAllowed,
            aiPreferencesStore.preferences
        ) { schedule, allowed, aiPrefs -> Triple(schedule, allowed, aiPrefs) },
        downloader?.state ?: fallbackDownloadState,
        npuCapability,
        combine(
            signalsPreferencesStore.preferences,
            autocompletePreferencesStore.preferences,
            mealBalancePreferencesStore.preferences,
            locationPreferencesStore.settings,
            combine(
                syncPreferencesStore.preferences,
                syncEngine?.status ?: fallbackSyncEngineStatus
            ) { syncPrefs, engineStatus -> syncPrefs to engineStatus }
        ) { signalsPrefs, autocompletePrefs, balancePrefs, osmSettings, (syncPrefs, engineStatus) ->
            SettingsPrefsBundle(signalsPrefs, autocompletePrefs, balancePrefs, osmSettings, syncPrefs, engineStatus)
        },
        combine(
            goalRepository?.observeActiveGoalCount() ?: flowOf(0),
            savedPlaceRepository?.observeSavedPlaces()?.map { it.size } ?: flowOf(0),
            mealBalanceOverrideRepository?.observeOverrides()?.map { it.phraseOverrides } ?: flowOf(emptyList())
        ) { activeGoals, savedPlaces, personalRules -> Triple(activeGoals, savedPlaces, personalRules) }
    ) {
            (schedule, allowed, aiPrefs),
            downloadState,
            capability,
            prefsBundle,
            (activeGoalCount, savedPlaceCount, personalPlateRules)
        ->
        SettingsUiState(
            enabledReminderCount = schedule.enabledCount,
            notificationsBlocked = !allowed,
            aiStatus = resolveAiStatus(
                capability = capability,
                downloadState = downloadState,
                aiPreferences = aiPrefs
            ),
            signalsActionCollectionEnabled = prefsBundle.signals.actionCollectionEnabled,
            activeGoalCount = activeGoalCount,
            bundledFoodSuggestionsEnabled = prefsBundle.autocomplete.bundledCatalogEnabled,
            mealBalanceHighlightsEnabled = prefsBundle.mealBalance.highlightsEnabled,
            personalPlateRules = personalPlateRules,
            savedPlaceCount = savedPlaceCount,
            locationsOfflineOnly = prefsBundle.osm.offlineOnly,
            syncStatus = resolveSyncStatus(
                syncPreferences = prefsBundle.sync,
                engineStatus = prefsBundle.syncEngineStatus,
                nowEpochMs = clock.millis()
            )
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = SettingsUiState(
            enabledReminderCount = mealReminderStore.schedule.value.enabledCount,
            notificationsBlocked = !initialNotificationsAllowed,
            aiStatus = SettingsAiStatus.Checking,
            signalsActionCollectionEnabled = signalsPreferencesStore.preferences.value.actionCollectionEnabled,
            bundledFoodSuggestionsEnabled = autocompletePreferencesStore.preferences.value.bundledCatalogEnabled,
            mealBalanceHighlightsEnabled = mealBalancePreferencesStore.preferences.value.highlightsEnabled,
            locationsOfflineOnly = locationPreferencesStore.settings.value.offlineOnly,
            syncStatus = resolveSyncStatus(
                syncPreferences = syncPreferencesStore.preferences.value,
                engineStatus = syncEngine?.status?.value ?: SyncEngineStatus.Idle,
                nowEpochMs = clock.millis()
            )
        )
    )

    init {
        viewModelScope.launch {
            mealReminderStore.getSchedule()
            aiPreferencesStore.getPreferences()
            signalsPreferencesStore.getPreferences()
            autocompletePreferencesStore.getPreferences()
            mealBalancePreferencesStore.getPreferences()
            locationPreferencesStore.getSettings()
            syncPreferencesStore.getPreferences()
            val detected = npuCapabilityDetector.detect()
            npuCapability.value = detected
            val artifact = (detected as? NpuCapability.Supported)?.let(artifactResolver)
            if (artifact != null && downloader != null) {
                val current = downloader.state.value
                if (current !is ModelDownloadState.Downloading && current !is ModelDownloadState.Verifying) {
                    downloader.refreshInstalledState(artifact)
                }
            }
        }
    }

    fun onNotificationsAllowedChanged(allowed: Boolean) {
        notificationsAllowed.value = allowed
    }

    fun onBundledFoodSuggestionsChanged(enabled: Boolean) {
        viewModelScope.launch {
            autocompletePreferencesStore.setBundledCatalogEnabled(enabled)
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

        internal fun resolveAiStatus(
            capability: NpuCapability?,
            downloadState: ModelDownloadState,
            aiPreferences: AiPreferences
        ): SettingsAiStatus = when (capability) {
            null -> SettingsAiStatus.Checking

            is NpuCapability.Unsupported -> SettingsAiStatus.Unavailable

            is NpuCapability.Supported -> when (downloadState) {
                is ModelDownloadState.Downloading -> SettingsAiStatus.Downloading(
                    (downloadState.progress * 100f).toInt()
                )

                is ModelDownloadState.Verifying -> SettingsAiStatus.Verifying

                is ModelDownloadState.Ready -> if (aiPreferences.autoDescribePhotos) {
                    SettingsAiStatus.ReadyAuto
                } else {
                    SettingsAiStatus.ReadyManual
                }

                ModelDownloadState.Idle,
                is ModelDownloadState.Failed -> SettingsAiStatus.NotDownloaded
            }
        }

        internal fun resolveSyncStatus(
            syncPreferences: SyncPreferences,
            engineStatus: SyncEngineStatus,
            nowEpochMs: Long,
            deviceCount: Int = 1
        ): SettingsSyncStatus {
            if (!syncPreferences.enabled) return SettingsSyncStatus.Disabled
            return when (engineStatus) {
                SyncEngineStatus.Syncing -> SettingsSyncStatus.Syncing

                is SyncEngineStatus.Synced -> if (engineStatus.readOnlyMode) {
                    SettingsSyncStatus.ErrorUpdateRequired
                } else {
                    SettingsSyncStatus.Synced(
                        syncedAtEpochMs = engineStatus.syncedAtEpochMs,
                        deviceCount = deviceCount,
                        nowEpochMs = nowEpochMs
                    )
                }

                is SyncEngineStatus.Paused -> when (engineStatus.reason) {
                    SyncPauseReason.VAULT_REKEYED -> SettingsSyncStatus.ErrorRekeyed
                    SyncPauseReason.DEVICE_REMOVED -> SettingsSyncStatus.ErrorDeviceRemoved
                }

                is SyncEngineStatus.Error -> SettingsSyncStatus.ErrorConnection

                SyncEngineStatus.Idle -> SettingsSyncStatus.Synced(
                    syncedAtEpochMs = nowEpochMs,
                    deviceCount = deviceCount,
                    nowEpochMs = nowEpochMs
                )
            }
        }

        fun factory(
            mealReminderStore: MealReminderStore,
            aiPreferencesStore: AiPreferencesStore,
            npuCapabilityDetector: NpuCapabilityDetector,
            downloader: GemmaModelDownloader?,
            initialNotificationsAllowed: Boolean,
            signalsPreferencesStore: SignalsPreferencesStore = InMemorySignalsPreferencesStore(),
            goalRepository: GoalRepository? = null,
            autocompletePreferencesStore: AutocompletePreferencesStore = InMemoryAutocompletePreferencesStore(),
            mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
            savedPlaceRepository: SavedPlaceRepository? = null,
            locationPreferencesStore: LocationPreferencesStore = InMemoryLocationPreferencesStore(),
            syncPreferencesStore: SyncPreferencesStore = InMemorySyncPreferencesStore(),
            syncEngine: SyncEngine? = null,
            clock: Clock = Clock.systemUTC()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SettingsViewModel(
                    mealReminderStore = mealReminderStore,
                    aiPreferencesStore = aiPreferencesStore,
                    npuCapabilityDetector = npuCapabilityDetector,
                    downloader = downloader,
                    initialNotificationsAllowed = initialNotificationsAllowed,
                    signalsPreferencesStore = signalsPreferencesStore,
                    goalRepository = goalRepository,
                    autocompletePreferencesStore = autocompletePreferencesStore,
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    savedPlaceRepository = savedPlaceRepository,
                    locationPreferencesStore = locationPreferencesStore,
                    syncPreferencesStore = syncPreferencesStore,
                    syncEngine = syncEngine,
                    clock = clock
                )
            }
        }
    }
}

private data class SettingsPrefsBundle(
    val signals: fyi.morsel.data.signals.SignalsPreferences,
    val autocomplete: fyi.morsel.data.autocomplete.AutocompletePreferences,
    val mealBalance: fyi.morsel.data.balance.MealBalancePreferences,
    val osm: fyi.morsel.data.osm.OsmSettings,
    val sync: SyncPreferences,
    val syncEngineStatus: SyncEngineStatus
)
