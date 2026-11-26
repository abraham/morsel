package fyi.morsel.ui.signals

import android.content.Context
import android.text.format.DateFormat
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.signals.AiPrefillOutcome
import fyi.morsel.data.signals.InMemorySignalsPreferencesStore
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.data.signals.SignalsPreferences
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignalsScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MorselDatabase
    private lateinit var entryRepository: EntryRepository
    private lateinit var savedPlaceRepository: SavedPlaceRepository
    private lateinit var signalEventRepository: SignalEventRepository

    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 22)
    private val fixedNow = today.atTime(18, 0).atZone(utc).toInstant()
    private val fixedClock = Clock.fixed(fixedNow, utc)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MorselDatabase::class.java).build()
        val txRunner = RoomTransactionRunner(database)
        entryRepository = EntryRepository(database.entryDao(), txRunner, fixedClock)
        savedPlaceRepository = SavedPlaceRepository(database.savedPlaceDao(), txRunner, fixedClock)
        signalEventRepository = SignalEventRepository(
            signalEventDao = database.signalEventDao(),
            transactionRunner = txRunner,
            clock = fixedClock,
            zoneIdProvider = { utc }
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun logToSettingsToSignals_showsEmptyStateAndNavigatesBack() {
        val prefsStore = InMemorySignalsPreferencesStore()

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        savedPlaceRepository = savedPlaceRepository,
                        signalEventRepository = signalEventRepository,
                        signalsPreferencesStore = prefsStore,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.onNodeWithText("Signals").assertIsDisplayed()
        composeRule.onNodeWithText("Meal consistency, rhythm & habits").assertIsDisplayed()
        composeRule.onNodeWithText("Signals").performClick()

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Signals appear as you log").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Signals appear as you log").assertIsDisplayed()
        composeRule.onNodeWithText("7 days").assertIsDisplayed()
        composeRule.onNodeWithText("30 days").assertIsDisplayed()
        composeRule.onNodeWithText("90 days").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test
    fun populatedSixCardLayout_switchesWindowsOpensInfoSheetAndAppliesSignalSettings() {
        val prefsStore = InMemorySignalsPreferencesStore(
            SignalsPreferences(actionCollectionEnabled = true, selectedWindowDays = 30, lateNightHour = 21)
        )
        seedPopulatedHistory()

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        savedPlaceRepository = savedPlaceRepository,
                        signalEventRepository = signalEventRepository,
                        signalsPreferencesStore = prefsStore,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        // Navigate Log -> Settings -> Signals.
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.onNodeWithText("Signals").performClick()

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Meal timing consistency").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify all 6 cards render in the 30-day window.
        val listNode = composeRule.onNode(hasScrollToNodeAction())
        composeRule.onNodeWithText("Meal timing consistency").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Based on 12 meals"))
        composeRule.onNodeWithText("Based on 12 meals").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Daily eating window"))
        composeRule.onNodeWithText("Daily eating window").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Based on 4 days with 2+ food entries"))
        composeRule.onNodeWithText("Based on 4 days with 2+ food entries").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Logging rhythm"))
        composeRule.onNodeWithText("Logging rhythm").assertIsDisplayed()
        composeRule.onNodeWithText("4 of 30 days logged (13%)").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Food & drink cadence"))
        composeRule.onNodeWithText("Food & drink cadence").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Places & dining habits"))
        composeRule.onNodeWithText("Places & dining habits").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Logging habits"))
        composeRule.onNodeWithText("Logging habits").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Type suggestions: accepted 1 · dismissed 0"))
        composeRule.onNodeWithText("Edits: 1 · Deletes: 1 (undone: 1)").assertIsDisplayed()
        composeRule.onNodeWithText("Reminders: sent 1", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("On-device AI:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Unchanged: 1 · Edited: 0 · Cleared: 0 · Cancelled: 1").assertIsDisplayed()
        composeRule.onNodeWithText("Type suggestions: accepted 1 · dismissed 0").assertIsDisplayed()

        // Scroll back to top and switch window 30d -> 7d -> 90d.
        listNode.performScrollToNode(hasText("7 days"))
        composeRule.onNodeWithText("7 days").performClick()
        composeRule.waitUntil(5_000L) {
            prefsStore.preferences.value.selectedWindowDays == 7
        }
        listNode.performScrollToNode(hasText("Logging rhythm"))
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("3 of 7 days logged (43%)").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("3 of 7 days logged (43%)").assertIsDisplayed()

        listNode.performScrollToNode(hasText("90 days"))
        composeRule.onNodeWithText("90 days").performClick()
        composeRule.waitUntil(5_000L) {
            prefsStore.preferences.value.selectedWindowDays == 90
        }

        // Open card "(i)" info sheet and verify explanation & privacy note.
        listNode.performScrollToNode(hasText("Meal timing consistency"))
        composeRule.onNodeWithContentDescription("How Meal timing consistency is calculated").performClick()
        composeRule.onNodeWithText("How this is calculated").assertIsDisplayed()
        composeRule.onNodeWithText(
            "All calculations happen locally on your device. Nothing is sent off your phone."
        ).assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()

        // Open "[tune]" Signal settings sheet: toggle recording off, change late-night hour, clear actions.
        composeRule.onNodeWithContentDescription("Signal settings").performClick()
        composeRule.onNodeWithText("Record logging actions").assertIsDisplayed()
        val recordSwitch = composeRule.onNodeWithContentDescription("Record logging actions")
        recordSwitch.assertIsOn()
        recordSwitch.performClick()
        composeRule.waitUntil(5_000L) {
            !prefsStore.preferences.value.actionCollectionEnabled
        }
        recordSwitch.assertIsOff()

        val hour20Label = SignalsFormatting.formatHour(
            hour = 20,
            is24Hour = DateFormat.is24HourFormat(context),
            locale = Locale.getDefault()
        )
        composeRule.onNodeWithText(hour20Label).performClick()
        composeRule.waitUntil(5_000L) {
            prefsStore.preferences.value.lateNightHour == 20
        }

        composeRule.onNodeWithText("Clear recorded actions").performClick()
        composeRule.onNodeWithText("Clear recorded action history?").assertIsDisplayed()
        composeRule.onNodeWithText("Clear actions").performClick()
        composeRule.waitUntil(5_000L) {
            runBlocking { database.signalEventDao().countEvents() == 0 }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()

        // Action events are cleared and paused, while logged entries remain intact.
        assertFalse(prefsStore.preferences.value.actionCollectionEnabled)
        assertEquals(20, prefsStore.preferences.value.lateNightHour)
        listNode.performScrollToNode(hasText("Logging habits"))
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Action recording is paused", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Action recording is paused", substring = true).assertIsDisplayed()
        assertTrue(runBlocking { entryRepository.getAllReferencedPhotoFileNames().isEmpty() })

        // Navigating back to Settings reflects "Action recording paused".
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Action recording paused").assertIsDisplayed()
    }

    private fun seedPopulatedHistory() = runBlocking {
        val home = EntryLocation(label = "Home", source = LocationSource.SAVED_PLACE)
        val cafe = EntryLocation(label = "Blue Bottle Coffee", source = LocationSource.MANUAL)

        // 3 recent days inside 7d window + 1 older day inside 30d window (15 days ago).
        val days = listOf(today, today.minusDays(1), today.minusDays(2), today.minusDays(15))
        for (day in days) {
            entryRepository.createEntry(
                slot = EntrySlot.BREAKFAST,
                consumedAt = day.atTime(8, 15).atZone(utc).toInstant(),
                location = home,
                items = listOf(
                    NewItemInput(type = ItemType.FOOD, preparation = Preparation.HOMEMADE, description = "Oatmeal"),
                    NewItemInput(type = ItemType.DRINK, preparation = Preparation.HOMEMADE, description = "Coffee")
                )
            )
            entryRepository.createEntry(
                slot = EntrySlot.LUNCH,
                consumedAt = day.atTime(12, 30).atZone(utc).toInstant(),
                location = cafe,
                items = listOf(
                    NewItemInput(type = ItemType.FOOD, preparation = Preparation.DINING_OUT, description = "Sandwich"),
                    NewItemInput(type = ItemType.DRINK, preparation = Preparation.DINING_OUT, description = "Iced tea")
                )
            )
            entryRepository.createEntry(
                slot = EntrySlot.DINNER,
                consumedAt = day.atTime(18, 45).atZone(utc).toInstant(),
                location = home,
                items = listOf(
                    NewItemInput(type = ItemType.FOOD, preparation = Preparation.HOMEMADE, description = "Pasta")
                )
            )
        }

        // Seed action events so capture mix, reminders, and AI subsections render.
        repeat(3) { index ->
            signalEventRepository.recordEvent(
                SignalEventDraft.entrySaved(
                    primaryItemType = ItemType.FOOD,
                    entrySource = if (index ==
                        0
                    ) {
                        SignalEntrySource.NOTIFICATION_DEEP_LINK
                    } else {
                        SignalEntrySource.CAMERA_FIRST
                    },
                    slot = EntrySlot.DINNER,
                    logDelayMs = 240_000L,
                    itemCount = 1,
                    hasLocation = true,
                    occurredAt = fixedNow.minusSeconds(60L * (index + 1))
                )
            )
        }
        signalEventRepository.recordEvent(
            SignalEventDraft.entryEdited(
                primaryItemType = ItemType.FOOD,
                slot = EntrySlot.DINNER,
                itemCount = 1,
                consumedAtChanged = false,
                occurredAt = fixedNow.minusSeconds(360)
            )
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.entryDeleted(
                primaryItemType = ItemType.FOOD,
                slot = EntrySlot.DINNER,
                itemCount = 1,
                occurredAt = fixedNow.minusSeconds(350)
            )
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.entryDeleteUndone(
                primaryItemType = ItemType.FOOD,
                slot = EntrySlot.DINNER,
                itemCount = 1,
                occurredAt = fixedNow.minusSeconds(340)
            )
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.reminderFired(
                MealReminderSlot.DINNER,
                exactAlarm = true,
                occurredAt = fixedNow.minusSeconds(300)
            )
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.reminderTapped(MealReminderSlot.DINNER, occurredAt = fixedNow.minusSeconds(240))
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.aiPrefillGenerated(
                itemType = ItemType.FOOD,
                inferenceLatencyMs = 1_900L,
                photosAnalyzed = 1,
                autoPrefill = true,
                occurredAt = fixedNow.minusSeconds(180)
            )
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.aiPrefillOutcome(
                itemType = ItemType.FOOD,
                outcome = AiPrefillOutcome.AI_ACCEPTED_UNCHANGED,
                slot = EntrySlot.DINNER,
                autoPrefill = true,
                occurredAt = fixedNow.minusSeconds(120)
            )
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.aiPrefillCancelled(
                itemType = ItemType.FOOD,
                elapsedMs = 400L,
                cancelledByTyping = true,
                occurredAt = fixedNow.minusSeconds(110)
            )
        )
        signalEventRepository.recordEvent(
            SignalEventDraft.aiTypeSuggestionOutcome(
                itemType = ItemType.DRINK,
                accepted = true,
                occurredAt = fixedNow.minusSeconds(100)
            )
        )
    }
}
