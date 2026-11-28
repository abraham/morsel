package fyi.morsel.data.sync

import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.SavedPlaceEntity
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Bidirectional Room row <-> canonical group-value mappers for all 8 v1 synced entity types
 * (specs/device-sync.md Sections 5.2 and 5.6).
 *
 * Every `encode*` method omits null optional fields, converts coordinates to E7 integers, normalizes enums to
 * canonical `UPPER_SNAKE_CASE`, and preserves any unknown fields from [existingValue] verbatim.
 */
object SyncRecordMappers {
    private val LIFECYCLE_KEYS = setOf("deleted")

    // ---- lifecycle ----

    fun encodeLifecycle(deleted: Boolean, existingValue: JsonObject? = null): JsonObject =
        CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf("deleted" to JsonPrimitive(deleted)),
            knownKeys = LIFECYCLE_KEYS
        )

    fun decodeLifecycleDeleted(value: JsonObject): Boolean? = value.optionalBoolean("deleted")

    // ---- ENTRY ----

    fun encodeEntryHeader(entry: EntryEntity, existingValue: JsonObject? = null): JsonObject =
        SyncEntryRecordMappers.encodeEntryHeader(entry, existingValue)

    fun decodeEntryHeader(value: JsonObject): SyncDecodeResult<EntryHeaderPayload> =
        SyncEntryRecordMappers.decodeEntryHeader(value)

    // ---- ITEM ----

    fun encodeItemFields(item: ItemEntity, entryUuid: String, existingValue: JsonObject? = null): JsonObject =
        SyncEntryRecordMappers.encodeItemFields(item, entryUuid, existingValue)

    fun decodeItemFields(value: JsonObject): SyncDecodeResult<ItemFieldsPayload> =
        SyncEntryRecordMappers.decodeItemFields(value)

    // ---- ITEM_PHOTO ----

    fun encodeItemPhotoFields(
        photo: ItemPhotoEntity,
        itemUuid: String,
        blobId: String = requireNotNull(photo.blobId) { "ITEM_PHOTO requires a computed blobId" },
        existingValue: JsonObject? = null
    ): JsonObject = SyncEntryRecordMappers.encodeItemPhotoFields(photo, itemUuid, blobId, existingValue)

    fun decodeItemPhotoFields(value: JsonObject): SyncDecodeResult<ItemPhotoFieldsPayload> =
        SyncEntryRecordMappers.decodeItemPhotoFields(value)

    // ---- SAVED_PLACE ----

    fun encodeSavedPlaceFields(place: SavedPlaceEntity, existingValue: JsonObject? = null): JsonObject =
        SyncEntryRecordMappers.encodeSavedPlaceFields(place, existingValue)

    fun decodeSavedPlaceFields(value: JsonObject): SyncDecodeResult<SavedPlaceFieldsPayload> =
        SyncEntryRecordMappers.decodeSavedPlaceFields(value)

    // ---- PLANNED_ENTRY ----

    fun encodePlannedEntryContent(
        plan: PlannedEntryEntity,
        items: List<PlannedEntryItemEntity>,
        existingValue: JsonObject? = null
    ): JsonObject = SyncGoalAndPlanRecordMappers.encodePlannedEntryContent(plan, items, existingValue)

    fun decodePlannedEntryContent(value: JsonObject): SyncDecodeResult<PlannedEntryContentPayload> =
        SyncGoalAndPlanRecordMappers.decodePlannedEntryContent(value)

    fun encodePlannedEntryStatus(
        plan: PlannedEntryEntity,
        loggedEntryUuid: String?,
        existingValue: JsonObject? = null
    ): JsonObject = SyncGoalAndPlanRecordMappers.encodePlannedEntryStatus(plan, loggedEntryUuid, existingValue)

    fun decodePlannedEntryStatus(value: JsonObject): SyncDecodeResult<PlannedEntryStatusPayload> =
        SyncGoalAndPlanRecordMappers.decodePlannedEntryStatus(value)

    fun toPlannedEntryEntities(
        uuid: String,
        content: PlannedEntryContentPayload,
        status: PlannedEntryStatusPayload,
        loggedEntryId: Long?,
        updatedAt: Long,
        id: Long = 0L
    ): Pair<PlannedEntryEntity, List<PlannedEntryItemEntity>> = SyncGoalAndPlanRecordMappers.toPlannedEntryEntities(
        uuid = uuid,
        content = content,
        status = status,
        loggedEntryId = loggedEntryId,
        updatedAt = updatedAt,
        id = id
    )

    // ---- GOAL ----

    fun encodeGoalDefinition(goal: GoalEntity, existingValue: JsonObject? = null): JsonObject =
        SyncGoalAndPlanRecordMappers.encodeGoalDefinition(goal, existingValue)

    fun decodeGoalDefinition(value: JsonObject): SyncDecodeResult<GoalDefinitionPayload> =
        SyncGoalAndPlanRecordMappers.decodeGoalDefinition(value)

    fun encodeGoalState(goal: GoalEntity, existingValue: JsonObject? = null): JsonObject =
        SyncGoalAndPlanRecordMappers.encodeGoalState(goal, existingValue)

    fun decodeGoalState(value: JsonObject): SyncDecodeResult<GoalStatePayload> =
        SyncGoalAndPlanRecordMappers.decodeGoalState(value)

    fun toGoalEntity(
        uuid: String,
        definition: GoalDefinitionPayload,
        state: GoalStatePayload,
        updatedAt: Long,
        id: Long = 0L
    ): GoalEntity = SyncGoalAndPlanRecordMappers.toGoalEntity(
        uuid = uuid,
        definition = definition,
        state = state,
        updatedAt = updatedAt,
        id = id
    )

    // ---- ITEM_PLATE_OVERRIDE ----

    fun encodeItemPlateOverrideFields(
        override: ItemPlateOverrideEntity,
        existingValue: JsonObject? = null
    ): JsonObject = SyncGoalAndPlanRecordMappers.encodeItemPlateOverrideFields(override, existingValue)

    fun decodeItemPlateOverrideFields(value: JsonObject): SyncDecodeResult<ItemPlateOverrideFieldsPayload> =
        SyncGoalAndPlanRecordMappers.decodeItemPlateOverrideFields(value)

    // ---- PHRASE_PLATE_OVERRIDE ----

    fun encodePhrasePlateOverrideFields(
        override: PhrasePlateOverrideEntity,
        existingValue: JsonObject? = null
    ): JsonObject = SyncGoalAndPlanRecordMappers.encodePhrasePlateOverrideFields(override, existingValue)

    fun decodePhrasePlateOverrideFields(value: JsonObject): SyncDecodeResult<PhrasePlateOverrideFieldsPayload> =
        SyncGoalAndPlanRecordMappers.decodePhrasePlateOverrideFields(value)
}

internal inline fun <reified E : Enum<E>> syncEnumValueOrNull(raw: String): E? =
    enumValues<E>().firstOrNull { it.name == raw }

internal fun isValidSyncIsoDate(raw: String): Boolean = try {
    LocalDate.parse(raw).toString() == raw
} catch (_: DateTimeParseException) {
    false
}

internal fun JsonObject.optionalString(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.content else null
}

internal fun JsonObject.optionalLong(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (!primitive.isString) primitive.longOrNull else null
}

internal fun JsonObject.optionalInt(key: String): Int? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (!primitive.isString) primitive.intOrNull else null
}

internal fun JsonObject.optionalBoolean(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (!primitive.isString) primitive.booleanOrNull else null
}
