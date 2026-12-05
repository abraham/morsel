package fyi.morsel

import coil3.ImageLoader
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.GoalAiParser
import fyi.morsel.data.ai.InMemoryAiPreferencesStore
import fyi.morsel.data.ai.MealBalanceAiParser
import fyi.morsel.data.ai.MealPlanAiParser
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.ai.ShoppingListAiOrganizer
import fyi.morsel.data.ai.UnsupportedReason
import fyi.morsel.data.autocomplete.AutocompletePreferencesStore
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.InMemoryAutocompletePreferencesStore
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.location.DeviceLocationProvider
import fyi.morsel.data.location.InMemoryLocationPreferencesStore
import fyi.morsel.data.location.LocationPreferencesStore
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.onboarding.InMemoryOnboardingPreferencesStore
import fyi.morsel.data.onboarding.OnboardingGateResolver
import fyi.morsel.data.onboarding.OnboardingPreferencesStore
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.data.signals.InMemorySignalsPreferencesStore
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.data.signals.SignalsPreferencesStore
import fyi.morsel.data.sync.InMemorySyncPreferencesStore
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPreferencesStore
import fyi.morsel.data.sync.SyncScheduler
import fyi.morsel.data.sync.SyncStorage
import fyi.morsel.data.sync.SyncWebDavCredentials
import fyi.morsel.data.sync.WebDavOAuthClient
import fyi.morsel.data.sync.WebDavOAuthSessionBus
import java.time.Clock
import kotlinx.coroutines.CoroutineScope

private object UnsupportedNpuCapabilityDetector : NpuCapabilityDetector {
    override suspend fun detect(): NpuCapability =
        NpuCapability.Unsupported(socModel = null, reason = UnsupportedReason.UNSUPPORTED_SOC)
}

/**
 * Grouped app-level dependencies passed into [MorselApp] and its route destinations.
 * Defaults keep test setups minimal while production passes [AppContainer.toDependencies].
 */
data class AppDependencies(
    val entryRepository: EntryRepository,
    val entryDraftRepository: EntryDraftRepository? = null,
    val savedPlaceRepository: SavedPlaceRepository? = null,
    val savedMealRepository: SavedMealRepository? = null,
    val plannedEntryRepository: PlannedEntryRepository? = null,
    val signalEventRepository: SignalEventRepository? = null,
    val shoppingListRepository: ShoppingListRepository? = null,
    val goalRepository: GoalRepository? = null,
    val foodAutocompleteRepository: FoodAutocompleteRepository? = null,
    val autocompletePreferencesStore: AutocompletePreferencesStore = InMemoryAutocompletePreferencesStore(),
    val mealBalanceEngine: MealBalanceEngine? = null,
    val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    val onboardingPreferencesStore: OnboardingPreferencesStore = InMemoryOnboardingPreferencesStore(),
    val onboardingGateResolver: OnboardingGateResolver? = null,
    val signalsPreferencesStore: SignalsPreferencesStore = InMemorySignalsPreferencesStore(),
    val signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
    val photoStore: PhotoStore? = null,
    val hasCamera: Boolean = true,
    val imageLoader: ImageLoader? = null,
    // Null hides place search (e.g. in tests); offline-only mode is enforced by the client itself.
    val geocodingClient: OsmGeocodingClient? = null,
    val deviceLocationProvider: DeviceLocationProvider? = null,
    val locationPreferencesStore: LocationPreferencesStore = InMemoryLocationPreferencesStore(),
    val mealReminderStore: MealReminderStore = InMemoryMealReminderStore(),
    val mealReminderScheduler: MealReminderScheduler? = null,
    val npuCapabilityDetector: NpuCapabilityDetector = UnsupportedNpuCapabilityDetector,
    val aiPreferencesStore: AiPreferencesStore = InMemoryAiPreferencesStore(),
    val gemmaModelDownloader: GemmaModelDownloader? = null,
    val photoAnalyzer: PhotoAnalyzer? = null,
    val mealPlanAiParser: MealPlanAiParser? = null,
    val shoppingListAiOrganizer: ShoppingListAiOrganizer? = null,
    val goalAiParser: GoalAiParser? = null,
    val mealBalanceAiParser: MealBalanceAiParser? = null,
    val aiDownloadScope: CoroutineScope? = null,
    // Enabled in all builds via AppContainer.toDependencies(); defaults to false for minimal non-sync tests.
    val showDeviceSync: Boolean = false,
    val syncPreferencesStore: SyncPreferencesStore = InMemorySyncPreferencesStore(),
    val syncKeyManager: SyncKeyManager? = null,
    val syncEngine: SyncEngine? = null,
    val syncScheduler: SyncScheduler? = null,
    val syncPeerDao: SyncPeerDao? = null,
    val syncLocalStateDao: SyncLocalStateDao? = null,
    val syncBlobQueueDao: SyncBlobQueueDao? = null,
    val syncStorageFactory: ((SyncWebDavCredentials) -> SyncStorage)? = null,
    val webDavOAuthClient: WebDavOAuthClient? = null,
    val webDavOAuthSessionBus: WebDavOAuthSessionBus? = null,
    val webDavOAuthRedirectUri: String = "fyi.morsel://oauth/callback",
    val deviceDisplayName: String = "Android",
    val clock: Clock = Clock.systemUTC()
)
