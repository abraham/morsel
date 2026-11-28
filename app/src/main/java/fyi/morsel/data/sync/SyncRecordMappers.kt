package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Result of decoding a sync group's canonical [JsonObject] into a typed payload.
 * [Unsupported] signals an unknown future enum value or schema shape that MUST be retained verbatim in
 * `sync_records` without projecting into Room tables (specs/device-sync.md Section 5.6).
 */
sealed interface SyncDecodeResult<out T> {
    data class Ok<T>(val value: T) : SyncDecodeResult<T>

    data class Unsupported(val reason: String) : SyncDecodeResult<Nothing>
}

enum class SyncOverrideTargetType(val prefix: String) {
    LOGGED_ITEM("LOGGED_ITEM:"),
    PLANNED_ITEM("PLANNED_ITEM:")
}

/** Prefixed `entityKey` for `ITEM_PLATE_OVERRIDE`: `LOGGED_ITEM:<itemUuid>` or `PLANNED_ITEM:<uuid>`. */
data class SyncOverrideKey(val targetType: SyncOverrideTargetType, val targetUuid: String) {
    init {
        SyncCrypto.requireCanonicalUuid(targetUuid, "targetUuid")
    }

    fun encode(): String = "${targetType.prefix}$targetUuid"

    companion object {
        fun loggedItem(itemUuid: String): SyncOverrideKey =
            SyncOverrideKey(SyncOverrideTargetType.LOGGED_ITEM, itemUuid)

        fun plannedItem(plannedItemUuid: String): SyncOverrideKey =
            SyncOverrideKey(SyncOverrideTargetType.PLANNED_ITEM, plannedItemUuid)

        fun parse(entityKey: String): SyncOverrideKey? {
            for (type in SyncOverrideTargetType.entries) {
                if (entityKey.startsWith(type.prefix)) {
                    val uuid = entityKey.removePrefix(type.prefix)
                    return try {
                        SyncOverrideKey(type, uuid)
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }
            }
            return null
        }
    }
}

data class SyncLocationPayload(
    val label: String,
    val address: String? = null,
    val latitudeE7: Long? = null,
    val longitudeE7: Long? = null,
    val osmType: OsmElementType? = null,
    val osmId: Long? = null,
    val source: LocationSource
)

data class EntryHeaderPayload(
    val slot: EntrySlot?,
    val consumedAt: Long,
    val localDate: String,
    val location: SyncLocationPayload?,
    val createdAt: Long
) {
    fun toEntity(uuid: String, updatedAt: Long, id: Long = 0L): EntryEntity = EntryEntity(
        id = id,
        uuid = uuid,
        slot = slot?.name,
        consumedAt = consumedAt,
        localDate = localDate,
        locationLabel = location?.label,
        locationAddress = location?.address,
        locationLatitude = location?.latitudeE7?.let(SyncCoordinates::fromE7),
        locationLongitude = location?.longitudeE7?.let(SyncCoordinates::fromE7),
        locationOsmType = location?.osmType?.name,
        locationOsmId = location?.osmId,
        locationSource = location?.source?.name,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

data class ItemFieldsPayload(
    val entryUuid: String,
    val position: Int,
    val type: ItemType,
    val origin: Preparation?,
    val description: String,
    val createdAt: Long
) {
    fun toEntity(
        uuid: String,
        entryId: Long,
        updatedAt: Long,
        position: Int = this.position,
        id: Long = 0L
    ): ItemEntity = ItemEntity(
        id = id,
        uuid = uuid,
        entryId = entryId,
        position = position,
        type = type.name,
        origin = origin?.name,
        description = description,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

data class ItemPhotoFieldsPayload(val itemUuid: String, val blobId: String, val position: Int, val createdAt: Long) {
    fun toEntity(
        uuid: String,
        itemId: Long,
        fileName: String?,
        position: Int = this.position,
        id: Long = 0L
    ): ItemPhotoEntity = ItemPhotoEntity(
        id = id,
        uuid = uuid,
        itemId = itemId,
        fileName = fileName,
        blobId = blobId,
        position = position,
        createdAt = createdAt
    )
}

data class SavedPlaceFieldsPayload(
    val label: String,
    val address: String?,
    val latitudeE7: Long?,
    val longitudeE7: Long?,
    val osmType: OsmElementType?,
    val osmId: Long?,
    val createdAt: Long
) {
    fun toEntity(uuid: String, updatedAt: Long, id: Long = 0L): SavedPlaceEntity = SavedPlaceEntity(
        id = id,
        uuid = uuid,
        label = label,
        address = address,
        latitude = latitudeE7?.let(SyncCoordinates::fromE7),
        longitude = longitudeE7?.let(SyncCoordinates::fromE7),
        osmType = osmType?.name,
        osmId = osmId,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

data class PlannedItemPayload(val uuid: String, val position: Int, val type: ItemType, val description: String) {
    fun toEntity(plannedEntryId: Long, position: Int = this.position, id: Long = 0L): PlannedEntryItemEntity =
        PlannedEntryItemEntity(
            id = id,
            uuid = uuid,
            plannedEntryId = plannedEntryId,
            position = position,
            type = type.name,
            description = description
        )
}

data class PlannedEntryContentPayload(
    val batchId: String?,
    val plannedDate: String,
    val slot: EntrySlot,
    val plannedTime: String?,
    val items: List<PlannedItemPayload>,
    val createdAt: Long
)

data class PlannedEntryStatusPayload(
    val status: PlannedEntryStatus,
    val loggedEntryUuid: String?,
    val loggedAsPlanned: Boolean?
)

data class GoalDefinitionPayload(
    val title: String,
    val motivationNote: String?,
    val category: GoalCategory,
    val operator: GoalOperator,
    val targetCount: Int,
    val targetUnit: GoalTargetUnit,
    val period: GoalPeriod,
    val originsCsv: String?,
    val slotId: EntrySlot?,
    val maxDriftMinutes: Int?,
    val cutoffMinute: Int?,
    val maxWindowMinutes: Int?,
    val keyword: String?,
    val itemTypeFilter: ItemType?,
    val requireFlag: Boolean,
    val startDate: String,
    val endDate: String?,
    val createdAt: Long
)

data class GoalStatePayload(val status: GoalStatus, val pinnedToHome: Boolean)

data class ItemPlateOverrideFieldsPayload(val descriptionHash: String, val spansJson: String, val source: ParseSource) {
    fun toEntity(itemId: Long?, plannedItemId: Long?, updatedAt: Long, id: Long = 0L): ItemPlateOverrideEntity =
        ItemPlateOverrideEntity(
            id = id,
            itemId = itemId,
            plannedItemId = plannedItemId,
            descriptionHash = descriptionHash,
            spansJson = spansJson,
            source = source.name,
            updatedAt = updatedAt
        )
}

data class PhrasePlateOverrideFieldsPayload(val displayPhrase: String, val categoriesCsv: String) {
    fun toEntity(normalizedPhrase: String, updatedAt: Long): PhrasePlateOverrideEntity = PhrasePlateOverrideEntity(
        normalizedPhrase = normalizedPhrase,
        displayPhrase = displayPhrase,
        categoriesCsv = categoriesCsv,
        updatedAt = updatedAt
    )
}

/**
 * Deterministic `parent_key` and `group_key` derivation for `sync_records` indexing (Section 7.1).
 */
object SyncRecordIndexKeys {
    fun entryParentKey(entryUuid: String): String = "ENTRY:$entryUuid"

    fun itemParentKey(itemUuid: String): String = "ITEM:$itemUuid"

    fun entryGroupKey(localDate: String, slot: String): String = "ENTRY:$localDate|$slot"

    fun plannedEntryGroupKey(plannedDate: String, slot: String): String = "PLANNED_ENTRY:$plannedDate|$slot"

    fun parentKeyFor(record: SyncRecord): String? = when (record.knownEntityType) {
        SyncEntityType.ITEM -> {
            val fields = record.groups[SyncGroupNames.FIELDS]?.value ?: return null
            val entryUuid = fields.optionalString("entryUuid") ?: return null
            entryParentKey(entryUuid)
        }

        SyncEntityType.ITEM_PHOTO -> {
            val fields = record.groups[SyncGroupNames.FIELDS]?.value ?: return null
            val itemUuid = fields.optionalString("itemUuid") ?: return null
            itemParentKey(itemUuid)
        }

        SyncEntityType.PLANNED_ENTRY -> {
            val status = record.groups[SyncGroupNames.STATUS]?.value ?: return null
            val loggedEntryUuid = status.optionalString("loggedEntryUuid") ?: return null
            entryParentKey(loggedEntryUuid)
        }

        SyncEntityType.ITEM_PLATE_OVERRIDE -> record.entityKey

        SyncEntityType.ENTRY,
        SyncEntityType.SAVED_PLACE,
        SyncEntityType.GOAL,
        SyncEntityType.PHRASE_PLATE_OVERRIDE,
        null -> null
    }

    fun groupKeyFor(record: SyncRecord): String? = when (record.knownEntityType) {
        SyncEntityType.ENTRY -> {
            val header = record.groups[SyncGroupNames.HEADER]?.value ?: return null
            val localDate = header.optionalString("localDate") ?: return null
            val slot = header.optionalString("slot") ?: return null
            entryGroupKey(localDate, slot)
        }

        SyncEntityType.PLANNED_ENTRY -> {
            val content = record.groups[SyncGroupNames.CONTENT]?.value ?: return null
            val plannedDate = content.optionalString("plannedDate") ?: return null
            val slot = content.optionalString("slot") ?: return null
            plannedEntryGroupKey(plannedDate, slot)
        }

        else -> null
    }
}

/**
 * Bidirectional Room row <-> canonical group-value mappers for all 8 v1 synced entity types
 * (specs/device-sync.md Sections 5.2 and 5.6).
 *
 * Every `encode*` method omits null optional fields, converts coordinates to E7 integers, normalizes enums to
 * canonical `UPPER_SNAKE_CASE`, and preserves any unknown fields from [existingValue] verbatim.
 */
object SyncRecordMappers {
    private val LIFECYCLE_KEYS = setOf("deleted")
    private val LOCATION_KEYS = setOf(
        "label",
        "address",
        "latitudeE7",
        "longitudeE7",
        "osmType",
        "osmId",
        "source"
    )
    private val ENTRY_HEADER_KEYS = setOf("slot", "consumedAt", "localDate", "location", "createdAt")
    private val ITEM_FIELDS_KEYS = setOf("entryUuid", "position", "type", "origin", "description", "createdAt")
    private val ITEM_PHOTO_FIELDS_KEYS = setOf("itemUuid", "blobId", "position", "createdAt")
    private val SAVED_PLACE_FIELDS_KEYS = setOf(
        "label",
        "address",
        "latitudeE7",
        "longitudeE7",
        "osmType",
        "osmId",
        "createdAt"
    )
    private val PLANNED_ITEM_KEYS = setOf("uuid", "position", "type", "description")
    private val PLANNED_CONTENT_KEYS = setOf("batchId", "plannedDate", "slot", "plannedTime", "items", "createdAt")
    private val PLANNED_STATUS_KEYS = setOf("status", "loggedEntryUuid", "loggedAsPlanned")
    private val GOAL_DEFINITION_KEYS = setOf(
        "title",
        "motivationNote",
        "category",
        "operator",
        "targetCount",
        "targetUnit",
        "period",
        "originsCsv",
        "slotId",
        "maxDriftMinutes",
        "cutoffMinute",
        "maxWindowMinutes",
        "keyword",
        "itemTypeFilter",
        "requireFlag",
        "startDate",
        "endDate",
        "createdAt"
    )
    private val GOAL_STATE_KEYS = setOf("status", "pinnedToHome")
    private val ITEM_PLATE_OVERRIDE_KEYS = setOf("descriptionHash", "spansJson", "source")
    private val PHRASE_PLATE_OVERRIDE_KEYS = setOf("displayPhrase", "categoriesCsv")

    // ---- lifecycle ----

    fun encodeLifecycle(deleted: Boolean, existingValue: JsonObject? = null): JsonObject =
        CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf("deleted" to JsonPrimitive(deleted)),
            knownKeys = LIFECYCLE_KEYS
        )

    fun decodeLifecycleDeleted(value: JsonObject): Boolean? = value.optionalBoolean("deleted")

    // ---- ENTRY ----

    fun encodeEntryHeader(entry: EntryEntity, existingValue: JsonObject? = null): JsonObject {
        val existingLocation = existingValue?.get("location") as? JsonObject
        val locationObj = entry.locationLabel?.let { label ->
            CanonicalJson.mergePreservingUnknownFields(
                existing = existingLocation,
                knownFields = mapOf(
                    "label" to JsonPrimitive(label),
                    "address" to entry.locationAddress?.let(::JsonPrimitive),
                    "latitudeE7" to entry.locationLatitude?.let { JsonPrimitive(SyncCoordinates.toE7(it)) },
                    "longitudeE7" to entry.locationLongitude?.let { JsonPrimitive(SyncCoordinates.toE7(it)) },
                    "osmType" to entry.locationOsmType?.let(::JsonPrimitive),
                    "osmId" to entry.locationOsmId?.let(::JsonPrimitive),
                    "source" to JsonPrimitive(entry.locationSource ?: LocationSource.MANUAL.name)
                ),
                knownKeys = LOCATION_KEYS
            )
        }
        return CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "slot" to entry.slot?.let(::JsonPrimitive),
                "consumedAt" to JsonPrimitive(entry.consumedAt),
                "localDate" to JsonPrimitive(entry.localDate),
                "location" to locationObj,
                "createdAt" to JsonPrimitive(entry.createdAt)
            ),
            knownKeys = ENTRY_HEADER_KEYS
        )
    }

    fun decodeEntryHeader(value: JsonObject): SyncDecodeResult<EntryHeaderPayload> {
        val slot = when (val rawSlot = value.optionalString("slot")) {
            null -> null

            else -> enumValueOrNull<EntrySlot>(rawSlot)
                ?: return SyncDecodeResult.Unsupported("Unknown ENTRY slot '$rawSlot'")
        }
        val consumedAt = value.optionalLong("consumedAt")
            ?: return SyncDecodeResult.Unsupported("ENTRY header missing consumedAt")
        val localDate = value.optionalString("localDate")?.takeIf(::isValidIsoDate)
            ?: return SyncDecodeResult.Unsupported("ENTRY header missing valid localDate")
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("ENTRY header missing createdAt")

        val location = when (val locElement = value["location"]) {
            null -> null

            is JsonObject -> when (val decoded = decodeLocation(locElement)) {
                is SyncDecodeResult.Ok -> decoded.value
                is SyncDecodeResult.Unsupported -> return decoded
            }

            else -> return SyncDecodeResult.Unsupported("ENTRY location must be an object")
        }

        return SyncDecodeResult.Ok(
            EntryHeaderPayload(
                slot = slot,
                consumedAt = consumedAt,
                localDate = localDate,
                location = location,
                createdAt = createdAt
            )
        )
    }

    private fun decodeLocation(obj: JsonObject): SyncDecodeResult<SyncLocationPayload> {
        val label = obj.optionalString("label")
            ?: return SyncDecodeResult.Unsupported("Location missing label")
        val sourceRaw = obj.optionalString("source")
            ?: return SyncDecodeResult.Unsupported("Location missing source")
        val source = enumValueOrNull<LocationSource>(sourceRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown LocationSource '$sourceRaw'")
        val osmType = when (val rawOsm = obj.optionalString("osmType")) {
            null -> null

            else -> enumValueOrNull<OsmElementType>(rawOsm)
                ?: return SyncDecodeResult.Unsupported("Unknown OsmElementType '$rawOsm'")
        }
        return SyncDecodeResult.Ok(
            SyncLocationPayload(
                label = label,
                address = obj.optionalString("address"),
                latitudeE7 = obj.optionalLong("latitudeE7"),
                longitudeE7 = obj.optionalLong("longitudeE7"),
                osmType = osmType,
                osmId = obj.optionalLong("osmId"),
                source = source
            )
        )
    }

    // ---- ITEM ----

    fun encodeItemFields(item: ItemEntity, entryUuid: String, existingValue: JsonObject? = null): JsonObject =
        CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "entryUuid" to JsonPrimitive(entryUuid),
                "position" to JsonPrimitive(item.position),
                "type" to JsonPrimitive(item.type),
                "origin" to item.origin?.let(::JsonPrimitive),
                "description" to JsonPrimitive(item.description),
                "createdAt" to JsonPrimitive(item.createdAt)
            ),
            knownKeys = ITEM_FIELDS_KEYS
        )

    fun decodeItemFields(value: JsonObject): SyncDecodeResult<ItemFieldsPayload> {
        val entryUuid = value.optionalString("entryUuid")
            ?: return SyncDecodeResult.Unsupported("ITEM missing entryUuid")
        val position = value.optionalInt("position")
            ?: return SyncDecodeResult.Unsupported("ITEM missing position")
        val typeRaw = value.optionalString("type")
            ?: return SyncDecodeResult.Unsupported("ITEM missing type")
        val type = enumValueOrNull<ItemType>(typeRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown ItemType '$typeRaw'")
        val origin = when (val rawOrigin = value.optionalString("origin")) {
            null -> null

            else -> enumValueOrNull<Preparation>(rawOrigin)
                ?: return SyncDecodeResult.Unsupported("Unknown Preparation '$rawOrigin'")
        }
        val description = value.optionalString("description")
            ?: return SyncDecodeResult.Unsupported("ITEM missing description")
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("ITEM missing createdAt")

        return SyncDecodeResult.Ok(
            ItemFieldsPayload(
                entryUuid = entryUuid,
                position = position,
                type = type,
                origin = origin,
                description = description,
                createdAt = createdAt
            )
        )
    }

    // ---- ITEM_PHOTO ----

    fun encodeItemPhotoFields(
        photo: ItemPhotoEntity,
        itemUuid: String,
        blobId: String = requireNotNull(photo.blobId) { "ITEM_PHOTO requires a computed blobId" },
        existingValue: JsonObject? = null
    ): JsonObject {
        require(blobId.isNotBlank()) { "ITEM_PHOTO blobId must not be blank" }
        return CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "itemUuid" to JsonPrimitive(itemUuid),
                "blobId" to JsonPrimitive(blobId),
                "position" to JsonPrimitive(photo.position),
                "createdAt" to JsonPrimitive(photo.createdAt)
            ),
            knownKeys = ITEM_PHOTO_FIELDS_KEYS
        )
    }

    fun decodeItemPhotoFields(value: JsonObject): SyncDecodeResult<ItemPhotoFieldsPayload> {
        val itemUuid = value.optionalString("itemUuid")
            ?: return SyncDecodeResult.Unsupported("ITEM_PHOTO missing itemUuid")
        val blobId = value.optionalString("blobId")
            ?: return SyncDecodeResult.Unsupported("ITEM_PHOTO missing blobId")
        val position = value.optionalInt("position")
            ?: return SyncDecodeResult.Unsupported("ITEM_PHOTO missing position")
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("ITEM_PHOTO missing createdAt")

        return SyncDecodeResult.Ok(
            ItemPhotoFieldsPayload(
                itemUuid = itemUuid,
                blobId = blobId,
                position = position,
                createdAt = createdAt
            )
        )
    }

    // ---- SAVED_PLACE ----

    fun encodeSavedPlaceFields(place: SavedPlaceEntity, existingValue: JsonObject? = null): JsonObject =
        CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "label" to JsonPrimitive(place.label),
                "address" to place.address?.let(::JsonPrimitive),
                "latitudeE7" to place.latitude?.let { JsonPrimitive(SyncCoordinates.toE7(it)) },
                "longitudeE7" to place.longitude?.let { JsonPrimitive(SyncCoordinates.toE7(it)) },
                "osmType" to place.osmType?.let(::JsonPrimitive),
                "osmId" to place.osmId?.let(::JsonPrimitive),
                "createdAt" to JsonPrimitive(place.createdAt)
            ),
            knownKeys = SAVED_PLACE_FIELDS_KEYS
        )

