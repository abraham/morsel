package fyi.morsel.data.balance

import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.sync.SyncOverrideKey
import fyi.morsel.data.sync.SyncRecordWriter
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class PersonalPhraseOverride(
    val normalizedPhrase: String,
    val displayPhrase: String,
    val categories: List<PlateCategory>,
    val updatedAt: Instant
)

data class StoredItemPlateOverride(
    val descriptionHash: String,
    val spans: List<ParsedFoodSpan>,
    val source: ParseSource
)

/**
 * Snapshot of encrypted overrides from `morsel.db`, ready to project into [MealBalanceOverrides]
 * for logged items, planned items, or live editor previews while invalidating stale hashes.
 */
data class StoredMealBalanceOverrides(
    val loggedItemOverrides: Map<Long, StoredItemPlateOverride> = emptyMap(),
    val plannedItemOverrides: Map<Long, StoredItemPlateOverride> = emptyMap(),
    val phraseOverrides: List<PersonalPhraseOverride> = emptyList()
) {
    private val phraseMap: Map<String, List<PlateCategory>> by lazy {
        phraseOverrides.associate { it.normalizedPhrase to it.categories }
    }

    fun phraseOnly(): MealBalanceOverrides = MealBalanceOverrides(phraseOverrides = phraseMap)

    fun forLoggedItems(descriptionsByItemId: Map<Long, String>): MealBalanceOverrides = MealBalanceOverrides(
        itemOverrides = resolveMatchingOverrides(loggedItemOverrides, descriptionsByItemId),
        phraseOverrides = phraseMap
    )

    fun forPlannedItems(descriptionsByPlannedItemId: Map<Long, String>): MealBalanceOverrides = MealBalanceOverrides(
        itemOverrides = resolveMatchingOverrides(plannedItemOverrides, descriptionsByPlannedItemId),
        phraseOverrides = phraseMap
    )

    private fun resolveMatchingOverrides(
        stored: Map<Long, StoredItemPlateOverride>,
        descriptionsById: Map<Long, String>
    ): Map<Long, ItemPlateOverride> {
        if (stored.isEmpty() || descriptionsById.isEmpty()) return emptyMap()
        val matched = HashMap<Long, ItemPlateOverride>()
        for ((id, description) in descriptionsById) {
            val candidate = stored[id] ?: continue
            if (candidate.descriptionHash == PlateOverrideCodec.descriptionHash(description)) {
                matched[id] = ItemPlateOverride(spans = candidate.spans, source = candidate.source)
            }
        }
        return matched
    }
}

internal object PlateOverrideCodec {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class SerializedSpan(val start: Int, val end: Int, val categories: List<String>, val source: String)

