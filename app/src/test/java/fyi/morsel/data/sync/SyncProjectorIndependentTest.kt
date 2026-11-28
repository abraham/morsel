package fyi.morsel.data.sync

import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import kotlin.random.Random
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

class SyncProjectorIndependentTest {
    private lateinit var syncRecordDao: FakeSyncRecordDao
    private lateinit var savedPlaceDao: FakeSavedPlaceDao
    private lateinit var goalDao: FakeGoalDao
    private lateinit var mealBalanceDao: FakeMealBalanceDao
    private lateinit var projector: SyncProjector

    private val devA = "123e4567-e89b-42d3-a456-426614174000"
    private val devB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val placeUuid = "550e8400-e29b-41d4-a716-446655440000"
    private val goalUuid = "22222222-3333-4444-8555-666666666666"

    @Before
    fun setUp() {
        syncRecordDao = FakeSyncRecordDao()
        savedPlaceDao = FakeSavedPlaceDao()
        goalDao = FakeGoalDao()
        mealBalanceDao = FakeMealBalanceDao()
        val entryDao = FakeEntryDao()
        projector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = FakePlannedEntryDao(entryDao),
            savedPlaceDao = savedPlaceDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao
        )
    }

    @Test
    fun editConcurrentWithDelete_restoresRecordWhereasDeleteAfterEditStaysDeleted() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2Delete = Hlc(2000L, 0L, devA).encode()
        val t3ConcurrentEdit = Hlc(2000L, 0L, devB).encode() // > t2Delete (devB > devA)
        val t4DeleteAfterEdit = Hlc(3000L, 0L, devA).encode()

        // 1. SAVED_PLACE created at t1.
        val createdPlace = savedPlaceRecord(placeUuid, "Cafe A", fieldsHlc = t1, lifecycleHlc = t1, deleted = false)
        mergeAndProject(createdPlace)
        val initialRow = savedPlaceDao.getSavedPlaceByUuid(placeUuid)
        assertNotNull(initialRow)
        assertEquals("Cafe A", initialRow!!.label)
        assertEquals(1000L, initialRow.updatedAt)

        // 2. Device A deletes at t2 -> removed from Room.
        val deletedByA = savedPlaceRecord(placeUuid, "Cafe A", fieldsHlc = t1, lifecycleHlc = t2Delete, deleted = true)
        mergeAndProject(deletedByA)
        assertNull(savedPlaceDao.getSavedPlaceByUuid(placeUuid))

        // 3. Device B concurrently edited fields at t3 > t2Delete -> restores record!
        val editedByB = savedPlaceRecord(
            placeUuid,
            "Cafe B (Restored)",
            fieldsHlc = t3ConcurrentEdit,
            lifecycleHlc = t1,
            deleted = false
        )
        mergeAndProject(editedByB)
        val restoredRow = savedPlaceDao.getSavedPlaceByUuid(placeUuid)
        assertNotNull(restoredRow)
        assertEquals("Cafe B (Restored)", restoredRow!!.label)
        assertEquals(2000L, restoredRow.updatedAt)

        // 4. Device A observes edit and deletes at t4 > t3 -> stays deleted!
        val deletedAfterSeeingEdit = savedPlaceRecord(
            placeUuid,
            "Cafe B (Restored)",
            fieldsHlc = t3ConcurrentEdit,
            lifecycleHlc = t4DeleteAfterEdit,
            deleted = true
        )
        mergeAndProject(deletedAfterSeeingEdit)
        assertNull(savedPlaceDao.getSavedPlaceByUuid(placeUuid))

        // Same alive rule applies to GOAL (state edit concurrent with delete restores) & PHRASE_PLATE_OVERRIDE.
        val goalCreated = goalRecord(
            uuid = goalUuid,
            title = "Cook at home",
            pinned = false,
            defHlc = t1,
            stateHlc = t1,
            lifecycleHlc = t1,
            deleted = false
        )
        val goalDeleted = goalRecord(
            uuid = goalUuid,
            title = "Cook at home",
            pinned = false,
            defHlc = t1,
            stateHlc = t1,
            lifecycleHlc = t2Delete,
            deleted = true
        )
        val goalPinnedConcurrently = goalRecord(
            uuid = goalUuid,
            title = "Cook at home",
            pinned = true,
            defHlc = t1,
            stateHlc = t3ConcurrentEdit,
            lifecycleHlc = t1,
            deleted = false
        )
        mergeAndProject(goalCreated)
        mergeAndProject(goalDeleted)
        assertNull(goalDao.getGoalByUuid(goalUuid))
        mergeAndProject(goalPinnedConcurrently)
        val restoredGoal = goalDao.getGoalByUuid(goalUuid)
        assertNotNull(restoredGoal)
        assertTrue(restoredGoal!!.pinnedToHome)

        val phraseDeleted = phraseRecord("acai", "Açaí", "FRUITS", t1, t2Delete, deleted = true)
        val phraseEdited = phraseRecord("acai", "Açaí bowl", "FRUITS,WHOLE_GRAINS", t3ConcurrentEdit, t1, false)
        mergeAndProject(phraseDeleted)
        assertTrue(mealBalanceDao.observePhraseOverrides().first().isEmpty())
        mergeAndProject(phraseEdited)
        val restoredPhrase = mealBalanceDao.observePhraseOverrides().first().single()
        assertEquals("Açaí bowl", restoredPhrase.displayPhrase)
        assertEquals("FRUITS,WHOLE_GRAINS", restoredPhrase.categoriesCsv)
    }

    @Test
    fun unsupportedEntityTypeAndUnknownEnum_areRetainedInReplicaButNotProjected() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2 = Hlc(2000L, 0L, devB).encode()

        // Unknown future entity type.
        val futureRec = SyncRecord(
            entityType = "FUTURE_ENTITY_V2",
            entityKey = "k1",
            groups = mapOf(SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)))
        )
        val futureResult = mergeAndProject(futureRec)
        assertTrue(futureResult.hasUnsupportedRecords)
        assertNotNull(syncRecordDao.getRecord("FUTURE_ENTITY_V2", "k1"))

        // Valid phrase projected first, then updated to an unknown PlateCategory enum -> removed from Room,
        // retained in sync_records, and flagged unsupported so incremental == reprojectAllFromScratch().
        mergeAndProject(phraseRecord("kelp", "Kelp", "VEGETABLES", t1, t1, deleted = false))
        assertEquals(1, mealBalanceDao.observePhraseOverrides().first().size)

        val unknownEnumPhrase = SyncRecord(
            entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
            entityKey = "kelp",
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    t2,
                    JsonObject(
                        mapOf(
                            "displayPhrase" to JsonPrimitive("Kelp"),
                            "categoriesCsv" to JsonPrimitive("SEA_VEGETABLES_FUTURE")
                        )
                    )
                )
            )
        )
        val unknownResult = mergeAndProject(unknownEnumPhrase)
        assertTrue(unknownResult.hasUnsupportedRecords)
        assertTrue(mealBalanceDao.observePhraseOverrides().first().isEmpty())
        assertNotNull(syncRecordDao.getRecord(SyncEntityType.PHRASE_PLATE_OVERRIDE.name, "kelp"))

        val reprojected = projector.reprojectAllFromScratch()
        assertTrue(reprojected.hasUnsupportedRecords)
        assertTrue(mealBalanceDao.observePhraseOverrides().first().isEmpty())
    }

    @Test
    fun projectionInvariant_incrementalMatchesReprojectFromScratchAcrossRandomMerges() = runTest {
        val rng = Random(20261127L)
        val placeUuids = List(5) { "00000000-0000-4000-8000-00000000000$it" }
        val goalUuids = List(5) { "00000000-0000-4000-9000-00000000000$it" }
        val phrases = listOf("oatmeal", "matcha", "salmon", "tofu", "berries")
        val categories = listOf("VEGETABLES", "FRUITS", "WHOLE_GRAINS", "HEALTHY_PROTEIN", "FUTURE_UNKNOWN_CAT")

        var wall = 1_795_717_000_000L
        repeat(150) {
            wall += rng.nextInt(-20, 50).toLong()
            val device = if (rng.nextBoolean()) devA else devB
            val hlc = Hlc(wall.coerceAtLeast(1000L), rng.nextInt(4).toLong(), device).encode()
            val hlc2 = Hlc((wall + rng.nextInt(-5, 10)).coerceAtLeast(1000L), rng.nextInt(4).toLong(), devB).encode()

            val record = when (rng.nextInt(3)) {
                0 -> savedPlaceRecord(
                    uuid = placeUuids[rng.nextInt(placeUuids.size)],
                    label = "Place ${rng.nextInt(20)}",
                    fieldsHlc = hlc,
                    lifecycleHlc = hlc2,
                    deleted = rng.nextInt(100) < 35
                )

                1 -> goalRecord(
                    uuid = goalUuids[rng.nextInt(goalUuids.size)],
                    title = "Goal ${rng.nextInt(20)}",
                    pinned = rng.nextBoolean(),
                    defHlc = hlc,
                    stateHlc = hlc2,
                    lifecycleHlc = Hlc(
                        (wall + rng.nextInt(-10, 15)).coerceAtLeast(1000L),
                        rng.nextInt(3).toLong(),
                        device
                    ).encode(),
                    deleted = rng.nextInt(100) < 35
                )

                else -> {
                    val phrase = phrases[rng.nextInt(phrases.size)]
                    val cat = categories[rng.nextInt(categories.size)]
                    SyncRecord(
                        entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
                        entityKey = phrase,
                        groups = mapOf(
                            SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                                hlc2,
                                SyncRecordMappers.encodeLifecycle(rng.nextInt(100) < 35)
                            ),
                            SyncGroupNames.FIELDS to SyncGroupRegister(
                                hlc,
                                JsonObject(
                                    mapOf(
                                        "displayPhrase" to JsonPrimitive("Display $phrase ${rng.nextInt(5)}"),
                                        "categoriesCsv" to JsonPrimitive(cat)
                                    )
                                )
                            )
                        )
                    )
                }
            }
            mergeAndProject(record)
        }

        // Snapshot incremental Room tables (normalizing autoincrement id = 0).
        val placesBefore = savedPlaceDao.observeSavedPlaces().first()
            .map { it.copy(id = 0L) }
            .sortedBy { it.uuid }
        val goalsBefore = goalDao.observeAllGoals().first()
            .map { it.copy(id = 0L) }
            .sortedBy { it.uuid }
        val phrasesBefore = mealBalanceDao.observePhraseOverrides().first()
            .sortedBy { it.normalizedPhrase }
        val replicaCountBefore = syncRecordDao.getAllRecords().size

        projector.reprojectAllFromScratch()

        val placesAfter = savedPlaceDao.observeSavedPlaces().first()
            .map { it.copy(id = 0L) }
            .sortedBy { it.uuid }
        val goalsAfter = goalDao.observeAllGoals().first()
            .map { it.copy(id = 0L) }
            .sortedBy { it.uuid }
        val phrasesAfter = mealBalanceDao.observePhraseOverrides().first()
            .sortedBy { it.normalizedPhrase }

        assertEquals(placesBefore, placesAfter)
        assertEquals(goalsBefore, goalsAfter)
        assertEquals(phrasesBefore, phrasesAfter)
        // Projection never mutates sync_records (no echo).
        assertEquals(replicaCountBefore, syncRecordDao.getAllRecords().size)
    }

    private suspend fun mergeAndProject(incoming: SyncRecord): SyncProjectionResult {
        val existing = syncRecordDao.getRecord(incoming.entityType, incoming.entityKey)?.toDomain()
        val (merged, _) = SyncRecordMerger.mergeInto(existing, incoming)
        syncRecordDao.upsertRecord(merged.toEntity())
        return projector.projectKey(merged.entityType, merged.entityKey)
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
                        latitude = 37.75645,
                        longitude = -122.42142,
                        osmType = OsmElementType.NODE.name,
                        osmId = 100L,
                        createdAt = 1000L,
                        updatedAt = 1000L
                    )
                )
            )
        )
    )

    private fun goalRecord(
        uuid: String,
        title: String,
        pinned: Boolean,
        defHlc: String,
        stateHlc: String,
        lifecycleHlc: String,
        deleted: Boolean
    ): SyncRecord {
        val entity = GoalEntity(
            uuid = uuid,
            title = title,
            category = GoalCategory.PREPARATION.name,
            operator = GoalOperator.AT_LEAST.name,
            targetCount = 4,
            targetUnit = GoalTargetUnit.ENTRIES.name,
            period = GoalPeriod.WEEKLY.name,
            originsCsv = Preparation.HOMEMADE.name,
            startDate = "2026-11-22",
            status = GoalStatus.ACTIVE.name,
            pinnedToHome = pinned,
            createdAt = 1000L,
            updatedAt = 1000L
        )
        return SyncRecord(
            entityType = SyncEntityType.GOAL.name,
            entityKey = uuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
                SyncGroupNames.DEFINITION to SyncGroupRegister(defHlc, SyncRecordMappers.encodeGoalDefinition(entity)),
                SyncGroupNames.STATE to SyncGroupRegister(stateHlc, SyncRecordMappers.encodeGoalState(entity))
            )
        )
    }

    private fun phraseRecord(
        normalizedPhrase: String,
        displayPhrase: String,
        categoriesCsv: String,
        fieldsHlc: String,
        lifecycleHlc: String,
        deleted: Boolean
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
        entityKey = normalizedPhrase,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                fieldsHlc,
                SyncRecordMappers.encodePhrasePlateOverrideFields(
                    PhrasePlateOverrideEntity(
                        normalizedPhrase = normalizedPhrase,
                        displayPhrase = displayPhrase,
                        categoriesCsv = categoriesCsv,
                        updatedAt = 1000L
                    )
                )
            )
        )
    )
}
