package fyi.morsel.ui.meals

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import fyi.morsel.data.meals.MealSummary
import fyi.morsel.data.meals.SavedMeal
import fyi.morsel.ui.common.MorselFloatingTab
import fyi.morsel.ui.common.MorselFloatingToolbar
import fyi.morsel.ui.log.LogFabMenu
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MealsScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.parse("2026-11-28T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun mealsScreen_displaysFavoritesAndMostLoggedSectionsAndHandlesActions() {
        val favMeal = SavedMeal(
            id = 1L,
            uuid = "00000000-0000-4000-8000-000000000001",
            normalizedKey = "grilled salmon and broccoli",
            name = "Salmon bowl",
            description = "Grilled salmon and broccoli",
            isFavorite = true,
            defaultSlot = EntrySlot.DINNER,
            defaultPreparation = Preparation.HOMEMADE,
            createdAt = now,
            updatedAt = now
        )
        val favSummary = MealSummary(
            normalizedKey = favMeal.normalizedKey,
            description = favMeal.description,
            useCount = 7,
            lastUsedAt = now.minusSeconds(3600),
            mostFrequentSlot = EntrySlot.DINNER,
            savedMeal = favMeal
        )
        val loggedSummary = MealSummary(
            normalizedKey = "avocado toast",
            description = "Avocado toast",
            useCount = 4,
            lastUsedAt = now.minusSeconds(7200),
            mostFrequentSlot = EntrySlot.BREAKFAST,
            savedMeal = null
        )

        var toggledKey: String? = null
        var openedKey: String? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MealsScreen(
                    uiState = MealsUiState(
                        isLoading = false,
                        totalMealCount = 2,
                        favoritesCount = 1,
                        namedCount = 1,
                        favoriteSection = listOf(favSummary),
                        mostLoggedSection = listOf(loggedSummary),
                        showBalanceHighlights = false
                    ),
                    clock = clock,
                    zoneId = ZoneOffset.UTC,
                    canPlanMeal = true,
                    callbacks = MealsCallbacks(
                        onToggleFavorite = { toggledKey = it.normalizedKey },
                        onOpenSheet = { openedKey = it.normalizedKey },
                        onSelectShopping = {}
                    )
                )
            }
        }

        composeRule.onNode(hasText("Favorites") and isHeading()).assertIsDisplayed()
        composeRule.onNode(hasText("Most logged") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("Salmon bowl").assertIsDisplayed()
        composeRule.onNodeWithText("Grilled salmon and broccoli").assertIsDisplayed()
        composeRule.onNodeWithText("×7").assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Favorite Avocado toast").performClick()
        assertEquals("avocado toast", toggledKey)

        composeRule.onNodeWithText("Salmon bowl").performClick()
        assertEquals(favMeal.normalizedKey, openedKey)
    }

    @Test
    fun floatingToolbarThreeTabs_coexistsWithLogFabMenuAccessible() {
        var mealsSelected = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Box(modifier = Modifier.fillMaxSize()) {
                    MorselFloatingToolbar(
                        selectedTab = MorselFloatingTab.LOG,
                        onSelectLog = {},
                        onSelectMeals = { mealsSelected = true },
                        onSelectShopping = {},
                        shoppingBadgeCount = 3,
                        hasFabBeside = true,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(16.dp)
                    )
                    LogFabMenu(
                        expanded = false,
                        onExpandedChange = {},
                        onPlanNextWeek = {},
                        onPlanMeal = {},
                        onAddDrink = {},
                        onAddFood = {},
                        modifier = Modifier.align(Alignment.BottomEnd)
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Meals").performClick()
        assertTrue(mealsSelected)
    }
}
