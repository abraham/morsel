package fyi.morsel.data.meals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.autocomplete.FoodAutocompleteEngine
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.autocomplete.PersonalFoodItem
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.db.FoodHistoryDao
import fyi.morsel.data.db.FoodHistoryRow
import fyi.morsel.data.db.LoggedFoodItemRow
import fyi.morsel.data.db.SavedMealDao
import fyi.morsel.data.db.SavedMealEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.parser.UnifiedFoodCatalogIndex
import fyi.morsel.data.sync.SyncDecodeResult
import fyi.morsel.data.sync.SyncEntityType
import fyi.morsel.data.sync.SyncEntryRecordMappers
import fyi.morsel.data.sync.SyncGroupNames
import fyi.morsel.data.sync.SyncGroupRegister
import fyi.morsel.data.sync.SyncRecord
import fyi.morsel.data.sync.SyncRecordMappers
import fyi.morsel.data.sync.SyncSimpleEntityProjector
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FakeSavedMealDao : SavedMealDao {
    private val rows = MutableStateFlow<List<SavedMealEntity>>(emptyList())
    private var nextId = 1L

    override fun observeSavedMeals(): Flow<List<SavedMealEntity>> = rows.map { list ->
        list.sortedWith(
            compareByDescending<SavedMealEntity> { it.isFavorite }
                .thenByDescending { it.updatedAt }
                .thenByDescending { it.id }
        )
    }

    override suspend fun getAllSavedMeals(): List<SavedMealEntity> = rows.value

    override suspend fun getSavedMeal(mealId: Long): SavedMealEntity? = rows.value.firstOrNull { it.id == mealId }

    override suspend fun getSavedMealByUuid(uuid: String): SavedMealEntity? = rows.value.firstOrNull { it.uuid == uuid }

    override suspend fun getSavedMealByNormalizedKey(normalizedKey: String): SavedMealEntity? =
        rows.value.firstOrNull { it.normalizedKey == normalizedKey }

    override suspend fun insertSavedMeal(meal: SavedMealEntity): Long {
        val assignedId = if (meal.id > 0) meal.id else nextId++
        rows.value = rows.value + meal.copy(id = assignedId)
        return assignedId
    }

    override suspend fun updateSavedMeal(meal: SavedMealEntity): Int {
        val exists = rows.value.any { it.id == meal.id }
        if (!exists) return 0
        rows.value = rows.value.map { if (it.id == meal.id) meal else it }
        return 1
    }

    override suspend fun deleteSavedMealById(mealId: Long): Int {
        val before = rows.value.size
        rows.value = rows.value.filterNot { it.id == mealId }
        return before - rows.value.size
    }

    override suspend fun deleteSavedMealByUuid(uuid: String): Int {
        val before = rows.value.size
        rows.value = rows.value.filterNot { it.uuid == uuid }
        return before - rows.value.size
    }

    override suspend fun deleteAllSavedMeals() {
        rows.value = emptyList()
    }
}

internal class FakeMealFoodHistoryDao(initialRows: List<LoggedFoodItemRow> = emptyList()) : FoodHistoryDao {
    val loggedFoodRows = MutableStateFlow(initialRows)

    override fun observeLoggedFoodItemsForFrequency(): Flow<List<LoggedFoodItemRow>> = loggedFoodRows

    override fun observeLoggedFoodHistory(limit: Int): Flow<List<FoodHistoryRow>> = MutableStateFlow(emptyList())

    override fun observePlannedFoodHistory(limit: Int): Flow<List<FoodHistoryRow>> = MutableStateFlow(emptyList())
}

@OptIn(ExperimentalCoroutinesApi::class)
class SavedMealAndFrequencyTest {
    private val now = Instant.parse("2026-11-28T12:00:00Z")