    fun decodeSavedPlaceFields(value: JsonObject): SyncDecodeResult<SavedPlaceFieldsPayload> {
        val label = value.optionalString("label")
            ?: return SyncDecodeResult.Unsupported("SAVED_PLACE missing label")
        val osmType = when (val rawOsm = value.optionalString("osmType")) {
            null -> null

            else -> enumValueOrNull<OsmElementType>(rawOsm)
                ?: return SyncDecodeResult.Unsupported("Unknown OsmElementType '$rawOsm'")
        }
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("SAVED_PLACE missing createdAt")

        return SyncDecodeResult.Ok(
            SavedPlaceFieldsPayload(
                label = label,
                address = value.optionalString("address"),
                latitudeE7 = value.optionalLong("latitudeE7"),
                longitudeE7 = value.optionalLong("longitudeE7"),
                osmType = osmType,
                osmId = value.optionalLong("osmId"),
                createdAt = createdAt
            )
        )
    }

    // ---- PLANNED_ENTRY ----

    fun encodePlannedEntryContent(
        plan: PlannedEntryEntity,
        items: List<PlannedEntryItemEntity>,
        existingValue: JsonObject? = null
    ): JsonObject {
        val existingItemsByUuid = (existingValue?.get("items") as? JsonArray)
            ?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val uuid = obj.optionalString("uuid") ?: return@mapNotNull null
                uuid to obj
            }
            ?.toMap()
            .orEmpty()

