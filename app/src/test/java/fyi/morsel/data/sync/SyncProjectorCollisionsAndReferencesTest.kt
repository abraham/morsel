package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.goals.FakeGoalDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncProjectorCollisionsAndReferencesTest {
    private lateinit var syncRecordDao: FakeSyncRecordDao
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedEntryDao: FakePlannedEntryDao
    private lateinit var mealBalanceDao: FakeMealBalanceDao
    private lateinit var projector: SyncProjector

    private val devA = "123e4567-e89b-42d3-a456-426614174000"
    private val devB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val entryA = "550e8400-e29b-41d4-a716-446655440001"
    private val entryB = "550e8400-e29b-41d4-a716-446655440002"
    private val itemA = "6ba7b810-9dad-41d1-80b4-00c04fd43001"
    private val itemB = "6ba7b810-9dad-41d1-80b4-00c04fd43002"
    private val planA = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e01"
    private val planB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e02"
    private val planItem1 = "11111111-2222-4333-8444-555555555501"
    private val planItem2 = "11111111-2222-4333-8444-555555555502"

    @Before
    fun setUp() {
        syncRecordDao = FakeSyncRecordDao()
        entryDao = FakeEntryDao(onEntryDeleted = { entryId -> plannedEntryDao.onLoggedEntryDeleted(entryId) })
        plannedEntryDao = FakePlannedEntryDao(entryDao)
        mealBalanceDao = FakeMealBalanceDao()
        projector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            savedPlaceDao = FakeSavedPlaceDao(entryDao),
            goalDao = FakeGoalDao(),
            mealBalanceDao = mealBalanceDao
        )
    }

    @Test
    fun entrySlotCollision_combinesMembersDeterministicallyAndPicksNewestLocation() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2 = Hlc(2000L, 0L, devB).encode()

        // Device B's entry arrives FIRST (created later at 2000, with newer location "Tartine").
        mergeAndProject(
            entryRecord(
                uuid = entryB,
                slot = EntrySlot.BREAKFAST,
                localDate = "2026-11-27",
                consumedAt = 2000L,
                createdAt = 2000L,
                locationLabel = "Tartine",
                headerHlc = t2,
                lifecycleHlc = t2
            )
        )
        mergeAndProject(itemRecord(itemB, entryB, "Croissant", position = 0, createdAt = 2000L, hlc = t2))
        assertEquals(1, entryDao.observeEntriesWithItemsAndPhotos().first().size)

        // Device A's entry arrives SECOND (created earlier at 1000, with older location "Home").
        // Canonical member becomes entryA (smaller createdAt), location stays "Tartine" (greatest header.hlc),
        // and both items attach to the single canonical row!
        mergeAndProject(
            entryRecord(
                uuid = entryA,
                slot = EntrySlot.BREAKFAST,
                localDate = "2026-11-27",
                consumedAt = 1000L,
                createdAt = 1000L,
                locationLabel = "Home",
                headerHlc = t1,
                lifecycleHlc = t1
            )
        )
        mergeAndProject(itemRecord(itemA, entryA, "Oatmeal", position = 0, createdAt = 1000L, hlc = t1))

        val entries = entryDao.observeEntriesWithItemsAndPhotos().first()
        assertEquals(1, entries.size)
        val merged = entries.single()
        assertEquals(entryA, merged.entry.uuid)
        assertEquals(1000L, merged.entry.consumedAt)
        assertEquals("Tartine", merged.entry.locationLabel)
        assertEquals(listOf("Oatmeal", "Croissant"), merged.items.map { it.item.description })
        assertEquals(listOf(0, 1), merged.items.map { it.item.position })

        assertMatchesReprojectFromScratch()
    }

    @Test
    fun planSlotCollision_unionsItemsAppliesDisplayStatusPrecedenceNoFalseSkippedAndUndoPropagates() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2 = Hlc(2000L, 0L, devB).encode()
        val t3Undo = Hlc(3000L, 0L, devB).encode()

        // Two concurrent PLANNED entries for (2026-11-28, BREAKFAST) -> combined into 1 PLANNED row (NO false SKIPPED!).
        mergeAndProject(
            planRecord(
                uuid = planB,
                plannedDate = "2026-11-28",
                slot = EntrySlot.BREAKFAST,
                createdAt = 2000L,
                items = listOf(planItem(planItem2, 0, ItemType.DRINK, "Black coffee")),
                status = PlannedEntryStatus.PLANNED,
                contentHlc = t2,
                statusHlc = t2,
                lifecycleHlc = t2
            )
        )
        mergeAndProject(
            planRecord(
                uuid = planA,
                plannedDate = "2026-11-28",
                slot = EntrySlot.BREAKFAST,
                createdAt = 1000L,
                items = listOf(planItem(planItem1, 0, ItemType.FOOD, "Oatmeal")),
                status = PlannedEntryStatus.PLANNED,
                contentHlc = t1,
                statusHlc = t1,
                lifecycleHlc = t1
            )
        )

        val initialPlans = plannedEntryDao.observeAllPlannedEntries().first()
        assertEquals(1, initialPlans.size)
        assertEquals(planA, initialPlans.single().plannedEntry.uuid)
        assertEquals(PlannedEntryStatus.PLANNED.name, initialPlans.single().plannedEntry.status)
        assertEquals(listOf(planItem1, planItem2), initialPlans.single().items.map { it.uuid })

        // Device B skips its plan (SKIPPED > PLANNED) -> displayed status becomes SKIPPED.
        mergeAndProject(
            planRecord(
                uuid = planB,
                plannedDate = "2026-11-28",
                slot = EntrySlot.BREAKFAST,
                createdAt = 2000L,
                items = listOf(planItem(planItem2, 0, ItemType.DRINK, "Black coffee")),
                status = PlannedEntryStatus.SKIPPED,
                contentHlc = t2,
                statusHlc = t2,
                lifecycleHlc = t2
            )
        )
        assertEquals(
            PlannedEntryStatus.SKIPPED.name,
            plannedEntryDao.observeAllPlannedEntries().first().single().plannedEntry.status
        )

        // Device B undoes skip (status back to PLANNED at t3 > t2) -> Undo propagates normally!
        mergeAndProject(
            planRecord(
                uuid = planB,
                plannedDate = "2026-11-28",
                slot = EntrySlot.BREAKFAST,
                createdAt = 2000L,
                items = listOf(planItem(planItem2, 0, ItemType.DRINK, "Black coffee")),
                status = PlannedEntryStatus.PLANNED,
                contentHlc = t2,
                statusHlc = t3Undo,
                lifecycleHlc = t2
            )
        )
        assertEquals(
            PlannedEntryStatus.PLANNED.name,
            plannedEntryDao.observeAllPlannedEntries().first().single().plannedEntry.status
        )

        assertMatchesReprojectFromScratch()
    }

    @Test
    fun references_resolveLoggedEntryUuidThroughSlotGroupingAndReprojectWhenTargetsArrive() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2 = Hlc(2000L, 0L, devB).encode()

        // 1. Plan arrives BEFORE its logged entry (pointing to non-canonical entryB) -> loggedEntryId projects as null.
        mergeAndProject(
            planRecord(
                uuid = planA,
                plannedDate = "2026-11-27",
                slot = EntrySlot.LUNCH,
                createdAt = 1000L,
                items = listOf(planItem(planItem1, 0, ItemType.FOOD, "Soup")),
                status = PlannedEntryStatus.LOGGED,
                loggedEntryUuid = entryB,
                loggedAsPlanned = true,
                contentHlc = t1,
                statusHlc = t2,
                lifecycleHlc = t1
            )
        )
        assertNull(plannedEntryDao.getPlannedEntryByUuid(planA)!!.plannedEntry.loggedEntryId)

        // 2. Both overrides arrive BEFORE their target logged item (itemB) and target planned item (already exists).
        val loggedOvKey = SyncOverrideKey.loggedItem(itemB).encode()
        val plannedOvKey = SyncOverrideKey.plannedItem(planItem1).encode()
        mergeAndProject(itemOverrideRecord(loggedOvKey, "hash-logged", t2))
        mergeAndProject(itemOverrideRecord(plannedOvKey, "hash-planned", t2))

        // Planned item override resolved immediately; logged item override waits for itemB!
        assertEquals(1, mealBalanceDao.observeItemOverrides().first().size)
        val projectedPlanItemId = plannedEntryDao.getPlannedEntryItemByUuid(planItem1)!!.id
        assertEquals(
            "hash-planned",
            mealBalanceDao.getItemOverrideByPlannedItemId(projectedPlanItemId)!!.descriptionHash
        )

        // 3. Entry A (canonical) and Entry B (non-canonical, referenced by planA) arrive for (2026-11-27, LUNCH),
        //    along with itemB under entryB!
        mergeAndProject(
            entryRecord(entryA, EntrySlot.LUNCH, "2026-11-27", 1000L, 1000L, null, headerHlc = t1, lifecycleHlc = t1)
        )
        mergeAndProject(
            entryRecord(entryB, EntrySlot.LUNCH, "2026-11-27", 2000L, 2000L, null, headerHlc = t2, lifecycleHlc = t2)
        )
        mergeAndProject(itemRecord(itemB, entryB, "Lentil soup", position = 0, createdAt = 2000L, hlc = t2))

        // Plan's loggedEntryUuid (entryB) resolved THROUGH the (localDate, slot) grouping to canonical entryA's id!
        val canonicalEntryId = entryDao.getEntryWithItemsAndPhotosByUuid(entryA)!!.entry.id
        assertEquals(canonicalEntryId, plannedEntryDao.getPlannedEntryByUuid(planA)!!.plannedEntry.loggedEntryId)

        // Waiting logged item override for itemB automatically projected once itemB became visible!
        val projectedItemBId = entryDao.getItemByUuid(itemB)!!.id
        val loggedOverride = mealBalanceDao.getItemOverrideByItemId(projectedItemBId)
        assertNotNull(loggedOverride)
        assertEquals("hash-logged", loggedOverride!!.descriptionHash)

        assertMatchesReprojectFromScratch()
    }

    @Test
    fun movingCanonicalEntryOutOfCollidedSlot_promotesRemainingMemberWithoutDuplicateItemUuidError() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2 = Hlc(2000L, 0L, devB).encode()
        val t3Move = Hlc(3000L, 0L, devA).encode()

        // Both entryA (canonical) and entryB collide in (2026-11-27, BREAKFAST); itemB lives on entryA's Room row.
        mergeAndProject(
            entryRecord(
                entryA,
                EntrySlot.BREAKFAST,
                "2026-11-27",
                1000L,
                1000L,
                null,
                headerHlc = t1,
                lifecycleHlc = t1
            )
        )
        mergeAndProject(
            entryRecord(
                entryB,
                EntrySlot.BREAKFAST,
                "2026-11-27",
                2000L,
                2000L,
                null,
                headerHlc = t2,
                lifecycleHlc = t2
            )
        )
        mergeAndProject(itemRecord(itemA, entryA, "Oatmeal", position = 0, createdAt = 1000L, hlc = t1))
        mergeAndProject(itemRecord(itemB, entryB, "Croissant", position = 0, createdAt = 2000L, hlc = t2))
        assertEquals(1, entryDao.observeEntriesWithItemsAndPhotos().first().size)

        // Now entryA moves to slotless (slot = null); entryB must take over BREAKFAST with itemB cleanly!
        mergeAndProject(
            entryRecord(entryA, null, "2026-11-27", 1000L, 1000L, null, headerHlc = t3Move, lifecycleHlc = t1)
        )

        val entries = entryDao.observeEntriesWithItemsAndPhotos().first().associateBy { it.entry.uuid }
        assertEquals(2, entries.size)
        assertNull(entries.getValue(entryA).entry.slot)
        assertEquals(listOf("Oatmeal"), entries.getValue(entryA).items.map { it.item.description })
        assertEquals(EntrySlot.BREAKFAST.name, entries.getValue(entryB).entry.slot)
        assertEquals(listOf("Croissant"), entries.getValue(entryB).items.map { it.item.description })

        assertMatchesReprojectFromScratch()
    }

    @Serializable
    private data class ProjectionVectorFile(val protocolVersion: Int, val cases: List<ProjectionVectorCase>)

    @Serializable
    private data class ProjectionVectorCase(
        val name: String,
        val records: List<JsonObject>,
        val expectedEntries: List<ExpectedProjectedEntry>,
        val expectedPlans: List<ExpectedProjectedPlan>
    )

    @Serializable
    private data class ExpectedProjectedEntry(
        val uuid: String,
        val slot: String?,
        val localDate: String,
        val locationLabel: String?,
        val itemDescriptions: List<String>
    )

    @Serializable
    private data class ExpectedProjectedPlan(
        val uuid: String,
        val plannedDate: String,
        val slot: String,
        val status: String,
        val resolvedLoggedEntryUuid: String?,
        val itemDescriptions: List<String>
    )

    @Test
    fun goldenVectors_matchVisibilityAndCollisionProjections() = runTest {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("sync/vectors/projection.json")) {
            "Missing sync/vectors/projection.json test resource"
        }
        val vectors = stream.bufferedReader(Charsets.UTF_8).use {
            Json.decodeFromString<ProjectionVectorFile>(it.readText())
        }
        assertEquals(SyncKeyHierarchy.PROTOCOL_VERSION, vectors.protocolVersion)

        for (case in vectors.cases) {
            setUp()
            for (recordJson in case.records) {
                mergeAndProject(SyncRecord.fromJsonObject(recordJson))
            }

            val actualEntries = entryDao.observeEntriesWithItemsAndPhotos().first()
                .sortedBy { it.entry.uuid }
                .map { e ->
                    ExpectedProjectedEntry(
                        uuid = e.entry.uuid,
                        slot = e.entry.slot,
                        localDate = e.entry.localDate,
                        locationLabel = e.entry.locationLabel,
                        itemDescriptions = e.items.sortedBy { it.item.position }.map { it.item.description }
                    )
                }
            val actualPlans = plannedEntryDao.observeAllPlannedEntries().first()
                .sortedBy { it.plannedEntry.uuid }
                .map { p ->
                    val linkedUuid = p.plannedEntry.loggedEntryId?.let { id ->
                        entryDao.getEntryWithItemsAndPhotos(id)?.entry?.uuid
                    }
                    ExpectedProjectedPlan(
                        uuid = p.plannedEntry.uuid,
                        plannedDate = p.plannedEntry.plannedDate,
                        slot = p.plannedEntry.slot,
                        status = p.plannedEntry.status,
                        resolvedLoggedEntryUuid = linkedUuid,
                        itemDescriptions = p.items.sortedBy { it.position }.map { it.description }
                    )
                }

            assertEquals("${case.name}: entries", case.expectedEntries, actualEntries)
            assertEquals("${case.name}: plans", case.expectedPlans, actualPlans)
            assertMatchesReprojectFromScratch()
        }
    }

    private suspend fun assertMatchesReprojectFromScratch() {
        val entriesBefore = entryDao.observeEntriesWithItemsAndPhotos().first()
            .map { e ->
                e.entry.copy(id = 0L) to e.items.map { i ->
                    i.item.copy(id = 0L, entryId = 0L) to i.photos.map { p -> p.copy(id = 0L, itemId = 0L) }
                }
            }
            .sortedBy { it.first.uuid }
        val plansBefore = plannedEntryDao.observeAllPlannedEntries().first()
            .map { p ->
                val linkedUuid = p.plannedEntry.loggedEntryId?.let { id ->
                    entryDao.getEntryWithItemsAndPhotos(id)?.entry?.uuid
                }
                Triple(
                    p.plannedEntry.copy(id = 0L, loggedEntryId = null),
                    linkedUuid,
                    p.items.map { it.copy(id = 0L, plannedEntryId = 0L) }
                )
            }
            .sortedBy { it.first.uuid }
        val overridesBefore = mealBalanceDao.observeItemOverrides().first()
            .map { ov ->
                val targetKey = when {
                    ov.itemId != null -> "L:" + entryDao.items[ov.itemId]!!.uuid

                    else -> "P:" + plannedEntryDao.observeAllPlannedEntries().first()
                        .flatMap { it.items }
                        .first { it.id == ov.plannedItemId }
                        .uuid
                }
                targetKey to ov.copy(id = 0L, itemId = null, plannedItemId = null)
            }
            .sortedBy { it.first }

        projector.reprojectAllFromScratch()

        val entriesAfter = entryDao.observeEntriesWithItemsAndPhotos().first()
            .map { e ->
                e.entry.copy(id = 0L) to e.items.map { i ->
                    i.item.copy(id = 0L, entryId = 0L) to i.photos.map { p -> p.copy(id = 0L, itemId = 0L) }
                }
            }
            .sortedBy { it.first.uuid }
        val plansAfter = plannedEntryDao.observeAllPlannedEntries().first()
            .map { p ->
                val linkedUuid = p.plannedEntry.loggedEntryId?.let { id ->
                    entryDao.getEntryWithItemsAndPhotos(id)?.entry?.uuid
                }
                Triple(
                    p.plannedEntry.copy(id = 0L, loggedEntryId = null),
                    linkedUuid,
                    p.items.map { it.copy(id = 0L, plannedEntryId = 0L) }
                )
            }
            .sortedBy { it.first.uuid }
        val overridesAfter = mealBalanceDao.observeItemOverrides().first()
            .map { ov ->
                val targetKey = when {
                    ov.itemId != null -> "L:" + entryDao.items[ov.itemId]!!.uuid

                    else -> "P:" + plannedEntryDao.observeAllPlannedEntries().first()
                        .flatMap { it.items }
                        .first { it.id == ov.plannedItemId }
                        .uuid
                }
                targetKey to ov.copy(id = 0L, itemId = null, plannedItemId = null)
            }
            .sortedBy { it.first }

        assertEquals(entriesBefore, entriesAfter)
        assertEquals(plansBefore, plansAfter)
        assertEquals(overridesBefore, overridesAfter)
        assertTrue(syncRecordDao.getAllRecords().isNotEmpty())
    }

    private suspend fun mergeAndProject(incoming: SyncRecord): SyncProjectionResult {
        val prevEntity = syncRecordDao.getRecord(incoming.entityType, incoming.entityKey)
        val (merged, _) = SyncRecordMerger.mergeInto(prevEntity?.toDomain(), incoming)
        syncRecordDao.upsertRecord(merged.toEntity())
        return projector.projectKey(merged.entityType, merged.entityKey, previousGroupKey = prevEntity?.groupKey)
    }

    private fun entryRecord(
        uuid: String,
        slot: EntrySlot?,
        localDate: String,
        consumedAt: Long,
        createdAt: Long,
        locationLabel: String?,
        headerHlc: String,
        lifecycleHlc: String,
        deleted: Boolean = false
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ENTRY.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
            SyncGroupNames.HEADER to SyncGroupRegister(
                headerHlc,
                SyncRecordMappers.encodeEntryHeader(
                    EntryEntity(
                        uuid = uuid,
                        slot = slot?.name,
                        consumedAt = consumedAt,
                        localDate = localDate,
                        locationLabel = locationLabel,
                        locationSource = locationLabel?.let { LocationSource.MANUAL.name },
                        createdAt = createdAt,
                        updatedAt = createdAt
                    )
                )
            )
        )
    )

    private fun itemRecord(
        uuid: String,
        entryUuid: String,
        description: String,
        position: Int,
        createdAt: Long,
        hlc: String
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ITEM.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                hlc,
                SyncRecordMappers.encodeItemFields(
                    ItemEntity(
                        uuid = uuid,
                        entryId = 0L,
                        position = position,
                        type = ItemType.FOOD.name,
                        description = description,
                        createdAt = createdAt,
                        updatedAt = createdAt
                    ),
                    entryUuid = entryUuid
                )
            )
        )
    )

    private fun planItem(uuid: String, pos: Int, type: ItemType, desc: String): PlannedEntryItemEntity =
        PlannedEntryItemEntity(
            uuid = uuid,
            plannedEntryId = 0L,
            position = pos,
            type = type.name,
            description = desc
        )

    private fun planRecord(
        uuid: String,
        plannedDate: String,
        slot: EntrySlot,
        createdAt: Long,
        items: List<PlannedEntryItemEntity>,
        status: PlannedEntryStatus,
        loggedEntryUuid: String? = null,
        loggedAsPlanned: Boolean? = null,
        contentHlc: String,
        statusHlc: String,
        lifecycleHlc: String,
        deleted: Boolean = false
    ): SyncRecord {
        val entity = PlannedEntryEntity(
            uuid = uuid,
            plannedDate = plannedDate,
            slot = slot.name,
            status = status.name,
            loggedAsPlanned = loggedAsPlanned,
            createdAt = createdAt,
            updatedAt = createdAt
        )
        return SyncRecord(
            entityType = SyncEntityType.PLANNED_ENTRY.name,
            entityKey = uuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
                SyncGroupNames.CONTENT to SyncGroupRegister(
                    contentHlc,
                    SyncRecordMappers.encodePlannedEntryContent(entity, items)
                ),
                SyncGroupNames.STATUS to SyncGroupRegister(
                    statusHlc,
                    SyncRecordMappers.encodePlannedEntryStatus(entity, loggedEntryUuid)
                )
            )
        )
    }

    private fun itemOverrideRecord(entityKey: String, hash: String, hlc: String): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
        entityKey = entityKey,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                hlc,
                SyncRecordMappers.encodeItemPlateOverrideFields(
                    ItemPlateOverrideEntity(
                        descriptionHash = hash,
                        spansJson = "[]",
                        source = ParseSource.USER_OVERRIDE.name,
                        updatedAt = 1000L
                    )
                )
            )
        )
    )
}
