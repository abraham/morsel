package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.SavedMealEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit

/**
 * Result of decoding a sync group's canonical [kotlinx.serialization.json.JsonObject] into a typed payload.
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

data class SavedMealFieldsPayload(
    val normalizedKey: String,
    val name: String?,
    val description: String,
    val isFavorite: Boolean,
    val defaultSlot: EntrySlot?,
    val defaultPreparation: Preparation?,
    val createdAt: Long
) {
    fun toEntity(
        uuid: String,
        updatedAt: Long,
        id: Long = 0L,
        isFavoriteOverride: Boolean = isFavorite
    ): SavedMealEntity = SavedMealEntity(
        id = id,
        uuid = uuid,
        normalizedKey = normalizedKey,
        name = name,
        description = description,
        isFavorite = isFavoriteOverride,
        defaultSlot = defaultSlot?.name,
        defaultPreparation = defaultPreparation?.name,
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
