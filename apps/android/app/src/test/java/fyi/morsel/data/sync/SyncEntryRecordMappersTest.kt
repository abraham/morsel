package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.Preparation
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.SavedPlaceEntity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEntryRecordMappersTest {
    private val entryUuid = "550e8400-e29b-41d4-a716-446655440000"
    private val itemUuid = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"
    private val photoUuid = "f47ac10b-58cc-4372-a567-0e02b2c3d479"

    @Test
    fun entryHeader_preservesUnknownLocationFieldsAndRejectsInvalidDatesOrEnums() {
        val entry = EntryEntity(
            uuid = entryUuid,
            slot = EntrySlot.BREAKFAST.name,
            consumedAt = 1_750_000_000_000L,
            localDate = "2026-11-28",
            locationLabel = "Tartine",
            locationLatitude = 37.7614205,
            locationLongitude = -122.4241095,
            locationOsmType = OsmElementType.NODE.name,
            locationOsmId = 123L,
            locationSource = LocationSource.OSM_SEARCH.name,
            createdAt = 1_750_000_000_000L,
            updatedAt = 1_750_000_000_000L
        )
        val existing = JsonObject(
            mapOf(
                "futureHeaderField" to JsonPrimitive("keep-me"),
                "location" to JsonObject(mapOf("futureLocField" to JsonPrimitive(42)))
            )
        )
        val encoded = SyncEntryRecordMappers.encodeEntryHeader(entry, existingValue = existing)
        assertEquals(JsonPrimitive("keep-me"), encoded["futureHeaderField"])
        assertEquals(JsonPrimitive(42), (encoded["location"] as JsonObject)["futureLocField"])

        val invalidDate = JsonObject(encoded + ("localDate" to JsonPrimitive("2026-02-30")))
        assertTrue(SyncEntryRecordMappers.decodeEntryHeader(invalidDate) is SyncDecodeResult.Unsupported)

        val invalidSlot = JsonObject(encoded + ("slot" to JsonPrimitive("ELEVENSES")))
        assertTrue(SyncEntryRecordMappers.decodeEntryHeader(invalidSlot) is SyncDecodeResult.Unsupported)

        val invalidLocationType = JsonObject(encoded + ("location" to JsonPrimitive("not-an-object")))
        assertTrue(SyncEntryRecordMappers.decodeEntryHeader(invalidLocationType) is SyncDecodeResult.Unsupported)
    }

    @Test
    fun itemAndPhotoMappers_validateEnumsAndBlankBlobIds() {
        val item = ItemEntity(
            uuid = itemUuid,
            entryId = 1L,
            position = 0,
            type = ItemType.DRINK.name,
            origin = Preparation.PRE_MADE.name,
            description = "Matcha",
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        val encodedItem = SyncEntryRecordMappers.encodeItemFields(item, entryUuid)
        val decodedItem = (SyncEntryRecordMappers.decodeItemFields(encodedItem) as SyncDecodeResult.Ok).value
        assertEquals(ItemType.DRINK, decodedItem.type)
        assertEquals(Preparation.PRE_MADE, decodedItem.origin)

        val badOrigin = JsonObject(encodedItem + ("origin" to JsonPrimitive("FORAGED")))
        assertTrue(SyncEntryRecordMappers.decodeItemFields(badOrigin) is SyncDecodeResult.Unsupported)

        val photo = ItemPhotoEntity(
            uuid = photoUuid,
            itemId = 1L,
            fileName = "photo.jpg",
            blobId = "   ",
            position = 0,
            createdAt = 1_000L
        )
        val threw = runCatching { SyncEntryRecordMappers.encodeItemPhotoFields(photo, itemUuid) }.isFailure
        assertTrue(threw)
    }

    @Test
    fun savedPlaceMapper_convertsCoordinatesToE7AndRejectsUnknownOsmType() {
        val place = SavedPlaceEntity(
            uuid = "123e4567-e89b-42d3-a456-426614174000",
            label = "Home",
            address = "123 Main St",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.WAY.name,
            osmId = 999L,
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        val encoded = SyncEntryRecordMappers.encodeSavedPlaceFields(place)
        val decoded = (SyncEntryRecordMappers.decodeSavedPlaceFields(encoded) as SyncDecodeResult.Ok).value
        assertEquals(377_564_500L, decoded.latitudeE7)
        assertEquals(-1_224_214_200L, decoded.longitudeE7)
        assertEquals(OsmElementType.WAY, decoded.osmType)

        val badOsm = JsonObject(encoded + ("osmType" to JsonPrimitive("FUTURE_OSM")))
        assertTrue(SyncEntryRecordMappers.decodeSavedPlaceFields(badOsm) is SyncDecodeResult.Unsupported)
    }
}