    @Test
    fun aggregator_groupsByNormalizedKeyPicksNewestCasingSortsByFrequencyAndPreservesZeroCountSaved() {
        val usages = listOf(
            LoggedFoodUsage("oatmeal with berries", now.minusSeconds(3600 * 48), EntrySlot.BREAKFAST),
            LoggedFoodUsage("Oatmeal with Berries", now.minusSeconds(3600), EntrySlot.BREAKFAST),
            LoggedFoodUsage("Oatmeal with berries", now.minusSeconds(3600 * 24), EntrySlot.MORNING_SNACK),
            LoggedFoodUsage("Avocado toast", now.minusSeconds(600), EntrySlot.BREAKFAST),
            LoggedFoodUsage("Avocado toast", now.minusSeconds(7200), EntrySlot.LUNCH),
            LoggedFoodUsage("Lentil soup", now.minusSeconds(1200), EntrySlot.DINNER)
        )
        val savedZeroCount = SavedMeal(
            id = 99L,
            uuid = "00000000-0000-4000-8000-000000000099",
            normalizedKey = TextNormalizer.dedupKey("Salmon rice bowl"),
            name = "Salmon bowl",
            description = "Salmon rice bowl",
            isFavorite = true,
            defaultSlot = EntrySlot.DINNER,
            defaultPreparation = Preparation.HOMEMADE,
            createdAt = now,
            updatedAt = now
        )

        val result = MealFrequencyAggregator.aggregate(usages, listOf(savedZeroCount))
        assertEquals(4, result.size)
        // Sorted by useCount desc (3, 2, 1, 0).
        assertEquals("Oatmeal with Berries", result[0].description)
        assertEquals(3, result[0].useCount)
        assertEquals(EntrySlot.BREAKFAST, result[0].mostFrequentSlot)

        assertEquals("Avocado toast", result[1].description)
        assertEquals(2, result[1].useCount)

        assertEquals("Lentil soup", result[2].description)
        assertEquals(1, result[2].useCount)

        assertEquals("Salmon bowl", result[3].displayTitle)
        assertEquals(0, result[3].useCount)
        assertTrue(result[3].isFavorite)

        // Search matches custom name as well as description.
        val filtered = MealFrequencyAggregator.filterByQuery(result, "salmon")
        assertEquals(1, filtered.size)
        assertEquals("Salmon bowl", filtered.single().displayTitle)
    }

