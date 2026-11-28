package fyi.morsel.ui.cucumber

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.InMemoryAutocompletePreferencesStore
import fyi.morsel.data.autocomplete.RoomPersonalFoodHistorySource
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.onboarding.InMemoryOnboardingPreferencesStore
import fyi.morsel.data.onboarding.OnboardingGateResolver
import fyi.morsel.data.onboarding.OnboardingGateState
import fyi.morsel.data.parser.FoodCatalogRegistry
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.data.signals.InMemorySignalsPreferencesStore
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.ui.theme.MorselTheme
import io.cucumber.java.After
import io.cucumber.java.Before
import io.cucumber.junit.WithJunitRule
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/**
 * Shared Cucumber scenario harness owning the Compose test rule and isolated per-scenario
 * in-memory database, repositories, and preferences.
 */
@WithJunitRule
class CucumberComposeHarness {
    @get:Rule
    val composeRule = createComposeRule()

    val clock: Clock = Clock.fixed(Instant.parse("2026-11-28T12:00:00Z"), ZoneOffset.UTC)
    val zoneId: ZoneOffset = ZoneOffset.UTC

    private lateinit var database: MorselDatabase
    lateinit var entryRepository: EntryRepository
        private set
    lateinit var savedMealRepository: SavedMealRepository
        private set
    lateinit var plannedEntryRepository: PlannedEntryRepository
        private set
    lateinit var shoppingListRepository: ShoppingListRepository
        private set
    lateinit var goalRepository: GoalRepository
        private set
    lateinit var onboardingPreferencesStore: InMemoryOnboardingPreferencesStore
        private set
    lateinit var mealReminderStore: InMemoryMealReminderStore
        private set
    lateinit var dependencies: AppDependencies
        private set

    private var isMounted = false
    private var appSessionKey by mutableIntStateOf(0)
    private var showOnboardingForSession by mutableStateOf(false)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MorselDatabase::class.java
        ).build()
        val txRunner = RoomTransactionRunner(database)

        entryRepository = EntryRepository(
            entryDao = database.entryDao(),
            transactionRunner = txRunner,
            clock = clock,
            entryDraftDao = database.entryDraftDao(),
            plannedEntryDao = database.plannedEntryDao()
        )
        val draftRepository = EntryDraftRepository(
            entryDraftDao = database.entryDraftDao(),
            transactionRunner = txRunner,
            clock = clock
        )
        val savedPlaceRepository = SavedPlaceRepository(
            savedPlaceDao = database.savedPlaceDao(),
            transactionRunner = txRunner,
            clock = clock
        )
        savedMealRepository = SavedMealRepository(
            savedMealDao = database.savedMealDao(),
            foodHistoryDao = database.foodHistoryDao(),
            transactionRunner = txRunner,
            clock = clock
        )
        plannedEntryRepository = PlannedEntryRepository(
            plannedEntryDao = database.plannedEntryDao(),
            entryRepository = entryRepository,
            transactionRunner = txRunner,
            clock = clock
        )
        shoppingListRepository = ShoppingListRepository(
            shoppingListDao = database.shoppingListDao(),
            transactionRunner = txRunner,
            clock = clock
        )
        goalRepository = GoalRepository(
            goalDao = database.goalDao(),
            transactionRunner = txRunner,
            clock = clock
        )
        val signalEventRepository = SignalEventRepository(
            signalEventDao = database.signalEventDao(),
            transactionRunner = txRunner,
            clock = clock
        )
        val mealBalanceOverrideRepository = MealBalanceOverrideRepository(
            mealBalanceDao = database.mealBalanceDao(),
            transactionRunner = txRunner,
            clock = clock
        )

        val catalogRegistry = FoodCatalogRegistry(catalogSource = null)
        val autocompletePrefs = InMemoryAutocompletePreferencesStore()
        val foodAutocompleteRepository = FoodAutocompleteRepository(
            personalHistorySource = RoomPersonalFoodHistorySource(foodHistoryDao = database.foodHistoryDao()),
            catalogRegistry = catalogRegistry,
            preferencesStore = autocompletePrefs,
            clock = clock,
            savedMealsProvider = { savedMealRepository.observeSavedMeals() }
        )
        val mealBalanceEngine = MealBalanceEngine(catalogRegistry = catalogRegistry)
        onboardingPreferencesStore = InMemoryOnboardingPreferencesStore()
        mealReminderStore = InMemoryMealReminderStore()

        dependencies = AppDependencies(
            entryRepository = entryRepository,
            entryDraftRepository = draftRepository,
            savedPlaceRepository = savedPlaceRepository,
            savedMealRepository = savedMealRepository,
            plannedEntryRepository = plannedEntryRepository,
            signalEventRepository = signalEventRepository,
            shoppingListRepository = shoppingListRepository,
            goalRepository = goalRepository,
            foodAutocompleteRepository = foodAutocompleteRepository,
            autocompletePreferencesStore = autocompletePrefs,
            mealBalanceEngine = mealBalanceEngine,
            mealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
            mealBalanceOverrideRepository = mealBalanceOverrideRepository,
            onboardingPreferencesStore = onboardingPreferencesStore,
            onboardingGateResolver = createFreshGateResolver(),
            signalsPreferencesStore = InMemorySignalsPreferencesStore(),
            photoStore = null,
            hasCamera = false,
            geocodingClient = null,
            mealReminderStore = mealReminderStore,
            clock = clock
        )
        isMounted = false
        appSessionKey = 0
        showOnboardingForSession = false
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) {
            database.close()
        }
    }

    /**
     * Resolves onboarding eligibility with a fresh [OnboardingGateResolver] (simulating a cold app
     * launch) and mounts or remounts [MorselApp].
     */
    fun launchApp() {
        val gateResolver = createFreshGateResolver()
        val gateState = runBlocking { gateResolver.resolve() }
        dependencies = dependencies.copy(onboardingGateResolver = gateResolver)
        showOnboardingForSession = gateState == OnboardingGateState.SHOW_ONBOARDING

        if (!isMounted) {
            isMounted = true
            composeRule.setContent {
                key(appSessionKey) {
                    MorselTheme(dynamicColor = false) {
                        MorselApp(
                            dependencies = dependencies,
                            showOnboarding = showOnboardingForSession,
                            fixedZoneId = zoneId
                        )
                    }
                }
            }
        } else {
            composeRule.runOnUiThread {
                appSessionKey += 1
            }
        }
        composeRule.waitForIdle()
    }

    private fun createFreshGateResolver(): OnboardingGateResolver = OnboardingGateResolver(
        preferencesStore = onboardingPreferencesStore,
        hasExistingUserData = {
            entryRepository.hasAnyEntries() ||
                plannedEntryRepository.hasAnyPlannedEntries() ||
                goalRepository.hasAnyGoals() ||
                mealReminderStore.getSchedule().enabledCount > 0
        },
        clock = clock
    )
}
