package fyi.morsel.data.meals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.FoodHistoryDao
import fyi.morsel.data.db.SavedMealDao
import fyi.morsel.data.db.SavedMealEntity
import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.sync.SyncRecordWriter
import fyi.morsel.data.validateUuid
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class SavedMealRepository(
    private val savedMealDao: SavedMealDao,
    private val foodHistoryDao: FoodHistoryDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val syncRecordWriter: SyncRecordWriter? = null,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    fun observeSavedMeals(): Flow<List<SavedMeal>> =
        savedMealDao.observeSavedMeals().map { rows -> rows.map { it.toDomain() } }

    fun observeMealSummaries(): Flow<List<MealSummary>> = combine(
        foodHistoryDao.observeLoggedFoodItemsForFrequency(),
        savedMealDao.observeSavedMeals()
    ) { rows, savedEntities ->
        val usages = rows.map { row ->
            LoggedFoodUsage(
                description = row.description,
                consumedAt = Instant.ofEpochMilli(row.consumedAt),
                slot = row.slot?.let { runCatching { EntrySlot.valueOf(it) }.getOrNull() }
            )
        }
        MealFrequencyAggregator.aggregate(
            usages = usages,
            savedMeals = savedEntities.map { it.toDomain() }
        )
    }.flowOn(computationDispatcher)

    suspend fun getSavedMeal(mealId: Long): SavedMeal? = savedMealDao.getSavedMeal(mealId)?.toDomain()

    suspend fun getAllSavedMeals(): List<SavedMeal> = savedMealDao.getAllSavedMeals().map { it.toDomain() }

    /**
     * One-tap favorite toggle:
     * - Unsaved logged food item -> inserts a favorited `saved_meals` row.
     * - Existing named meal -> flips `isFavorite` and preserves the name.
     * - Existing unnamed favorite -> deletes the row and returns [FavoriteToggleResult.Removed] for Undo.
     */
    suspend fun toggleFavorite(
        description: String,
        savedMealId: Long? = null,
        preferredSlot: EntrySlot? = null
    ): FavoriteToggleResult {
        val trimmedDescription = description.trim()
        require(trimmedDescription.isNotEmpty()) { "Meal description must not be blank" }
        val normalizedKey = requireNormalizedKey(trimmedDescription)
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = savedMealId?.let { savedMealDao.getSavedMeal(it) }
                ?: savedMealDao.getSavedMealByNormalizedKey(normalizedKey)

            if (existing == null) {
                val entity = SavedMealEntity(
                    uuid = UUID.randomUUID().toString(),
                    normalizedKey = normalizedKey,
                    name = null,
                    description = trimmedDescription,
                    isFavorite = true,
                    defaultSlot = preferredSlot?.name,
                    defaultPreparation = null,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
                val id = savedMealDao.insertSavedMeal(entity)
                val inserted = entity.copy(id = id)
                syncRecordWriter?.captureSavedMeal(inserted)
                FavoriteToggleResult.Updated(inserted.toDomain())
            } else {
                val nextFavorite = !existing.isFavorite
                if (!nextFavorite && existing.name.isNullOrBlank()) {
                    savedMealDao.deleteSavedMealById(existing.id)
                    syncRecordWriter?.captureDeleteSavedMeal(existing.uuid)
                    FavoriteToggleResult.Removed(existing.toDomain())
                } else {
                    val updated = existing.copy(
                        isFavorite = nextFavorite,
                        updatedAt = nowMillis
                    )
                    savedMealDao.updateSavedMeal(updated)
                    syncRecordWriter?.captureSavedMeal(updated)
                    FavoriteToggleResult.Updated(updated.toDomain())
                }
            }
        }
    }

    /**
     * Inserts or updates a saved meal from the editor sheet. Enforces the row invariant: if both
     * [isFavorite] is false and [name] is blank, removes any existing saved metadata row.
     */
    suspend fun saveMeal(
        mealId: Long? = null,
        name: String? = null,
        description: String,
        isFavorite: Boolean,
        defaultSlot: EntrySlot? = null,
        defaultPreparation: Preparation? = null
    ): SavedMealSaveResult {
        val trimmedDescription = description.trim()
        require(trimmedDescription.isNotEmpty()) { "Meal description must not be blank" }
        val normalizedName = normalizeName(name)
        val normalizedKey = requireNormalizedKey(trimmedDescription)
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = mealId?.let { savedMealDao.getSavedMeal(it) }
                ?: savedMealDao.getSavedMealByNormalizedKey(normalizedKey)

            if (!isFavorite && normalizedName == null) {
                if (existing != null) {
                    savedMealDao.deleteSavedMealById(existing.id)
                    syncRecordWriter?.captureDeleteSavedMeal(existing.uuid)
                }
                return@runInTransaction SavedMealSaveResult.Removed(existing?.toDomain())
            }

            // If editing changed description onto another saved meal's normalized key, merge cleanly.
            val conflicting = savedMealDao.getSavedMealByNormalizedKey(normalizedKey)
                ?.takeIf { existing == null || it.id != existing.id }

            if (existing == null) {
                val entity = SavedMealEntity(
                    uuid = UUID.randomUUID().toString(),
                    normalizedKey = normalizedKey,
                    name = normalizedName,
                    description = trimmedDescription,
                    isFavorite = isFavorite,
                    defaultSlot = defaultSlot?.name,
                    defaultPreparation = defaultPreparation?.name,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
                val id = savedMealDao.insertSavedMeal(entity)
                val inserted = entity.copy(id = id)
                syncRecordWriter?.captureSavedMeal(inserted)
                SavedMealSaveResult.Saved(inserted.toDomain())
            } else {
                if (conflicting != null) {
                    savedMealDao.deleteSavedMealById(conflicting.id)
                    syncRecordWriter?.captureDeleteSavedMeal(conflicting.uuid)
                }
                val updated = existing.copy(
                    normalizedKey = normalizedKey,
                    name = normalizedName,
                    description = trimmedDescription,
                    isFavorite = isFavorite,
                    defaultSlot = defaultSlot?.name,
                    defaultPreparation = defaultPreparation?.name,
                    updatedAt = nowMillis
                )
                savedMealDao.updateSavedMeal(updated)
                syncRecordWriter?.captureSavedMeal(updated)
                SavedMealSaveResult.Saved(updated.toDomain())
            }
        }
    }

    suspend fun deleteSavedMealReturning(mealId: Long): SavedMeal? = transactionRunner.runInTransaction {
        val existing = savedMealDao.getSavedMeal(mealId) ?: return@runInTransaction null
        savedMealDao.deleteSavedMealById(mealId)
        syncRecordWriter?.captureDeleteSavedMeal(existing.uuid)
        existing.toDomain()
    }

    suspend fun restoreSavedMeal(meal: SavedMeal): Long {
        val trimmedDescription = meal.description.trim()
        require(trimmedDescription.isNotEmpty()) { "Meal description must not be blank" }
        val normalizedKey = requireNormalizedKey(trimmedDescription)
        val normalizedName = normalizeName(meal.name)
        require(meal.isFavorite || normalizedName != null) {
            "Saved meal must be favorited or named"
        }
        val validatedUuid = validateUuid(meal.uuid)

        return transactionRunner.runInTransaction {
            val conflicting = savedMealDao.getSavedMealByNormalizedKey(normalizedKey)
            if (conflicting != null) {
                savedMealDao.deleteSavedMealById(conflicting.id)
                syncRecordWriter?.captureDeleteSavedMeal(conflicting.uuid)
            }
            val entity = SavedMealEntity(
                uuid = validatedUuid,
                normalizedKey = normalizedKey,
                name = normalizedName,
                description = trimmedDescription,
                isFavorite = meal.isFavorite,
                defaultSlot = meal.defaultSlot?.name,
                defaultPreparation = meal.defaultPreparation?.name,
                createdAt = meal.createdAt.toEpochMilli(),
                updatedAt = meal.updatedAt.toEpochMilli()
            )
            val id = savedMealDao.insertSavedMeal(entity)
            syncRecordWriter?.captureSavedMeal(entity.copy(id = id))
            id
        }
    }

    private fun normalizeName(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.take(MAX_NAME_LENGTH)
    }

    private fun requireNormalizedKey(description: String): String {
        val key = TextNormalizer.dedupKey(description)
        require(key.isNotEmpty()) { "Meal description must contain searchable text" }
        return key
    }

    private fun SavedMealEntity.toDomain(): SavedMeal = SavedMeal(
        id = id,
        uuid = uuid,
        normalizedKey = normalizedKey,
        name = name,
        description = description,
        isFavorite = isFavorite,
        defaultSlot = defaultSlot?.let { runCatching { EntrySlot.valueOf(it) }.getOrNull() },
        defaultPreparation = defaultPreparation?.let { runCatching { Preparation.valueOf(it) }.getOrNull() },
        createdAt = Instant.ofEpochMilli(createdAt),
        updatedAt = Instant.ofEpochMilli(updatedAt)
    )

    companion object {
        const val MAX_NAME_LENGTH = 80
    }
}
