package fyi.morsel.data.parser

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.MealPlanTextParser
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.autocomplete.ActiveClauseParser
import fyi.morsel.data.autocomplete.FoodAutocompleteEngine
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.autocomplete.FoodCatalogParser
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.GoalTextParser
import fyi.morsel.data.goals.GoalsEvaluator
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingListOrganizer
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-feature parity suite verifying that Autocomplete, Meal Balance, Shopping List, SMART Goals,
 * and Meal Planning agree on shared tricky inputs through the consolidated [ItemTextPipeline].
 */
class ItemTextPipelineParityTest {
    private val catalogIndex: UnifiedFoodCatalogIndex by lazy {
        val candidates = listOf(
            File("src/main/assets/food_catalog_v1.tsv"),
            File("app/src/main/assets/food_catalog_v1.tsv"),
            File("apps/android/app/src/main/assets/food_catalog_v1.tsv")
        )
        val tsv = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate food_catalog_v1.tsv from ${File(".").absolutePath}")
        UnifiedFoodCatalogIndex(tsv.inputStream().use(FoodCatalogParser::parse))
    }

    private val pipeline: ItemTextPipeline by lazy { ItemTextPipeline(catalogIndex) }
    private val balanceParser: MealBalanceParser by lazy { MealBalanceParser(pipeline) }
    private val today = LocalDate.of(2026, 11, 22)
    private val nowInstant = Instant.parse("2026-11-22T12:00:00Z")
    private val nowLocal = LocalDateTime.of(2026, 11, 22, 8, 30)

    @Test
    fun fractionPrefix_avocadoWorksConsistentlyAcrossAutocompleteBalanceAndShopping() {
        val active = ActiveClauseParser.parse("1/2 avo")
        assertEquals("1/2 ", active.preservedPrefix)
        assertEquals("avo", active.query)
        val suggestions = FoodAutocompleteEngine.suggest(
            rawInput = "1/2 avo",
            context = FoodAutocompleteQueryContext(
                itemType = ItemType.FOOD,
                slot = EntrySlot.BREAKFAST,
                surface = FoodAutocompleteSurface.ITEM_EDITOR
            ),
            personalHistory = emptyList(),
            catalogIndex = catalogIndex,
            now = nowInstant
        )
        assertEquals("1/2 avocado", suggestions.first().insertText)

        val balance = balanceParser.parseItem("1/2 avocado", ItemType.FOOD)
        assertEquals(listOf("avocado"), balance.spans.map { it.text })
        assertTrue(PlateCategory.HEALTHY_OILS in balance.spans.single().categories)

        val shopping = ShoppingListOrganizer.organize(
            plannedEntries = listOf(
                planned(1L, "1/2 avocado"),
                planned(2L, "1 avocado")
            ),
            today = today,
            catalogCategoryLookup = catalogIndex::lookupShoppingCategory,
            pipeline = pipeline
        )
        assertEquals(1, shopping.items.size)
        assertEquals(2, shopping.items.single().mealCount)
        assertEquals(ShoppingCategory.PRODUCE, shopping.items.single().category)
    }

