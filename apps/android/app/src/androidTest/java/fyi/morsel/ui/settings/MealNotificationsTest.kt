package fyi.morsel.ui.settings

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResultUtils.matchesCheck
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResultUtils.matchesElements
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import com.google.android.apps.common.testing.accessibility.framework.uielement.ViewHierarchyElement
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.notifications.SharedPreferencesMealReminderStore
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.hamcrest.CoreMatchers.allOf
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MealNotificationsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MorselDatabase
    private lateinit var repository: EntryRepository
    private lateinit var plannedEntryRepository: PlannedEntryRepository
    private val fixedClock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        // Material 3's built-in TimePicker splits its 84dp vertical AM/PM toggle into two 42dp halves.
        // Keep full ATF checks active everywhere else, suppressing only that M3-internal AM/PM toggle.
        val isTimePickerPeriodButton = object : TypeSafeMatcher<ViewHierarchyElement>() {
            override fun describeTo(description: Description) {
                description.appendText("Material 3 TimePicker AM/PM toggle")
            }

            override fun matchesSafely(item: ViewHierarchyElement): Boolean =
                (0 until item.childViewCount).any { index ->
                    val label = item.getChildView(index).text?.toString()
                    label == "AM" || label == "PM"
                }
        }
        val validator = AccessibilityValidator().setSuppressingResultMatcher(
            allOf(
                matchesCheck(TouchTargetSizeCheck::class.java),
                matchesElements(isTimePickerPeriodButton)
            )
        )
        composeRule.enableAccessibilityChecks(validator)
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MorselDatabase::class.java).build()
        val txRunner = RoomTransactionRunner(database)
        repository = EntryRepository(database.entryDao(), txRunner, fixedClock)
        plannedEntryRepository = PlannedEntryRepository(
            plannedEntryDao = database.plannedEntryDao(),
            entryRepository = repository,
            transactionRunner = txRunner,
            clock = fixedClock
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun channelAndNotification_enforcePrivateLockScreenSensitivity() {
        MealReminderNotifications.ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(MealReminderNotifications.CHANNEL_ID)

        assertNotNull(channel)
        // App-created channels defer to each notification's VISIBILITY_PRIVATE and Android's
        // system/channel lock-screen sensitivity settings rather than forcing public visibility.
        assertNotEquals(Notification.VISIBILITY_PUBLIC, channel.lockscreenVisibility)

        MealReminderSlot.entries.forEach { slot ->
            val notification = MealReminderNotifications.buildNotification(context, slot)
            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
            assertNull("Must not bypass Android lock-screen redaction with a publicVersion", notification.publicVersion)
            assertEquals(NotificationCompat.CATEGORY_REMINDER, notification.category)

            val skipAction = notification.actions?.singleOrNull()
            assertNotNull("Expected Skip action on ${slot.id} notification", skipAction)
            assertEquals("Skip", skipAction!!.title.toString())
            assertNotNull(skipAction.actionIntent)
        }
    }

    @Test
    fun sharedPreferencesStore_persistsChangesAndResetsOnClear() = runBlocking {
        val prefsName = "test_meal_reminders_${UUID.randomUUID()}"
        try {
            val firstStore = SharedPreferencesMealReminderStore(context, prefsName = prefsName)
            assertEquals(0, firstStore.getSchedule().enabledCount)

            firstStore.setEnabled(MealReminderSlot.BREAKFAST, true)
            firstStore.setTime(MealReminderSlot.BREAKFAST, LocalTime.of(7, 15))

            val reloadedStore = SharedPreferencesMealReminderStore(context, prefsName = prefsName)
            val breakfast = reloadedStore.getSchedule().configFor(MealReminderSlot.BREAKFAST)
            assertTrue(breakfast.enabled)
            assertEquals(LocalTime.of(7, 15), breakfast.time)

            reloadedStore.clear()
            val afterClear = reloadedStore.getSchedule().configFor(MealReminderSlot.BREAKFAST)
            assertFalse(afterClear.enabled)
            assertEquals(LocalTime.of(8, 0), afterClear.time)
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun databaseHasFoodConsumedBetween_filtersByFoodTypeAndBounds() = runBlocking {
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T11:30:00Z"),
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Water"))
        )
        assertFalse(
            repository.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T10:30:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )

        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T11:30:00Z"),
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Sandwich"))
        )
        assertTrue(
            repository.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T10:30:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )
    }

    @Test
    fun settingsToMealNotifications_displaysFiveSlotsAndOpensTimePicker() {
        val store = InMemoryMealReminderStore()
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        mealReminderStore = store,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.onNodeWithText("Meal notifications").assertIsDisplayed()
        composeRule.onNodeWithText("Off").assertIsDisplayed()
        composeRule.onNodeWithText("Meal notifications").performClick()

        // All five canonical slots appear disabled by default.
        listOf("Breakfast", "Morning snack", "Lunch", "Afternoon snack", "Dinner").forEach { label ->
            composeRule.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Enable $label reminder").assertIsOff()
        }

        // Tapping a slot opens its time picker and confirming keeps the slot disabled.
        composeRule.onNodeWithText("Breakfast").performScrollTo().performClick()
        composeRule.onNodeWithText("Breakfast reminder time").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.onNodeWithContentDescription("Enable Breakfast reminder").assertIsOff()

        // Back navigates cleanly to Settings and then back to the Log screen.
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Nothing logged yet").assertIsDisplayed()
    }

    @Test
    fun reminderDeepLinkTrigger_opensLogFoodFlowOnceWithLogOnBackStack() {
        var trigger by mutableIntStateOf(1)
        var consumedCount = 0

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    logFoodTrigger = trigger,
                    logFoodSlot = EntrySlot.BREAKFAST,
                    onLogFoodTriggerConsumed = {
                        consumedCount += 1
                        trigger = 0
                    },
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, consumedCount)
        composeRule.onNodeWithText("Log meal").assertIsDisplayed()

        // Pressing Back returns to the Log home screen underneath.
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Nothing logged yet").assertIsDisplayed()
    }

    @Test
    fun reminderDeepLinkWithMatchingPlannedEntry_prefillsEditorAndKeepsNotificationPrivate() {
        val today = LocalDate.of(2026, 11, 21)
        val planId = runBlocking {
            plannedEntryRepository.createPlannedEntries(
                dates = listOf(today),
                slot = EntrySlot.BREAKFAST,
                items = listOf(
                    PlannedItemInput(ItemType.FOOD, "Granola, frozen blueberries, and greek yogurt")
                )
            ).plannedEntryIds.single()
        }

        // Planned entries must never suppress meal reminders or leak into notification copy.
        assertFalse(
            runBlocking {
                repository.hasFoodConsumedBetween(
                    Instant.parse("2026-11-21T06:00:00Z"),
                    Instant.parse("2026-11-21T12:00:00Z")
                )
            }
        )
        val notification = MealReminderNotifications.buildNotification(context, MealReminderSlot.BREAKFAST)
        val notifTitle = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val notifText = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse(notifTitle.contains("Granola", ignoreCase = true))
        assertFalse(notifText.contains("Granola", ignoreCase = true))
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)

        var trigger by mutableIntStateOf(1)
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        plannedEntryRepository = plannedEntryRepository,
                        clock = fixedClock
                    ),
                    logFoodTrigger = trigger,
                    logFoodSlot = EntrySlot.BREAKFAST,
                    onLogFoodTriggerConsumed = { trigger = 0 },
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        // Editor opens prefilled with the matching planned Breakfast and offers 1-tap "Log now".
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Planned · Breakfast").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Planned · Breakfast").assertIsDisplayed()
        composeRule.onNodeWithText("Log now").assertIsDisplayed().performClick()

        // Returns to LogScreen with the entry logged and the planned entry marked LOGGED.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Meal logged").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Meal logged").assertIsDisplayed()
        assertEquals(
            PlannedEntryStatus.LOGGED,
            runBlocking { plannedEntryRepository.getPlannedEntry(planId)!!.status }
        )
        assertEquals(
            "Granola, frozen blueberries, and greek yogurt",
            runBlocking { repository.observeEntries().first().single().items.single().description }
        )
        composeRule.waitForIdle()
    }
}
