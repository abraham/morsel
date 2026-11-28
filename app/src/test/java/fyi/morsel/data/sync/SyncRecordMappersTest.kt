package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParseSource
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncRecordMappersTest {
    private val entryUuid = "550e8400-e29b-41d4-a716-446655440000"
    private val itemUuid = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"
    private val photoUuid = "f47ac10b-58cc-4372-a567-0e02b2c3d479"
    private val placeUuid = "123e4567-e89b-42d3-a456-426614174000"
    private val planUuid = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val planItem1Uuid = "11111111-2222-4333-8444-555555555551"
    private val planItem2Uuid = "11111111-2222-4333-8444-555555555552"
    private val goalUuid = "22222222-3333-4444-8555-666666666666"
    private val batchUuid = "33333333-4444-4555-8666-777777777777"
    private val hlc = "000001a2191e561e.00000000.9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"

    @Test
    fun entryHeader_roundTripProducesIdenticalCanonicalBytesAndOmitsNulls() {
        val fullEntry = EntryEntity(
            id = 42L,
            uuid = entryUuid,
            slot = EntrySlot.DINNER.name,
            consumedAt = 1_795_717_748_254L,
            localDate = "2026-11-27",
            locationLabel = "Tartine",
            locationAddress = "600 Guerrero St",
            locationLatitude = 37.7614205,
            locationLongitude = -122.4241095,
            locationOsmType = OsmElementType.NODE.name,
            locationOsmId = 123456L,
            locationSource = LocationSource.OSM_SEARCH.name,
            createdAt = 1_795_717_740_000L,
            updatedAt = 1_795_717_750_000L
        )

        val encoded1 = SyncRecordMappers.encodeEntryHeader(fullEntry)
        val canonical1 = CanonicalJson.encodeToString(encoded1)
        val decoded = (SyncRecordMappers.decodeEntryHeader(encoded1) as SyncDecodeResult.Ok).value
        assertEquals(377_614_205L, decoded.location!!.latitudeE7)
        assertEquals(-1_224_241_095L, decoded.location.longitudeE7)

        val projected = decoded.toEntity(uuid = entryUuid, updatedAt = 1_795_717_799_999L, id = 99L)
        val encoded2 = SyncRecordMappers.encodeEntryHeader(projected)
        assertEquals(canonical1, CanonicalJson.encodeToString(encoded2))

        // Minimal entry with null slot and null location omits both optional fields.
        val minimalEntry = EntryEntity(
            uuid = entryUuid,
            slot = null,
            consumedAt = 1_795_717_748_254L,
            localDate = "2026-11-27",
            createdAt = 1_795_717_740_000L,
            updatedAt = 1_795_717_740_000L
        )
        val minimalEncoded = SyncRecordMappers.encodeEntryHeader(minimalEntry)
        assertFalse(minimalEncoded.containsKey("slot"))
        assertFalse(minimalEncoded.containsKey("location"))
        val minimalDecoded = (SyncRecordMappers.decodeEntryHeader(minimalEncoded) as SyncDecodeResult.Ok).value
        assertEquals(
            CanonicalJson.encodeToString(minimalEncoded),
            CanonicalJson.encodeToString(SyncRecordMappers.encodeEntryHeader(minimalDecoded.toEntity(entryUuid, 1L)))
        )
    }

    @Test
    fun itemAndItemPhoto_roundTripProducesIdenticalCanonicalBytes() {
        val item = ItemEntity(
            id = 10L,
            uuid = itemUuid,
            entryId = 42L,
            position = 1,
            type = ItemType.FOOD.name,
            origin = Preparation.HOMEMADE.name,
            description = "Lentil soup",
            createdAt = 1_795_717_740_000L,
            updatedAt = 1_795_717_745_000L
        )
        val itemEncoded1 = SyncRecordMappers.encodeItemFields(item, entryUuid)
        val itemDecoded = (SyncRecordMappers.decodeItemFields(itemEncoded1) as SyncDecodeResult.Ok).value
        val itemProjected = itemDecoded.toEntity(uuid = itemUuid, entryId = 999L, updatedAt = 1_795_717_800_000L)
        assertEquals(
            CanonicalJson.encodeToString(itemEncoded1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodeItemFields(itemProjected, entryUuid))
        )

        val blobId = "a".repeat(64)
        val photo = ItemPhotoEntity(
            id = 5L,
            uuid = photoUuid,
            itemId = 10L,
            fileName = "local-uuid.enc",
            blobId = blobId,
            position = 0,
            createdAt = 1_795_717_740_000L
        )
        val photoEncoded1 = SyncRecordMappers.encodeItemPhotoFields(photo, itemUuid)
        assertFalse(photoEncoded1.containsKey("fileName"))
        val photoDecoded = (SyncRecordMappers.decodeItemPhotoFields(photoEncoded1) as SyncDecodeResult.Ok).value
        val photoProjected = photoDecoded.toEntity(uuid = photoUuid, itemId = 777L, fileName = null)
        assertEquals(
            CanonicalJson.encodeToString(photoEncoded1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodeItemPhotoFields(photoProjected, itemUuid))
        )
    }

    @Test
    fun savedPlace_roundTripProducesIdenticalCanonicalBytesWithE7Coordinates() {
        val place = SavedPlaceEntity(
            id = 3L,
            uuid = placeUuid,
            label = "Ritual Coffee",
            address = "1026 Valencia St",
            latitude = 37.75645005, // rounds half away from zero -> 377564501
            longitude = -122.42142005, // rounds half away from zero -> -1224214201
            osmType = OsmElementType.WAY.name,
            osmId = 98765L,
            createdAt = 1_795_717_700_000L,
            updatedAt = 1_795_717_710_000L
        )
        val encoded1 = SyncRecordMappers.encodeSavedPlaceFields(place)
        val decoded = (SyncRecordMappers.decodeSavedPlaceFields(encoded1) as SyncDecodeResult.Ok).value
        assertEquals(377_564_501L, decoded.latitudeE7)
        assertEquals(-1_224_214_201L, decoded.longitudeE7)

        val projected = decoded.toEntity(uuid = placeUuid, updatedAt = 1_795_717_999_000L)
        val encoded2 = SyncRecordMappers.encodeSavedPlaceFields(projected)
        assertEquals(CanonicalJson.encodeToString(encoded1), CanonicalJson.encodeToString(encoded2))
    }

    @Test
    fun plannedEntry_roundTripsContentAndStatusIndependently() {
        val plan = PlannedEntryEntity(
            id = 7L,
            uuid = planUuid,
            batchId = batchUuid,
            plannedDate = "2026-11-28",
            slot = EntrySlot.BREAKFAST.name,
            plannedTime = "08:15",
            status = PlannedEntryStatus.LOGGED.name,
            loggedEntryId = 42L,
            loggedAsPlanned = true,
            createdAt = 1_795_717_000_000L,
            updatedAt = 1_795_717_500_000L
        )
        val items = listOf(
            PlannedEntryItemEntity(
                id = 2L,
                uuid = planItem2Uuid,
                plannedEntryId = 7L,
                position = 1,
                type = ItemType.DRINK.name,
                description = "Black coffee"
            ),
            PlannedEntryItemEntity(
                id = 1L,
                uuid = planItem1Uuid,
                plannedEntryId = 7L,
                position = 0,
                type = ItemType.FOOD.name,
                description = "Oatmeal"
            )
        )

        val content1 = SyncRecordMappers.encodePlannedEntryContent(plan, items)
        val status1 = SyncRecordMappers.encodePlannedEntryStatus(plan, loggedEntryUuid = entryUuid)
        val decodedContent = (SyncRecordMappers.decodePlannedEntryContent(content1) as SyncDecodeResult.Ok).value
        val decodedStatus = (SyncRecordMappers.decodePlannedEntryStatus(status1) as SyncDecodeResult.Ok).value
        assertEquals(listOf(planItem1Uuid, planItem2Uuid), decodedContent.items.map { it.uuid })

        val (projectedPlan, projectedItems) = SyncRecordMappers.toPlannedEntryEntities(
            uuid = planUuid,
            content = decodedContent,
            status = decodedStatus,
            loggedEntryId = 99L,
            updatedAt = 1_795_717_999_000L
        )
        assertEquals(
            CanonicalJson.encodeToString(content1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodePlannedEntryContent(projectedPlan, projectedItems))
        )
        assertEquals(
            CanonicalJson.encodeToString(status1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodePlannedEntryStatus(projectedPlan, entryUuid))
        )
    }

    @Test
    fun goal_roundTripsDefinitionAndStateAndNormalizesLegacyOriginCategory() {
        val goal = GoalEntity(
            id = 4L,
            uuid = goalUuid,
            title = "Cook at home 5 times/week",
            motivationNote = "Save money",
            category = "ORIGIN", // legacy DB value normalizes to PREPARATION
            operator = GoalOperator.AT_LEAST.name,
            targetCount = 5,
            targetUnit = GoalTargetUnit.ENTRIES.name,
            period = GoalPeriod.WEEKLY.name,
            originsCsv = "${Preparation.HOMEMADE.name}",
            slotId = EntrySlot.DINNER.name,
            maxDriftMinutes = 30,
            cutoffMinute = 1260,
            maxWindowMinutes = 600,
            keyword = "salad",
            itemTypeFilter = ItemType.FOOD.name,
            requireFlag = true,
            startDate = "2026-11-22",
            endDate = "2026-12-20",
            status = GoalStatus.ACTIVE.name,
            pinnedToHome = true,
            createdAt = 1_795_700_000_000L,
            updatedAt = 1_795_710_000_000L
        )
        val def1 = SyncRecordMappers.encodeGoalDefinition(goal)
        val state1 = SyncRecordMappers.encodeGoalState(goal)
        assertEquals(JsonPrimitive(GoalCategory.PREPARATION.name), def1["category"])

        val decodedDef = (SyncRecordMappers.decodeGoalDefinition(def1) as SyncDecodeResult.Ok).value
        val decodedState = (SyncRecordMappers.decodeGoalState(state1) as SyncDecodeResult.Ok).value
        val projected = SyncRecordMappers.toGoalEntity(
            goalUuid,
            decodedDef,
            decodedState,
            updatedAt = 1_795_720_000_000L
        )

        assertEquals(
            CanonicalJson.encodeToString(def1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodeGoalDefinition(projected))
        )
        assertEquals(
            CanonicalJson.encodeToString(state1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodeGoalState(projected))
        )
    }

    @Test
    fun plateOverrides_roundTripAndParsePrefixedOverrideKeys() {
        val loggedKey = SyncOverrideKey.loggedItem(itemUuid)
        assertEquals("LOGGED_ITEM:$itemUuid", loggedKey.encode())
        assertEquals(loggedKey, SyncOverrideKey.parse(loggedKey.encode()))

        val plannedKey = SyncOverrideKey.plannedItem(planItem1Uuid)
        assertEquals("PLANNED_ITEM:$planItem1Uuid", plannedKey.encode())
        assertEquals(plannedKey, SyncOverrideKey.parse(plannedKey.encode()))

        assertNull(SyncOverrideKey.parse("UNKNOWN:$itemUuid"))
        assertNull(SyncOverrideKey.parse("LOGGED_ITEM:not-a-uuid"))
        assertNull(SyncOverrideKey.parse("LOGGED_ITEM:${itemUuid.uppercase()}"))

        val itemOverride = ItemPlateOverrideEntity(
            id = 11L,
            itemId = 10L,
            plannedItemId = null,
            descriptionHash = "deadbeef",
            spansJson = "[{\"start\":0,\"end\":4}]",
            source = ParseSource.USER_OVERRIDE.name,
            updatedAt = 1_795_717_000_000L
        )
        val itemOv1 = SyncRecordMappers.encodeItemPlateOverrideFields(itemOverride)
        val itemOvDecoded = (SyncRecordMappers.decodeItemPlateOverrideFields(itemOv1) as SyncDecodeResult.Ok).value
        val itemOvProjected = itemOvDecoded.toEntity(itemId = 55L, plannedItemId = null, updatedAt = 999L)
        assertEquals(
            CanonicalJson.encodeToString(itemOv1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodeItemPlateOverrideFields(itemOvProjected))
        )

        val phraseOverride = PhrasePlateOverrideEntity(
            normalizedPhrase = "acai bowl",
            displayPhrase = "Açaí bowl",
            categoriesCsv = "FRUITS,WHOLE_GRAINS",
            updatedAt = 1_795_717_000_000L
        )
        val phraseOv1 = SyncRecordMappers.encodePhrasePlateOverrideFields(phraseOverride)
        val phraseOvDecoded =
            (SyncRecordMappers.decodePhrasePlateOverrideFields(phraseOv1) as SyncDecodeResult.Ok).value
        val phraseOvProjected = phraseOvDecoded.toEntity("acai bowl", updatedAt = 999L)
        assertEquals(
            CanonicalJson.encodeToString(phraseOv1),
            CanonicalJson.encodeToString(SyncRecordMappers.encodePhrasePlateOverrideFields(phraseOvProjected))
        )
    }

    @Test
    fun forwardCompatibility_preservesUnknownFieldsAndFlagsUnknownEnumsWithoutCrashing() {
        val existingHeader = JsonObject(
            mapOf(
                "consumedAt" to JsonPrimitive(1000L),
                "localDate" to JsonPrimitive("2026-11-27"),
                "createdAt" to JsonPrimitive(1000L),
                "futureMood" to JsonPrimitive("HAPPY"),
                "location" to JsonObject(
                    mapOf(
                        "label" to JsonPrimitive("Old"),
                        "source" to JsonPrimitive("MANUAL"),
                        "futurePlaceTag" to JsonPrimitive("favorite")
                    )
                )
            )
        )
        val updatedEntry = EntryEntity(
            uuid = entryUuid,
            slot = EntrySlot.LUNCH.name,
            consumedAt = 2000L,
            localDate = "2026-11-27",
            locationLabel = "New",
            locationSource = LocationSource.MANUAL.name,
            createdAt = 1000L,
            updatedAt = 2000L
        )
        val rewritten = SyncRecordMappers.encodeEntryHeader(updatedEntry, existingValue = existingHeader)
        assertEquals(JsonPrimitive("HAPPY"), rewritten["futureMood"])
        assertEquals(JsonPrimitive("favorite"), (rewritten["location"] as JsonObject)["futurePlaceTag"])

        // Unknown fields inside planned items are preserved by item UUID too.
        val existingPlanContent = JsonObject(
            mapOf(
                "plannedDate" to JsonPrimitive("2026-11-28"),
                "slot" to JsonPrimitive("BREAKFAST"),
                "createdAt" to JsonPrimitive(1000L),
                "futurePlanNote" to JsonPrimitive("prep Sunday"),
                "items" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "uuid" to JsonPrimitive(planItem1Uuid),
                                "position" to JsonPrimitive(0),
                                "type" to JsonPrimitive("FOOD"),
                                "description" to JsonPrimitive("Old"),
                                "futurePortion" to JsonPrimitive("large")
                            )
                        )
                    )
                )
            )
        )
        val rewrittenPlan = SyncRecordMappers.encodePlannedEntryContent(
            plan = PlannedEntryEntity(
                uuid = planUuid,
                plannedDate = "2026-11-28",
                slot = EntrySlot.BREAKFAST.name,
                createdAt = 1000L,
                updatedAt = 2000L
            ),
            items = listOf(
                PlannedEntryItemEntity(
                    uuid = planItem1Uuid,
                    plannedEntryId = 1L,
                    position = 0,
                    type = ItemType.FOOD.name,
                    description = "Oatmeal"
                )
            ),
            existingValue = existingPlanContent
        )
        assertEquals(JsonPrimitive("prep Sunday"), rewrittenPlan["futurePlanNote"])
        assertEquals(
            JsonPrimitive("large"),
            ((rewrittenPlan["items"] as JsonArray).single() as JsonObject)["futurePortion"]
        )

        // Unknown enum values decode as Unsupported rather than throwing.
        val futureSlotHeader = JsonObject(
            mapOf(
                "slot" to JsonPrimitive("MIDNIGHT_FEAST"),
                "consumedAt" to JsonPrimitive(1000L),
                "localDate" to JsonPrimitive("2026-11-27"),
                "createdAt" to JsonPrimitive(1000L)
            )
        )
        assertTrue(SyncRecordMappers.decodeEntryHeader(futureSlotHeader) is SyncDecodeResult.Unsupported)

        val futureCategoryPhrase = JsonObject(
            mapOf("displayPhrase" to JsonPrimitive("Kelp"), "categoriesCsv" to JsonPrimitive("SEA_VEGETABLES"))
        )
        assertTrue(
            SyncRecordMappers.decodePhrasePlateOverrideFields(futureCategoryPhrase) is SyncDecodeResult.Unsupported
        )
    }

    @Test
    fun indexKeys_extractParentAndGroupKeysDeterministically() {
        val entryRecord = SyncRecord(
            entityType = SyncEntityType.ENTRY.name,
            entityKey = entryUuid,
            groups = mapOf(
                SyncGroupNames.HEADER to SyncGroupRegister(
                    hlc,
                    SyncRecordMappers.encodeEntryHeader(
                        EntryEntity(
                            uuid = entryUuid,
                            slot = EntrySlot.LUNCH.name,
                            consumedAt = 1000L,
                            localDate = "2026-11-27",
                            createdAt = 1000L,
                            updatedAt = 1000L
                        )
                    )
                )
            )
        )
        assertNull(SyncRecordIndexKeys.parentKeyFor(entryRecord))
        assertEquals("ENTRY:2026-11-27|LUNCH", SyncRecordIndexKeys.groupKeyFor(entryRecord))

        val itemRecord = SyncRecord(
            entityType = SyncEntityType.ITEM.name,
            entityKey = itemUuid,
            groups = mapOf(
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    hlc,
                    SyncRecordMappers.encodeItemFields(
                        ItemEntity(
                            uuid = itemUuid,
                            entryId = 1L,
                            position = 0,
                            description = "Toast",
                            createdAt = 1000L,
                            updatedAt = 1000L
                        ),
                        entryUuid = entryUuid
                    )
                )
            )
        )
        assertEquals("ENTRY:$entryUuid", SyncRecordIndexKeys.parentKeyFor(itemRecord))
        assertNull(SyncRecordIndexKeys.groupKeyFor(itemRecord))

        val overrideKey = SyncOverrideKey.loggedItem(itemUuid).encode()
        val overrideRecord = SyncRecord(
            entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
            entityKey = overrideKey,
            groups = mapOf(SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false)))
        )
        assertEquals(overrideKey, SyncRecordIndexKeys.parentKeyFor(overrideRecord))
    }
}
