package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncSimpleEntityProjectorTest {
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedEntryDao: FakePlannedEntryDao
    private lateinit var savedPlaceDao: FakeSavedPlaceDao
    private lateinit var goalDao: FakeGoalDao
    private lateinit var mealBalanceDao: FakeMealBalanceDao
    private lateinit var projector: SyncSimpleEntityProjector

    private val devA = "123e4567-e89b-42d3-a456-426614174000"
    private val placeUuid = "550e8400-e29b-41d4-a716-446655440001"
    private val goalUuid = "550e8400-e29b-41d4-a716-446655440002"
    private val itemUuid = "550e8400-e29b-41d4-a716-446655440003"
    private val plannedItemUuid = "550e8400-e29b-41d4-a716-446655440004"

    @Before
    fun setUp() {
        entryDao = FakeEntryDao()
        plannedEntryDao = FakePlannedEntryDao(entryDao)
        savedPlaceDao = FakeSavedPlaceDao(entryDao)
        goalDao = FakeGoalDao()
        mealBalanceDao = FakeMealBalanceDao()
        projector = SyncSimpleEntityProjector(
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            savedPlaceDao = savedPlaceDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao
        )
    }

    @Test
    fun projectSavedPlace_insertsUpdatesAndDeletesOnUnsupportedOrTombstone() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devA).encode()
        val t3 = Hlc(3_000L, 0L, devA).encode()

        val createResult = projector.projectSavedPlace(
            uuid = placeUuid,
            record = savedPlaceRecord(placeUuid, "Blue Bottle", fieldsHlc = t1, lifecycleHlc = t1, deleted = false)
        )
        assertEquals(1, createResult.projectedCount)
        assertFalse(createResult.hasUnsupportedRecords)
        val inserted = savedPlaceDao.getSavedPlaceByUuid(placeUuid)
        assertNotNull(inserted)
        assertEquals("Blue Bottle", inserted!!.label)
        assertEquals(1_000L, inserted.updatedAt)

        val updateResult = projector.projectSavedPlace(
            uuid = placeUuid,
            record = savedPlaceRecord(placeUuid, "Sightglass", fieldsHlc = t2, lifecycleHlc = t1, deleted = false)
        )
        assertEquals(1, updateResult.projectedCount)
        assertEquals(inserted.id, savedPlaceDao.getSavedPlaceByUuid(placeUuid)!!.id)
        assertEquals("Sightglass", savedPlaceDao.getSavedPlaceByUuid(placeUuid)!!.label)

        val unsupportedRecord = SyncRecord(
            entityType = SyncEntityType.SAVED_PLACE.name,
            entityKey = placeUuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    t3,
                    JsonObject(mapOf("label" to JsonPrimitive("Broken"), "osmType" to JsonPrimitive("FUTURE_OSM")))
                )
            )
        )
        val unsupportedResult = projector.projectSavedPlace(placeUuid, unsupportedRecord)
        assertTrue(unsupportedResult.hasUnsupportedRecords)
        assertEquals(1, unsupportedResult.deletedCount)
        assertNull(savedPlaceDao.getSavedPlaceByUuid(placeUuid))
    }

    @Test
    fun projectGoal_requiresDefinitionAndStateAndFlagsUnsupportedValues() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devA).encode()

        val created = projector.projectGoal(
            uuid = goalUuid,
            record = goalRecord(goalUuid, "Eat vegetables", pinned = true, hlc = t1)
        )
        assertEquals(1, created.projectedCount)
        assertEquals("Eat vegetables", goalDao.getGoalByUuid(goalUuid)!!.title)

        val missingState = SyncRecord(
            entityType = SyncEntityType.GOAL.name,
            entityKey = goalUuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.DEFINITION to goalRecord(goalUuid, "Eat vegetables", pinned = true, hlc = t1)
                    .groups.getValue(SyncGroupNames.DEFINITION)
            )
        )
        val missingStateResult = projector.projectGoal(goalUuid, missingState)
        assertEquals(1, missingStateResult.deletedCount)
        assertFalse(missingStateResult.hasUnsupportedRecords)
        assertNull(goalDao.getGoalByUuid(goalUuid))

        projector.projectGoal(goalUuid, goalRecord(goalUuid, "Eat vegetables", pinned = false, hlc = t1))
        val unsupportedGoal = SyncRecord(
            entityType = SyncEntityType.GOAL.name,
            entityKey = goalUuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.DEFINITION to SyncGroupRegister(
                    t2,
                    JsonObject(mapOf("category" to JsonPrimitive("UNKNOWN_CATEGORY")))
                ),
                SyncGroupNames.STATE to goalRecord(goalUuid, "Eat vegetables", pinned = false, hlc = t1)
                    .groups.getValue(SyncGroupNames.STATE)
            )
        )
        val unsupportedResult = projector.projectGoal(goalUuid, unsupportedGoal)
        assertTrue(unsupportedResult.hasUnsupportedRecords)
        assertEquals(1, unsupportedResult.deletedCount)
        assertNull(goalDao.getGoalByUuid(goalUuid))
    }

    @Test
    fun projectPhrasePlateOverride_upsertsDeletesAndHandlesUnsupportedCategories() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devA).encode()

        val validRecord = SyncRecord(
            entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
            entityKey = "tofu",
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    t1,
                    SyncRecordMappers.encodePhrasePlateOverrideFields(
                        PhrasePlateOverrideEntity(
                            normalizedPhrase = "tofu",
                            displayPhrase = "Tofu",
                            categoriesCsv = "HEALTHY_PROTEIN",
                            updatedAt = 1_000L
                        )
                    )
                )
            )
        )
        val projected = projector.projectPhrasePlateOverride("tofu", validRecord)
        assertEquals(1, projected.projectedCount)
        assertEquals(1, mealBalanceDao.observePhraseOverrides().first().size)

        val unsupportedRecord = SyncRecord(
            entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
            entityKey = "tofu",
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    t2,
                    JsonObject(
                        mapOf(
                            "displayPhrase" to JsonPrimitive("Tofu"),
                            "categoriesCsv" to JsonPrimitive("FUTURE_GROUP")
                        )
                    )
                )
            )
        )
        val unsupported = projector.projectPhrasePlateOverride("tofu", unsupportedRecord)
        assertTrue(unsupported.hasUnsupportedRecords)
        assertEquals(1, unsupported.deletedCount)
        assertTrue(mealBalanceDao.observePhraseOverrides().first().isEmpty())
    }

    @Test
    fun projectItemPlateOverride_targetsLoggedAndPlannedItemsAndHandlesInvalidKeys() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devA).encode()

        val invalidKeyRecord = SyncRecord(
            entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
            entityKey = "malformed-key",
            groups = mapOf(SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)))
        )
        assertTrue(projector.projectItemPlateOverride("malformed-key", invalidKeyRecord).hasUnsupportedRecords)
        assertFalse(projector.projectItemPlateOverride("malformed-key", null).hasUnsupportedRecords)

        val loggedKey = SyncOverrideKey.loggedItem(itemUuid).encode()
        val loggedRecord = itemOverrideRecord(loggedKey, "hash-broccoli", fieldsHlc = t1, lifecycleHlc = t1)
        // Target item not projected yet -> no-op until parent exists.
        assertEquals(0, projector.projectItemPlateOverride(loggedKey, loggedRecord).projectedCount)

        val entryId = entryDao.insertEntry(
            EntryEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440099",
                slot = EntrySlot.LUNCH.name,
                consumedAt = 1_000L,
                localDate = "2026-11-28",
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        )
        val itemId = entryDao.insertItem(
            ItemEntity(
                uuid = itemUuid,
                entryId = entryId,
                type = ItemType.FOOD.name,
                description = "Broccoli",
                position = 0,
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        )
        assertEquals(1, projector.projectItemPlateOverride(loggedKey, loggedRecord).projectedCount)
        assertEquals("hash-broccoli", mealBalanceDao.getItemOverrideByItemId(itemId)?.descriptionHash)

        val plannedEntryId = plannedEntryDao.insertPlannedEntry(
            PlannedEntryEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440098",
                plannedDate = "2026-11-29",
                slot = EntrySlot.DINNER.name,
                status = PlannedEntryStatus.PLANNED.name,
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        )
        plannedEntryDao.insertPlannedEntryItems(
            listOf(
                PlannedEntryItemEntity(
                    uuid = plannedItemUuid,
                    plannedEntryId = plannedEntryId,
                    type = ItemType.FOOD.name,
                    description = "Salmon",
                    position = 0
                )
            )
        )
        val plannedItemId = checkNotNull(plannedEntryDao.getPlannedEntryItemByUuid(plannedItemUuid)).id
        val plannedKey = SyncOverrideKey.plannedItem(plannedItemUuid).encode()
        val plannedRecord = itemOverrideRecord(plannedKey, "hash-salmon", fieldsHlc = t1, lifecycleHlc = t1)
        assertEquals(1, projector.projectItemPlateOverride(plannedKey, plannedRecord).projectedCount)
        assertEquals("hash-salmon", mealBalanceDao.getItemOverrideByPlannedItemId(plannedItemId)?.descriptionHash)

        val deleted = projector.projectItemPlateOverride(
            loggedKey,
            itemOverrideRecord(loggedKey, "hash-broccoli", fieldsHlc = t1, lifecycleHlc = t2, deleted = true)
        )
        assertEquals(1, deleted.deletedCount)
        assertNull(mealBalanceDao.getItemOverrideByItemId(itemId))
    }

    private fun savedPlaceRecord(
        uuid: String,
        label: String,
        fieldsHlc: String,
        lifecycleHlc: String,
        deleted: Boolean
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.SAVED_PLACE.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                fieldsHlc,
                SyncRecordMappers.encodeSavedPlaceFields(
                    SavedPlaceEntity(
                        uuid = uuid,
                        label = label,
                        latitude = 37.77,
                        longitude = -122.41,
                        osmType = OsmElementType.NODE.name,
                        osmId = 42L,
                        createdAt = 1_000L,
                        updatedAt = 1_000L
                    )
                )
            )
        )
    )

    private fun goalRecord(uuid: String, title: String, pinned: Boolean, hlc: String): SyncRecord {
        val entity = GoalEntity(
            uuid = uuid,
            title = title,
            category = GoalCategory.PREPARATION.name,
            operator = GoalOperator.AT_LEAST.name,
            targetCount = 3,
            targetUnit = GoalTargetUnit.ENTRIES.name,
            period = GoalPeriod.WEEKLY.name,
            originsCsv = Preparation.HOMEMADE.name,
            startDate = "2026-11-22",
            status = GoalStatus.ACTIVE.name,
            pinnedToHome = pinned,
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        return SyncRecord(
            entityType = SyncEntityType.GOAL.name,
            entityKey = uuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.DEFINITION to SyncGroupRegister(hlc, SyncRecordMappers.encodeGoalDefinition(entity)),
                SyncGroupNames.STATE to SyncGroupRegister(hlc, SyncRecordMappers.encodeGoalState(entity))
            )
        )
    }

    private fun itemOverrideRecord(
        entityKey: String,
        descriptionHash: String,
        fieldsHlc: String,
        lifecycleHlc: String,
        deleted: Boolean = false
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
        entityKey = entityKey,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                fieldsHlc,
                SyncRecordMappers.encodeItemPlateOverrideFields(
                    ItemPlateOverrideEntity(
                        descriptionHash = descriptionHash,
                        spansJson = "[]",
                        source = ParseSource.USER_OVERRIDE.name,
                        updatedAt = 1_000L
                    )
                )
            )
        )
    )
}