    @Test
    fun repository_toggleFavoriteAndSaveEnforceRowInvariantWithUndo() = runTest {
        val dao = FakeSavedMealDao()
        val historyDao = FakeMealFoodHistoryDao()
        val clock = MutableClock(now)
        val repo = SavedMealRepository(
            savedMealDao = dao,
            foodHistoryDao = historyDao,
            transactionRunner = RecordingTransactionRunner(),
            clock = clock,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        // 1-tap star on an unsaved logged food creates a favorited row.
        val added = repo.toggleFavorite("Grilled salmon and broccoli", preferredSlot = EntrySlot.DINNER)
        assertTrue(added is FavoriteToggleResult.Updated)
        val created = (added as FavoriteToggleResult.Updated).meal
        assertTrue(created.isFavorite)
        assertNull(created.name)
        assertEquals(EntrySlot.DINNER, created.defaultSlot)

        // Unfavoriting an unnamed favorite removes the row and returns it for Undo.
        val removed = repo.toggleFavorite("Grilled salmon and broccoli", savedMealId = created.id)
        assertTrue(removed is FavoriteToggleResult.Removed)
        assertTrue(repo.getAllSavedMeals().isEmpty())

        // Restoring brings it back with same UUID.
        repo.restoreSavedMeal((removed as FavoriteToggleResult.Removed).previousMeal)
        assertEquals(1, repo.getAllSavedMeals().size)
        assertEquals(created.uuid, repo.getAllSavedMeals().single().uuid)

        // Naming it, then unfavoriting keeps the named row intact.
        val savedNamed = repo.saveMeal(
            mealId = repo.getAllSavedMeals().single().id,
            name = "Salmon dinner",
            description = "Grilled salmon and broccoli",
            isFavorite = true,
            defaultSlot = EntrySlot.DINNER,
            defaultPreparation = Preparation.HOMEMADE
        )
        assertTrue(savedNamed is SavedMealSaveResult.Saved)
        val namedMeal = (savedNamed as SavedMealSaveResult.Saved).meal
        assertEquals("Salmon dinner", namedMeal.name)

        val unfavoritedNamed = repo.toggleFavorite(namedMeal.description, savedMealId = namedMeal.id)
        assertTrue(unfavoritedNamed is FavoriteToggleResult.Updated)
        val updatedMeal = (unfavoritedNamed as FavoriteToggleResult.Updated).meal
        assertFalse(updatedMeal.isFavorite)
        assertEquals("Salmon dinner", updatedMeal.name)

        // Clearing both name and favorite deletes the metadata row.
        val cleared = repo.saveMeal(
            mealId = updatedMeal.id,
            name = "   ",
            description = updatedMeal.description,
            isFavorite = false
        )
        assertTrue(cleared is SavedMealSaveResult.Removed)
        assertTrue(repo.getAllSavedMeals().isEmpty())
    }

    @Test
    fun autocomplete_matchesSavedMealNameBoostsFavoritesAndInsertsFullDescription() {
        val salmonMeal = SavedMeal(
            id = 1L,
            uuid = "00000000-0000-4000-8000-000000000001",
            normalizedKey = TextNormalizer.dedupKey("Grilled salmon, brown rice, and steamed broccoli"),
            name = "Power bowl",
            description = "Grilled salmon, brown rice, and steamed broccoli",
            isFavorite = true,
            defaultSlot = EntrySlot.LUNCH,
            defaultPreparation = Preparation.HOMEMADE,
            createdAt = now,
            updatedAt = now
        )
        val plainPersonal = listOf(
            PersonalFoodItem(
                description = "Power greens salad",
                type = ItemType.FOOD,
                useCount = 10,
                lastUsedAt = now.minusSeconds(60),
                preferredSlot = EntrySlot.LUNCH
            )
        )

        // Query matches custom name "Power bowl", ranks above plain history, and inserts full description.
        val hits = FoodAutocompleteEngine.suggest(
            rawInput = "pow",
            personalHistory = plainPersonal,
            catalogIndex = UnifiedFoodCatalogIndex.EMPTY,
            context = FoodAutocompleteQueryContext(
                itemType = ItemType.FOOD,
                slot = EntrySlot.LUNCH,
                surface = FoodAutocompleteSurface.ITEM_EDITOR
            ),
            now = now,
            savedMeals = listOf(salmonMeal)
        )
        assertTrue(hits.isNotEmpty())
        val top = hits.first()
        assertEquals("Power bowl", top.displayText)
        assertEquals("Grilled salmon, brown rice, and steamed broccoli", top.insertText)
        assertEquals("Grilled salmon, brown rice, and steamed broccoli", top.supportingText)
        assertTrue(top.isFavorite)
        assertEquals(Preparation.HOMEMADE, top.defaultPreparation)

        // Empty-query focus surfaces favorited saved meal ahead of plain history.
        val emptyHits = FoodAutocompleteEngine.suggest(
            rawInput = "",
            personalHistory = plainPersonal,
            catalogIndex = UnifiedFoodCatalogIndex.EMPTY,
            context = FoodAutocompleteQueryContext(
                itemType = ItemType.FOOD,
                slot = EntrySlot.LUNCH,
                surface = FoodAutocompleteSurface.ITEM_EDITOR
            ),
            now = now,
            savedMeals = listOf(salmonMeal)
        )
        assertEquals("Power bowl", emptyHits.first().displayText)
    }

    @Test
    fun quickPickRanker_prioritizesSlotMatchingFavoritesAndDeduplicatesRecents() {
        val breakfastFav = SavedMeal(
            id = 1L,
            uuid = "00000000-0000-4000-8000-000000000010",
            normalizedKey = TextNormalizer.dedupKey("Oatmeal with berries"),
            name = "Weekday oats",
            description = "Oatmeal with berries",
            isFavorite = true,
            defaultSlot = EntrySlot.BREAKFAST,
            defaultPreparation = null,
            createdAt = now,
            updatedAt = now
        )
        val lunchNamed = SavedMeal(
            id = 2L,
            uuid = "00000000-0000-4000-8000-000000000011",
            normalizedKey = TextNormalizer.dedupKey("Turkey avocado wrap"),
            name = "Lunch wrap",
            description = "Turkey avocado wrap",
            isFavorite = false,
            defaultSlot = EntrySlot.LUNCH,
            defaultPreparation = null,
            createdAt = now,
            updatedAt = now
        )
        val summaries = listOf(
            MealSummary(
                breakfastFav.normalizedKey,
                breakfastFav.description,
                4,
                now,
                EntrySlot.BREAKFAST,
                breakfastFav
            ),
            MealSummary(lunchNamed.normalizedKey, lunchNamed.description, 8, now, EntrySlot.LUNCH, lunchNamed)
        )
        val recents = listOf(
            RecentMealSuggestion("Oatmeal with berries", ItemType.FOOD, EntrySlot.BREAKFAST),
            RecentMealSuggestion("Greek salad", ItemType.FOOD, EntrySlot.LUNCH)
        )

        val merged = SavedMealQuickPickRanker.mergeForPlanning(summaries, recents, EntrySlot.BREAKFAST)
        assertEquals(3, merged.size)
        assertEquals("Weekday oats", merged[0].displayTitle)
        assertTrue(merged[0].isFavorite)
        assertEquals("Lunch wrap", merged[1].displayTitle)
        assertTrue(merged[1].isSaved)
        assertEquals("Greek salad", merged[2].displayTitle)
        assertFalse(merged[2].isSaved)
    }

    @Test
    fun syncMapperAndProjector_roundTripSavedMealAndResolveNormalizedKeyConflictPreservingFavorite() = runTest {
        val mealA = SavedMealEntity(
            id = 1L,
            uuid = "00000000-0000-4000-8000-0000000000aa",
            normalizedKey = "oatmeal with berry",
            name = "Morning oats",
            description = "Oatmeal with berries",
            isFavorite = true,
            defaultSlot = EntrySlot.BREAKFAST.name,
            defaultPreparation = Preparation.HOMEMADE.name,
            createdAt = 1_000L,
            updatedAt = 2_000L
        )
        val encoded = SyncEntryRecordMappers.encodeSavedMealFields(mealA)
        val decoded = SyncEntryRecordMappers.decodeSavedMealFields(encoded)
        assertTrue(decoded is SyncDecodeResult.Ok)
        val payload = (decoded as SyncDecodeResult.Ok).value
        assertEquals("Morning oats", payload.name)
        assertEquals(EntrySlot.BREAKFAST, payload.defaultSlot)
        assertEquals(Preparation.HOMEMADE, payload.defaultPreparation)
        assertTrue(payload.isFavorite)

        // Two devices create different UUIDs for the same normalized_key; higher HLC wins fields while OR-ing favorite.
        val fakeSavedMealDao = FakeSavedMealDao()
        val projector = SyncSimpleEntityProjector(
            entryDao = fyi.morsel.data.FakeEntryDao(),
            plannedEntryDao = fyi.morsel.data.FakePlannedEntryDao(),
            savedPlaceDao = fyi.morsel.data.FakeSavedPlaceDao(),
            goalDao = FakeGoalDao(),
            mealBalanceDao = FakeMealBalanceDao(),
            savedMealDao = fakeSavedMealDao
        )

        val recordOlder = SyncRecord(
            entityType = SyncEntityType.SAVED_MEAL.name,
            entityKey = mealA.uuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    "00000000000007d0.00000000.00000000-0000-4000-8000-000000000001",
                    SyncRecordMappers.encodeLifecycle(false)
                ),
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    "00000000000007d0.00000000.00000000-0000-4000-8000-000000000001",
                    encoded
                )
            )
        )
        val mealB = mealA.copy(
            uuid = "00000000-0000-4000-8000-0000000000bb",
            name = "Berry oats",
            isFavorite = false,
            updatedAt = 3_000L
        )
        val recordNewer = SyncRecord(
            entityType = SyncEntityType.SAVED_MEAL.name,
            entityKey = mealB.uuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    "0000000000000bb8.00000000.00000000-0000-4000-8000-000000000002",
                    SyncRecordMappers.encodeLifecycle(false)
                ),
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    "0000000000000bb8.00000000.00000000-0000-4000-8000-000000000002",
                    SyncEntryRecordMappers.encodeSavedMealFields(mealB)
                )
            )
        )

        projector.projectSavedMeal(recordOlder.entityKey, recordOlder)
        projector.projectSavedMeal(recordNewer.entityKey, recordNewer)

        val projected = fakeSavedMealDao.getAllSavedMeals()
        assertEquals(1, projected.size)
        assertEquals("Berry oats", projected.single().name)
        assertTrue("Favorite flag should be preserved across conflict merge", projected.single().isFavorite)
        assertNotNull(fakeSavedMealDao.getSavedMealByUuid(mealB.uuid))
    }
}