    @Test
    fun quantitiesPluralsAndDiacritics_unifyAcrossBalanceShoppingAndGoals() {
        val shopping = ShoppingListOrganizer.organize(
            plannedEntries = listOf(
                planned(1L, "2 medium bananas"),
                planned(2L, "1 banana"),
                planned(3L, "Açaí"),
                planned(4L, "Acai"),
                planned(5L, "Granola, frozen blueberries, and greek yogurt"),
                planned(6L, "Frozen blueberry")
            ),
            today = today,
            catalogCategoryLookup = catalogIndex::lookupShoppingCategory,
            pipeline = pipeline
        )
        val byKey = shopping.items.associateBy { TextNormalizer.dedupKey(it.normalizedName) }
        assertEquals(2, byKey[TextNormalizer.dedupKey("banana")]!!.mealCount)
        assertEquals(2, byKey[TextNormalizer.dedupKey("acai")]!!.mealCount)
        assertEquals(2, byKey[TextNormalizer.dedupKey("frozen blueberry")]!!.mealCount)
        assertEquals(ShoppingCategory.FROZEN, byKey[TextNormalizer.dedupKey("frozen blueberry")]!!.category)

        val frozenBalance = balanceParser.parseItem("Frozen blueberries", ItemType.FOOD)
        assertTrue(PlateCategory.FRUITS in frozenBalance.spans.single().categories)

        val acaiGoal = Goal(
            id = 1L,
            uuid = "00000000-0000-4000-b000-000000000001",
            title = "Acai",
            category = GoalCategory.KEYWORD_FREQUENCY,
            operator = GoalOperator.AT_LEAST,
            targetCount = 1,
            targetUnit = GoalTargetUnit.ITEMS,
            period = GoalPeriod.WEEKLY,
            keyword = "acai",
            startDate = today.minusDays(2),
            createdAt = nowInstant,
            updatedAt = nowInstant
        )
        val evaluation = GoalsEvaluator.evaluate(
            goal = acaiGoal,
            entries = listOf(
                LogEntry(
                    id = 1L,
                    uuid = "00000000-0000-4000-b000-000000000002",
                    consumedAt = nowInstant,
                    slot = EntrySlot.BREAKFAST,
                    items = listOf(
                        LogItem(
                            id = 1L,
                            uuid = "00000000-0000-4000-b000-000000000003",
                            entryId = 1L,
                            type = ItemType.FOOD,
                            description = "Açaí bowl",
                            position = 0,
                            createdAt = nowInstant,
                            updatedAt = nowInstant,
                            photos = emptyList()
                        )
                    ),
                    createdAt = nowInstant,
                    updatedAt = nowInstant
                )
            ),
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = ZoneOffset.UTC,
            locale = Locale.US,
            now = nowInstant,
            balanceParser = balanceParser
        )
        assertEquals(1, evaluation.currentPeriod.actualCount)
    }

    @Test
    fun indivisibleCompoundsAndHarvardRules_alignAcrossAllFeatures() {
        val activeMac = ActiveClauseParser.parse("mac and ch")
        assertEquals("", activeMac.preservedPrefix)
        assertEquals("mac and ch", activeMac.query)

        val shoppingMac = ShoppingListOrganizer.organize(
            plannedEntries = listOf(planned(1L, "Mac and cheese")),
            today = today,
            catalogCategoryLookup = catalogIndex::lookupShoppingCategory,
            pipeline = pipeline
        )
        assertEquals(listOf("Mac and cheese"), shoppingMac.items.map { it.name })

        val whitePotato = balanceParser.parseItem("Baked potato", ItemType.FOOD)
        val sweetPotato = balanceParser.parseItem("Roasted sweet potato", ItemType.FOOD)
        assertTrue(PlateCategory.POTATOES in whitePotato.spans.flatMap { it.categories })
        assertTrue(PlateCategory.VEGETABLES in sweetPotato.spans.flatMap { it.categories })

        val water = balanceParser.parseItem("Sparkling water", ItemType.DRINK)
        val cola = balanceParser.parseItem("Cola", ItemType.DRINK)
        assertTrue(PlateCategory.HEALTHY_DRINK in water.spans.flatMap { it.categories })
        assertTrue(PlateCategory.SUGARY_DRINK in cola.spans.flatMap { it.categories })

        val goalCoffee = GoalTextParser.parse("black coffee at most once a day", today, pipeline)
        assertEquals(ItemType.DRINK, goalCoffee.input.itemTypeFilter)

        val planCoffee = MealPlanTextParser.parse("black coffee every weekday at 8am", nowLocal, pipeline = pipeline)
        assertEquals(ItemType.DRINK, planCoffee.items.single().type)
    }

    private fun planned(id: Long, description: String): PlannedEntry = PlannedEntry(
        id = id,
        uuid = "00000000-0000-4000-b000-%012d".format(id),
        plannedDate = today,
        slot = EntrySlot.BREAKFAST,
        items = listOf(
            PlannedEntryItem(
                id = id,
                plannedEntryId = id,
                type = ItemType.FOOD,
                description = description,
                position = 0
            )
        ),
        createdAt = nowInstant,
        updatedAt = nowInstant
    )
}
