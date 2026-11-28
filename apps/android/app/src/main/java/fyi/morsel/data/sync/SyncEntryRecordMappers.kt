package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.Preparation
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.SavedMealEntity
import fyi.morsel.data.db.SavedPlaceEntity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object SyncEntryRecordMappers {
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
    private val SAVED_MEAL_FIELDS_KEYS = setOf(
        "normalizedKey",
        "name",
        "description",
        "isFavorite",
        "defaultSlot",
        "defaultPreparation",
        "createdAt"
    )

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

            else -> syncEnumValueOrNull<EntrySlot>(rawSlot)
                ?: return SyncDecodeResult.Unsupported("Unknown ENTRY slot '$rawSlot'")
        }
        val consumedAt = value.optionalLong("consumedAt")
            ?: return SyncDecodeResult.Unsupported("ENTRY header missing consumedAt")
        val localDate = value.optionalString("localDate")?.takeIf(::isValidSyncIsoDate)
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
        val source = syncEnumValueOrNull<LocationSource>(sourceRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown LocationSource '$sourceRaw'")
        val osmType = when (val rawOsm = obj.optionalString("osmType")) {
            null -> null

            else -> syncEnumValueOrNull<OsmElementType>(rawOsm)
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
        val type = syncEnumValueOrNull<ItemType>(typeRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown ItemType '$typeRaw'")
        val origin = when (val rawOrigin = value.optionalString("origin")) {
            null -> null

            else -> syncEnumValueOrNull<Preparation>(rawOrigin)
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

            else -> syncEnumValueOrNull<OsmElementType>(rawOsm)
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

    // ---- SAVED_MEAL ----

    fun encodeSavedMealFields(meal: SavedMealEntity, existingValue: JsonObject? = null): JsonObject =
        CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "normalizedKey" to JsonPrimitive(meal.normalizedKey),
                "name" to meal.name?.let(::JsonPrimitive),
                "description" to JsonPrimitive(meal.description),
                "isFavorite" to JsonPrimitive(meal.isFavorite),
                "defaultSlot" to meal.defaultSlot?.let(::JsonPrimitive),
                "defaultPreparation" to meal.defaultPreparation?.let(::JsonPrimitive),
                "createdAt" to JsonPrimitive(meal.createdAt)
            ),
            knownKeys = SAVED_MEAL_FIELDS_KEYS
        )

    fun decodeSavedMealFields(value: JsonObject): SyncDecodeResult<SavedMealFieldsPayload> {
        val normalizedKey = value.optionalString("normalizedKey")?.takeIf { it.isNotBlank() }
            ?: return SyncDecodeResult.Unsupported("SAVED_MEAL missing normalizedKey")
        val description = value.optionalString("description")?.takeIf { it.isNotBlank() }
            ?: return SyncDecodeResult.Unsupported("SAVED_MEAL missing description")
        val isFavorite = value.optionalBoolean("isFavorite")
            ?: return SyncDecodeResult.Unsupported("SAVED_MEAL missing isFavorite")
        val defaultSlot = when (val rawSlot = value.optionalString("defaultSlot")) {
            null -> null

            else -> syncEnumValueOrNull<EntrySlot>(rawSlot)
                ?: return SyncDecodeResult.Unsupported("Unknown EntrySlot '$rawSlot'")
        }
        val defaultPreparation = when (val rawPrep = value.optionalString("defaultPreparation")) {
            null -> null

            else -> syncEnumValueOrNull<Preparation>(rawPrep)
                ?: return SyncDecodeResult.Unsupported("Unknown Preparation '$rawPrep'")
        }
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("SAVED_MEAL missing createdAt")

        return SyncDecodeResult.Ok(
            SavedMealFieldsPayload(
                normalizedKey = normalizedKey,
                name = value.optionalString("name"),
                description = description,
                isFavorite = isFavorite,
                defaultSlot = defaultSlot,
                defaultPreparation = defaultPreparation,
                createdAt = createdAt
            )
        )
    }
}