    fun descriptionHash(description: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(description.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    fun encodeSpans(spans: List<ParsedFoodSpan>): String {
        val payload = spans.map { span ->
            SerializedSpan(
                start = span.startIndex,
                end = span.endIndex,
                categories = span.categories.map { it.name },
                source = span.source.name
            )
        }
        return json.encodeToString(payload)
    }

    fun decodeSpans(spansJson: String, fallbackSource: ParseSource): List<ParsedFoodSpan> {
        val decoded = try {
            json.decodeFromString<List<SerializedSpan>>(spansJson)
        } catch (_: Exception) {
            return emptyList()
        }
        return decoded.mapNotNull { entry ->
            if (entry.start < 0 || entry.end <= entry.start) return@mapNotNull null
            val categories = entry.categories
                .mapNotNull { name -> PlateCategory.entries.firstOrNull { it.name == name } }
                .distinct()
            if (categories.isEmpty()) return@mapNotNull null
            val source = ParseSource.entries.firstOrNull { it.name == entry.source } ?: fallbackSource
            ParsedFoodSpan(
                startIndex = entry.start,
                endIndex = entry.end,
                text = "",
                normalizedPhrase = "",
                categories = categories,
                source = source
            )
        }
    }

    fun encodeCategoriesCsv(categories: List<PlateCategory>): String =
        categories.distinct().joinToString(",") { it.name }

    fun decodeCategoriesCsv(csv: String): List<PlateCategory> = csv
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { name -> PlateCategory.entries.firstOrNull { it.name == name } }
        .distinct()
}

/**
 * Encrypted Room repository backing `item_plate_overrides` and `phrase_plate_overrides`.
 * Preserves precedence: cached [ParseSource.ON_DEVICE_AI] parses never overwrite explicit
 * [ParseSource.USER_OVERRIDE] records.
 */
class MealBalanceOverrideRepository(
    private val mealBalanceDao: MealBalanceDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val syncRecordWriter: SyncRecordWriter? = null,
    private val itemUuidById: suspend (Long) -> String? = { null },
    private val plannedItemUuidById: suspend (Long) -> String? = { null }
) {
    fun observeOverrides(): Flow<StoredMealBalanceOverrides> = combine(
        mealBalanceDao.observeItemOverrides(),
        mealBalanceDao.observePhraseOverrides()
    ) { itemEntities, phraseEntities ->
        val loggedMap = LinkedHashMap<Long, StoredItemPlateOverride>()
        val plannedMap = LinkedHashMap<Long, StoredItemPlateOverride>()
        for (entity in itemEntities) {
            val source = ParseSource.entries.firstOrNull { it.name == entity.source } ?: continue
            val spans = PlateOverrideCodec.decodeSpans(entity.spansJson, fallbackSource = source)
            val stored = StoredItemPlateOverride(
                descriptionHash = entity.descriptionHash,
                spans = spans,
                source = source
            )
            entity.itemId?.let { loggedMap[it] = stored }
            entity.plannedItemId?.let { plannedMap[it] = stored }
        }
        val phrases = phraseEntities.map { entity ->
            PersonalPhraseOverride(
                normalizedPhrase = entity.normalizedPhrase,
                displayPhrase = entity.displayPhrase,
                categories = PlateOverrideCodec.decodeCategoriesCsv(entity.categoriesCsv),
                updatedAt = Instant.ofEpochMilli(entity.updatedAt)
            )
        }
        StoredMealBalanceOverrides(
            loggedItemOverrides = loggedMap,
            plannedItemOverrides = plannedMap,
            phraseOverrides = phrases
        )
    }

    suspend fun saveLoggedItemOverride(
        itemId: Long,
        description: String,
        spans: List<ParsedFoodSpan>,
        source: ParseSource
    ): Boolean {
        require(source == ParseSource.USER_OVERRIDE || source == ParseSource.ON_DEVICE_AI) {
            "Item overrides only accept USER_OVERRIDE or ON_DEVICE_AI (got $source)"
        }
        val nowMillis = clock.instant().toEpochMilli()
        val hash = PlateOverrideCodec.descriptionHash(description)
        val encoded = PlateOverrideCodec.encodeSpans(spans)

        return transactionRunner.runInTransaction {
            val existing = mealBalanceDao.getItemOverrideByItemId(itemId)
            if (source == ParseSource.ON_DEVICE_AI &&
                existing != null &&
                existing.source == ParseSource.USER_OVERRIDE.name &&
                existing.descriptionHash == hash
            ) {
                return@runInTransaction false
            }
            val entity = ItemPlateOverrideEntity(
                id = existing?.id ?: 0,
                itemId = itemId,
                plannedItemId = null,
                descriptionHash = hash,
                spansJson = encoded,
                source = source.name,
                updatedAt = nowMillis
            )
            mealBalanceDao.upsertItemOverride(entity)
            if (syncRecordWriter != null) {
                itemUuidById(itemId)?.let { itemUuid ->
                    syncRecordWriter.captureItemPlateOverride(SyncOverrideKey.loggedItem(itemUuid), entity)
                }
            }
            true
        }
    }

    suspend fun savePlannedItemOverride(
        plannedItemId: Long,
        description: String,
        spans: List<ParsedFoodSpan>,
        source: ParseSource
    ): Boolean {
        require(source == ParseSource.USER_OVERRIDE || source == ParseSource.ON_DEVICE_AI) {
            "Item overrides only accept USER_OVERRIDE or ON_DEVICE_AI (got $source)"
        }
        val nowMillis = clock.instant().toEpochMilli()
        val hash = PlateOverrideCodec.descriptionHash(description)
        val encoded = PlateOverrideCodec.encodeSpans(spans)

        return transactionRunner.runInTransaction {
            val existing = mealBalanceDao.getItemOverrideByPlannedItemId(plannedItemId)
            if (source == ParseSource.ON_DEVICE_AI &&
                existing != null &&
                existing.source == ParseSource.USER_OVERRIDE.name &&
                existing.descriptionHash == hash
            ) {
                return@runInTransaction false
            }
            val entity = ItemPlateOverrideEntity(
                id = existing?.id ?: 0,
                itemId = null,
                plannedItemId = plannedItemId,
                descriptionHash = hash,
                spansJson = encoded,
                source = source.name,
                updatedAt = nowMillis
            )
            mealBalanceDao.upsertItemOverride(entity)
            if (syncRecordWriter != null) {
                plannedItemUuidById(plannedItemId)?.let { plannedItemUuid ->
                    syncRecordWriter.captureItemPlateOverride(SyncOverrideKey.plannedItem(plannedItemUuid), entity)
                }
            }
            true
        }
    }

    suspend fun clearLoggedItemOverride(itemId: Long) {
        transactionRunner.runInTransaction {
            val deleted = mealBalanceDao.deleteItemOverrideByItemId(itemId) > 0
            if (deleted && syncRecordWriter != null) {
                itemUuidById(itemId)?.let { itemUuid ->
                    syncRecordWriter.captureDeleteItemPlateOverride(SyncOverrideKey.loggedItem(itemUuid))
                }
            }
        }
    }

    suspend fun clearPlannedItemOverride(plannedItemId: Long) {
        transactionRunner.runInTransaction {
            val deleted = mealBalanceDao.deleteItemOverrideByPlannedItemId(plannedItemId) > 0
            if (deleted && syncRecordWriter != null) {
                plannedItemUuidById(plannedItemId)?.let { plannedItemUuid ->
                    syncRecordWriter.captureDeleteItemPlateOverride(SyncOverrideKey.plannedItem(plannedItemUuid))
                }
            }
        }
    }

    suspend fun savePhraseOverride(phrase: String, categories: List<PlateCategory>) {
        val display = phrase.trim()
        val normalized = TextNormalizer.normalize(display)
        require(normalized.isNotEmpty()) { "Phrase override must not be blank" }
        val nowMillis = clock.instant().toEpochMilli()
        val entity = PhrasePlateOverrideEntity(
            normalizedPhrase = normalized,
            displayPhrase = display,
            categoriesCsv = PlateOverrideCodec.encodeCategoriesCsv(categories),
            updatedAt = nowMillis
        )
        transactionRunner.runInTransaction {
            mealBalanceDao.upsertPhraseOverride(entity)
            syncRecordWriter?.capturePhrasePlateOverride(entity)
        }
    }

    suspend fun deletePhraseOverride(normalizedPhrase: String) {
        transactionRunner.runInTransaction {
            val deleted = mealBalanceDao.deletePhraseOverride(normalizedPhrase) > 0
            if (deleted) {
                syncRecordWriter?.captureDeletePhrasePlateOverride(normalizedPhrase)
            }
        }
    }

    suspend fun restorePhraseOverride(override: PersonalPhraseOverride) {
        val entity = PhrasePlateOverrideEntity(
            normalizedPhrase = override.normalizedPhrase,
            displayPhrase = override.displayPhrase,
            categoriesCsv = PlateOverrideCodec.encodeCategoriesCsv(override.categories),
            updatedAt = override.updatedAt.toEpochMilli()
        )
        transactionRunner.runInTransaction {
            mealBalanceDao.upsertPhraseOverride(entity)
            syncRecordWriter?.capturePhrasePlateOverride(entity)
        }
    }
}