        val encodedItems = items
            .sortedWith(compareBy<PlannedEntryItemEntity> { it.position }.thenBy { it.uuid })
            .map { item ->
                CanonicalJson.mergePreservingUnknownFields(
                    existing = existingItemsByUuid[item.uuid],
                    knownFields = mapOf(
                        "uuid" to JsonPrimitive(item.uuid),
                        "position" to JsonPrimitive(item.position),
                        "type" to JsonPrimitive(item.type),
                        "description" to JsonPrimitive(item.description)
                    ),
                    knownKeys = PLANNED_ITEM_KEYS
                )
            }

        return CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "batchId" to plan.batchId?.let(::JsonPrimitive),
                "plannedDate" to JsonPrimitive(plan.plannedDate),
                "slot" to JsonPrimitive(plan.slot),
                "plannedTime" to plan.plannedTime?.let(::JsonPrimitive),
                "items" to JsonArray(encodedItems),
                "createdAt" to JsonPrimitive(plan.createdAt)
            ),
            knownKeys = PLANNED_CONTENT_KEYS
        )
    }

    fun decodePlannedEntryContent(value: JsonObject): SyncDecodeResult<PlannedEntryContentPayload> {
        val plannedDate = value.optionalString("plannedDate")?.takeIf(::isValidIsoDate)
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing valid plannedDate")
        val slotRaw = value.optionalString("slot")
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing slot")
        val slot = enumValueOrNull<EntrySlot>(slotRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown PLANNED_ENTRY slot '$slotRaw'")
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing createdAt")
        val itemsArray = value["items"] as? JsonArray
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing items array")

        val decodedItems = ArrayList<PlannedItemPayload>(itemsArray.size)
        for (element in itemsArray) {
            val itemObj = element as? JsonObject
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item must be an object")
            val uuid = itemObj.optionalString("uuid")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing uuid")
            val position = itemObj.optionalInt("position")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing position")
            val typeRaw = itemObj.optionalString("type")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing type")
            val type = enumValueOrNull<ItemType>(typeRaw)
                ?: return SyncDecodeResult.Unsupported("Unknown PLANNED_ENTRY item type '$typeRaw'")
            val description = itemObj.optionalString("description")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing description")
            decodedItems += PlannedItemPayload(
                uuid = uuid,
                position = position,
                type = type,
                description = description
            )
        }

        return SyncDecodeResult.Ok(
            PlannedEntryContentPayload(
                batchId = value.optionalString("batchId"),
                plannedDate = plannedDate,
                slot = slot,
                plannedTime = value.optionalString("plannedTime"),
                items = decodedItems,
                createdAt = createdAt
            )
        )
    }

    fun encodePlannedEntryStatus(
        plan: PlannedEntryEntity,
        loggedEntryUuid: String?,
        existingValue: JsonObject? = null
    ): JsonObject = CanonicalJson.mergePreservingUnknownFields(
        existing = existingValue,
        knownFields = mapOf(
            "status" to JsonPrimitive(plan.status),
            "loggedEntryUuid" to loggedEntryUuid?.let(::JsonPrimitive),
            "loggedAsPlanned" to plan.loggedAsPlanned?.let(::JsonPrimitive)
        ),
        knownKeys = PLANNED_STATUS_KEYS
    )

    fun decodePlannedEntryStatus(value: JsonObject): SyncDecodeResult<PlannedEntryStatusPayload> {
        val statusRaw = value.optionalString("status")
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY status missing")
        val status = enumValueOrNull<PlannedEntryStatus>(statusRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown PlannedEntryStatus '$statusRaw'")
        return SyncDecodeResult.Ok(
            PlannedEntryStatusPayload(
                status = status,
                loggedEntryUuid = value.optionalString("loggedEntryUuid"),
                loggedAsPlanned = value.optionalBoolean("loggedAsPlanned")
            )
        )
    }

    fun toPlannedEntryEntities(
        uuid: String,
        content: PlannedEntryContentPayload,
        status: PlannedEntryStatusPayload,
        loggedEntryId: Long?,
        updatedAt: Long,
        id: Long = 0L
    ): Pair<PlannedEntryEntity, List<PlannedEntryItemEntity>> {
        val entity = PlannedEntryEntity(
            id = id,
            uuid = uuid,
            batchId = content.batchId,
            plannedDate = content.plannedDate,
            slot = content.slot.name,
            plannedTime = content.plannedTime,
            status = status.status.name,
            loggedEntryId = loggedEntryId,
            loggedAsPlanned = status.loggedAsPlanned,
            createdAt = content.createdAt,
            updatedAt = updatedAt
        )
        val itemEntities = content.items
            .sortedWith(compareBy<PlannedItemPayload> { it.position }.thenBy { it.uuid })
            .mapIndexed { compactedPos, item -> item.toEntity(plannedEntryId = id, position = compactedPos) }
        return entity to itemEntities
    }

    // ---- GOAL ----

    fun encodeGoalDefinition(goal: GoalEntity, existingValue: JsonObject? = null): JsonObject {
        val canonicalCategory = if (goal.category == "ORIGIN") GoalCategory.PREPARATION.name else goal.category
        return CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "title" to JsonPrimitive(goal.title),
                "motivationNote" to goal.motivationNote?.let(::JsonPrimitive),
                "category" to JsonPrimitive(canonicalCategory),
                "operator" to JsonPrimitive(goal.operator),
                "targetCount" to JsonPrimitive(goal.targetCount),
                "targetUnit" to JsonPrimitive(goal.targetUnit),
                "period" to JsonPrimitive(goal.period),
                "originsCsv" to goal.originsCsv?.let(::JsonPrimitive),
                "slotId" to goal.slotId?.let(::JsonPrimitive),
                "maxDriftMinutes" to goal.maxDriftMinutes?.let(::JsonPrimitive),
                "cutoffMinute" to goal.cutoffMinute?.let(::JsonPrimitive),
                "maxWindowMinutes" to goal.maxWindowMinutes?.let(::JsonPrimitive),
                "keyword" to goal.keyword?.let(::JsonPrimitive),
                "itemTypeFilter" to goal.itemTypeFilter?.let(::JsonPrimitive),
                "requireFlag" to JsonPrimitive(goal.requireFlag),
                "startDate" to JsonPrimitive(goal.startDate),
                "endDate" to goal.endDate?.let(::JsonPrimitive),
                "createdAt" to JsonPrimitive(goal.createdAt)
            ),
            knownKeys = GOAL_DEFINITION_KEYS
        )
    }

    fun decodeGoalDefinition(value: JsonObject): SyncDecodeResult<GoalDefinitionPayload> {
        val title = value.optionalString("title")
            ?: return SyncDecodeResult.Unsupported("GOAL missing title")
        val categoryRaw = value.optionalString("category")
            ?: return SyncDecodeResult.Unsupported("GOAL missing category")
        val category = if (categoryRaw == "ORIGIN") {
            GoalCategory.PREPARATION
        } else {
            enumValueOrNull<GoalCategory>(categoryRaw)
                ?: return SyncDecodeResult.Unsupported("Unknown GoalCategory '$categoryRaw'")
        }
        val operatorRaw = value.optionalString("operator")
            ?: return SyncDecodeResult.Unsupported("GOAL missing operator")
        val operator = enumValueOrNull<GoalOperator>(operatorRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalOperator '$operatorRaw'")
        val targetCount = value.optionalInt("targetCount")
            ?: return SyncDecodeResult.Unsupported("GOAL missing targetCount")
        val targetUnitRaw = value.optionalString("targetUnit")
            ?: return SyncDecodeResult.Unsupported("GOAL missing targetUnit")
        val targetUnit = enumValueOrNull<GoalTargetUnit>(targetUnitRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalTargetUnit '$targetUnitRaw'")
        val periodRaw = value.optionalString("period")
            ?: return SyncDecodeResult.Unsupported("GOAL missing period")
        val period = enumValueOrNull<GoalPeriod>(periodRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalPeriod '$periodRaw'")

        val originsCsv = value.optionalString("originsCsv")
        if (originsCsv != null) {
            for (token in originsCsv.split(',')) {
                val trimmed = token.trim()
                if (trimmed.isNotEmpty() && enumValueOrNull<Preparation>(trimmed) == null) {
                    return SyncDecodeResult.Unsupported("Unknown Preparation '$trimmed' in GOAL originsCsv")
                }
            }
        }
        val slotId = when (val rawSlot = value.optionalString("slotId")) {
            null -> null

            else -> enumValueOrNull<EntrySlot>(rawSlot)
                ?: return SyncDecodeResult.Unsupported("Unknown EntrySlot '$rawSlot' in GOAL")
        }
        val itemTypeFilter = when (val rawFilter = value.optionalString("itemTypeFilter")) {
            null -> null

            else -> enumValueOrNull<ItemType>(rawFilter)
                ?: return SyncDecodeResult.Unsupported("Unknown ItemType '$rawFilter' in GOAL")
        }
        val requireFlag = value.optionalBoolean("requireFlag")
            ?: return SyncDecodeResult.Unsupported("GOAL missing requireFlag")
        val startDate = value.optionalString("startDate")?.takeIf(::isValidIsoDate)
            ?: return SyncDecodeResult.Unsupported("GOAL missing valid startDate")
        val endDate = when (val rawEnd = value.optionalString("endDate")) {
            null -> null

            else -> rawEnd.takeIf(::isValidIsoDate)
                ?: return SyncDecodeResult.Unsupported("GOAL has invalid endDate '$rawEnd'")
        }
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("GOAL missing createdAt")

        return SyncDecodeResult.Ok(
            GoalDefinitionPayload(
                title = title,
                motivationNote = value.optionalString("motivationNote"),
                category = category,
                operator = operator,
                targetCount = targetCount,
                targetUnit = targetUnit,
                period = period,
                originsCsv = originsCsv,
                slotId = slotId,
                maxDriftMinutes = value.optionalInt("maxDriftMinutes"),
                cutoffMinute = value.optionalInt("cutoffMinute"),
                maxWindowMinutes = value.optionalInt("maxWindowMinutes"),
                keyword = value.optionalString("keyword"),
                itemTypeFilter = itemTypeFilter,
                requireFlag = requireFlag,
                startDate = startDate,
                endDate = endDate,
                createdAt = createdAt
            )
        )
    }

    fun encodeGoalState(goal: GoalEntity, existingValue: JsonObject? = null): JsonObject =
        CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "status" to JsonPrimitive(goal.status),
                "pinnedToHome" to JsonPrimitive(goal.pinnedToHome)
            ),
            knownKeys = GOAL_STATE_KEYS
        )

    fun decodeGoalState(value: JsonObject): SyncDecodeResult<GoalStatePayload> {
        val statusRaw = value.optionalString("status")
            ?: return SyncDecodeResult.Unsupported("GOAL state missing status")
        val status = enumValueOrNull<GoalStatus>(statusRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalStatus '$statusRaw'")
        val pinnedToHome = value.optionalBoolean("pinnedToHome")
            ?: return SyncDecodeResult.Unsupported("GOAL state missing pinnedToHome")
        return SyncDecodeResult.Ok(GoalStatePayload(status = status, pinnedToHome = pinnedToHome))
    }

    fun toGoalEntity(
        uuid: String,
        definition: GoalDefinitionPayload,
        state: GoalStatePayload,
        updatedAt: Long,
        id: Long = 0L
    ): GoalEntity = GoalEntity(
        id = id,
        uuid = uuid,
        title = definition.title,
        motivationNote = definition.motivationNote,
        category = definition.category.name,
        operator = definition.operator.name,
        targetCount = definition.targetCount,
        targetUnit = definition.targetUnit.name,
        period = definition.period.name,
        originsCsv = definition.originsCsv,
        slotId = definition.slotId?.name,
        maxDriftMinutes = definition.maxDriftMinutes,
        cutoffMinute = definition.cutoffMinute,
        maxWindowMinutes = definition.maxWindowMinutes,
        keyword = definition.keyword,
        itemTypeFilter = definition.itemTypeFilter?.name,
        requireFlag = definition.requireFlag,
        startDate = definition.startDate,
        endDate = definition.endDate,
        status = state.status.name,
        pinnedToHome = state.pinnedToHome,
        createdAt = definition.createdAt,
        updatedAt = updatedAt
    )

    // ---- ITEM_PLATE_OVERRIDE ----

    fun encodeItemPlateOverrideFields(
        override: ItemPlateOverrideEntity,
        existingValue: JsonObject? = null
    ): JsonObject = CanonicalJson.mergePreservingUnknownFields(
        existing = existingValue,
        knownFields = mapOf(
            "descriptionHash" to JsonPrimitive(override.descriptionHash),
            "spansJson" to JsonPrimitive(override.spansJson),
            "source" to JsonPrimitive(override.source)
        ),
        knownKeys = ITEM_PLATE_OVERRIDE_KEYS
    )

    fun decodeItemPlateOverrideFields(value: JsonObject): SyncDecodeResult<ItemPlateOverrideFieldsPayload> {
        val descriptionHash = value.optionalString("descriptionHash")
            ?: return SyncDecodeResult.Unsupported("ITEM_PLATE_OVERRIDE missing descriptionHash")
        val spansJson = value.optionalString("spansJson")
            ?: return SyncDecodeResult.Unsupported("ITEM_PLATE_OVERRIDE missing spansJson")
        val sourceRaw = value.optionalString("source")
            ?: return SyncDecodeResult.Unsupported("ITEM_PLATE_OVERRIDE missing source")
        val source = enumValueOrNull<ParseSource>(sourceRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown ParseSource '$sourceRaw'")
        return SyncDecodeResult.Ok(
            ItemPlateOverrideFieldsPayload(
                descriptionHash = descriptionHash,
                spansJson = spansJson,
                source = source
            )
        )
    }

    // ---- PHRASE_PLATE_OVERRIDE ----

    fun encodePhrasePlateOverrideFields(
        override: PhrasePlateOverrideEntity,
        existingValue: JsonObject? = null
    ): JsonObject = CanonicalJson.mergePreservingUnknownFields(
        existing = existingValue,
        knownFields = mapOf(
            "displayPhrase" to JsonPrimitive(override.displayPhrase),
            "categoriesCsv" to JsonPrimitive(override.categoriesCsv)
        ),
        knownKeys = PHRASE_PLATE_OVERRIDE_KEYS
    )

    fun decodePhrasePlateOverrideFields(value: JsonObject): SyncDecodeResult<PhrasePlateOverrideFieldsPayload> {
        val displayPhrase = value.optionalString("displayPhrase")
            ?: return SyncDecodeResult.Unsupported("PHRASE_PLATE_OVERRIDE missing displayPhrase")
        val categoriesCsv = value.optionalString("categoriesCsv")
            ?: return SyncDecodeResult.Unsupported("PHRASE_PLATE_OVERRIDE missing categoriesCsv")
        for (token in categoriesCsv.split(',')) {
            val trimmed = token.trim()
            if (trimmed.isNotEmpty() && enumValueOrNull<PlateCategory>(trimmed) == null) {
                return SyncDecodeResult.Unsupported("Unknown PlateCategory '$trimmed'")
            }
        }
        return SyncDecodeResult.Ok(
            PhrasePlateOverrideFieldsPayload(
                displayPhrase = displayPhrase,
                categoriesCsv = categoriesCsv
            )
        )
    }

    private inline fun <reified E : Enum<E>> enumValueOrNull(raw: String): E? =
        enumValues<E>().firstOrNull { it.name == raw }

    private fun isValidIsoDate(raw: String): Boolean = try {
        LocalDate.parse(raw).toString() == raw
    } catch (_: Exception) {
        false
    }
}

private fun JsonObject.optionalString(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.content else null
}

private fun JsonObject.optionalLong(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (!primitive.isString) primitive.longOrNull else null
}

private fun JsonObject.optionalInt(key: String): Int? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (!primitive.isString) primitive.intOrNull else null
}

private fun JsonObject.optionalBoolean(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (!primitive.isString) primitive.booleanOrNull else null
}
