package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncPlannedEntryProjectorTest {
    private lateinit var syncRecordDao: FakeSyncRecordDao
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedEntryDao: FakePlannedEntryDao
    private lateinit var mealBalanceDao: FakeMealBalanceDao
    private lateinit var projector: SyncPlannedEntryProjector
    private val projectedOverrideKeys = mutableListOf<String>()

    private val devA = "123e4567-e89b-42d3-a456-426614174000"
    private val devB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val planA = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e01"
    private val planB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e02"
    private val item1 = "11111111-2222-4333-8444-555555555501"
    private val item2 = "11111111-2222-4333-8444-555555555502"
    private val entryCanonical = "550e8400-e29b-41d4-a716-446655440001"
    private val entrySecondary = "550e8400-e29b-41d4-a716-446655440002"

    @Before
    fun setUp() {
        syncRecordDao = FakeSyncRecordDao()
        entryDao = FakeEntryDao()
        plannedEntryDao = FakePlannedEntryDao(entryDao)
        mealBalanceDao = FakeMealBalanceDao()
        projectedOverrideKeys.clear()
        projector = SyncPlannedEntryProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            mealBalanceDao = mealBalanceDao,
            projectItemPlateOverride = { key, _ ->
                projectedOverrideKeys += key
                SyncProjectionResult(projectedCount = 1)
            }
        )
    }

    @Test
    fun projectPlannedEntryGroup_unionsItemsAppliesPrecedenceResolvesCanonicalEntryAndOverrides() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devB).encode()

        // Two colliding entries for 2026-11-28 LUNCH; entryCanonical has smaller createdAt so Room row uses its UUID.
        syncRecordDao.upsertRecord(entryRecord(entryCanonical, "2026-11-28", EntrySlot.LUNCH, 1_000L, t1).toEntity())
        syncRecordDao.upsertRecord(entryRecord(entrySecondary, "2026-11-28", EntrySlot.LUNCH, 2_000L, t2).toEntity())
        val canonicalEntryId = entryDao.insertEntry(
            EntryEntity(
                uuid = entryCanonical,
                slot = EntrySlot.LUNCH.name,
                consumedAt = 1_000L,
                localDate = "2026-11-28",
                createdAt = 1_000L,
                updatedAt = 2_000L
            )
        )

        val recordA = plannedEntryRecord(
            uuid = planA,
            plannedDate = "2026-11-28",
            slot = EntrySlot.LUNCH,
            status = PlannedEntryStatus.PLANNED,
            loggedEntryUuid = null,
            items = listOf(item1 to "Soup"),
            createdAt = 1_000L,
            contentHlc = t1,
            statusHlc = t1,
            lifecycleHlc = t1
        )
        val recordB = plannedEntryRecord(
            uuid = planB,
            plannedDate = "2026-11-28",
            slot = EntrySlot.LUNCH,
            status = PlannedEntryStatus.LOGGED,
            loggedEntryUuid = entrySecondary,
            items = listOf(item1 to "Soup duplicate", item2 to "Bread"),
            createdAt = 2_000L,
            contentHlc = t2,
            statusHlc = t2,
            lifecycleHlc = t2
        )
        syncRecordDao.upsertRecord(recordA.toEntity())
        syncRecordDao.upsertRecord(recordB.toEntity())

        val overrideKey = SyncOverrideKey.plannedItem(item2).encode()
        syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
                entityKey = overrideKey,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(t2, SyncRecordMappers.encodeLifecycle(false)),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        t2,
                        SyncRecordMappers.encodeItemPlateOverrideFields(
                            ItemPlateOverrideEntity(
                                descriptionHash = "hash-bread",
                                spansJson = "[]",
                                source = ParseSource.USER_OVERRIDE.name,
                                updatedAt = 2_000L
                            )
                        )
                    )
                )
            ).toEntity()
        )

        val groupKey = SyncRecordIndexKeys.plannedEntryGroupKey("2026-11-28", EntrySlot.LUNCH.name)
        val result = projector.projectPlannedEntryGroup(groupKey, projectDependents = true)

        assertEquals(4, result.projectedCount) // 1 plan + 2 items + 1 override
        val projected = plannedEntryDao.observeAllPlannedEntries().first().single()
        assertEquals(planA, projected.plannedEntry.uuid)
        assertEquals(PlannedEntryStatus.LOGGED.name, projected.plannedEntry.status)
        assertEquals(canonicalEntryId, projected.plannedEntry.loggedEntryId)
        assertEquals(listOf("Soup", "Bread"), projected.items.sortedBy { it.position }.map { it.description })
        assertEquals(listOf(overrideKey), projectedOverrideKeys)
    }

    @Test
    fun projectPlannedEntryKey_movesPlanBetweenSlotsAndDeletesOnUnsupportedContent() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devA).encode()
        val t3 = Hlc(3_000L, 0L, devA).encode()

        val breakfast = plannedEntryRecord(
            uuid = planA,
            plannedDate = "2026-11-28",
            slot = EntrySlot.BREAKFAST,
            status = PlannedEntryStatus.PLANNED,
            loggedEntryUuid = null,
            items = listOf(item1 to "Oats"),
            createdAt = 1_000L,
            contentHlc = t1,
            statusHlc = t1,
            lifecycleHlc = t1
        )
        syncRecordDao.upsertRecord(breakfast.toEntity())
        projector.projectPlannedEntryKey(planA, breakfast, previousGroupKey = null)
        assertEquals(EntrySlot.BREAKFAST.name, plannedEntryDao.getPlannedEntryByUuid(planA)?.plannedEntry?.slot)

        val oldGroupKey = SyncRecordIndexKeys.plannedEntryGroupKey("2026-11-28", EntrySlot.BREAKFAST.name)
        val dinner = plannedEntryRecord(
            uuid = planA,
            plannedDate = "2026-11-28",
            slot = EntrySlot.DINNER,
            status = PlannedEntryStatus.PLANNED,
            loggedEntryUuid = null,
            items = listOf(item1 to "Oats"),
            createdAt = 1_000L,
            contentHlc = t2,
            statusHlc = t1,
            lifecycleHlc = t1
        )
        syncRecordDao.upsertRecord(dinner.toEntity())
        projector.projectPlannedEntryKey(planA, dinner, previousGroupKey = oldGroupKey)
        assertEquals(EntrySlot.DINNER.name, plannedEntryDao.getPlannedEntryByUuid(planA)?.plannedEntry?.slot)

        val unsupportedContent = SyncRecord(
            entityType = SyncEntityType.PLANNED_ENTRY.name,
            entityKey = planA,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.CONTENT to SyncGroupRegister(
                    t3,
                    JsonObject(mapOf("slot" to JsonPrimitive("SECOND_BREAKFAST")))
                ),
                SyncGroupNames.STATUS to dinner.groups.getValue(SyncGroupNames.STATUS)
            )
        )
        syncRecordDao.upsertRecord(unsupportedContent.toEntity())
        val unsupportedResult = projector.projectPlannedEntryKey(planA, unsupportedContent, previousGroupKey = null)
        assertTrue(unsupportedResult.hasUnsupportedRecords)
        assertNull(plannedEntryDao.getPlannedEntryByUuid(planA))
    }

    @Test
    fun reprojectDependentPlansForEntries_clearsLoggedEntryIdWhenEntryBecomesTombstone() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devA).encode()

        syncRecordDao.upsertRecord(entryRecord(entryCanonical, "2026-11-28", EntrySlot.LUNCH, 1_000L, t1).toEntity())
        val entryId = entryDao.insertEntry(
            EntryEntity(
                uuid = entryCanonical,
                slot = EntrySlot.LUNCH.name,
                consumedAt = 1_000L,
                localDate = "2026-11-28",
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        )
        val plan = plannedEntryRecord(
            uuid = planA,
            plannedDate = "2026-11-28",
            slot = EntrySlot.LUNCH,
            status = PlannedEntryStatus.LOGGED,
            loggedEntryUuid = entryCanonical,
            items = listOf(item1 to "Salad"),
            createdAt = 1_000L,
            contentHlc = t1,
            statusHlc = t1,
            lifecycleHlc = t1
        )
        syncRecordDao.upsertRecord(plan.toEntity())
        projector.projectPlannedEntryKey(planA, plan, previousGroupKey = null)
        assertEquals(entryId, plannedEntryDao.getPlannedEntryByUuid(planA)?.plannedEntry?.loggedEntryId)

        // Entry is deleted in sync_records; dependent plan reprojects with null loggedEntryId.
        syncRecordDao.upsertRecord(
            entryRecord(entryCanonical, "2026-11-28", EntrySlot.LUNCH, 1_000L, t1, deletedHlc = t2).toEntity()
        )
        entryDao.deleteEntryById(entryId)
        projector.reprojectDependentPlansForEntries(setOf(entryCanonical))
        assertNull(plannedEntryDao.getPlannedEntryByUuid(planA)?.plannedEntry?.loggedEntryId)
    }

    private fun entryRecord(
        uuid: String,
        localDate: String,
        slot: EntrySlot,
        createdAt: Long,
        headerHlc: String,
        deletedHlc: String? = null
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ENTRY.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                deletedHlc ?: headerHlc,
                SyncRecordMappers.encodeLifecycle(deletedHlc != null)
            ),
            SyncGroupNames.HEADER to SyncGroupRegister(
                headerHlc,
                SyncRecordMappers.encodeEntryHeader(
                    EntryEntity(
                        uuid = uuid,
                        slot = slot.name,
                        consumedAt = createdAt,
                        localDate = localDate,
                        createdAt = createdAt,
                        updatedAt = createdAt
                    )
                )
            )
        )
    )

    private fun plannedEntryRecord(
        uuid: String,
        plannedDate: String,
        slot: EntrySlot,
        status: PlannedEntryStatus,
        loggedEntryUuid: String?,
        items: List<Pair<String, String>>,
        createdAt: Long,
        contentHlc: String,
        statusHlc: String,
        lifecycleHlc: String
    ): SyncRecord {
        val planEntity = PlannedEntryEntity(
            uuid = uuid,
            plannedDate = plannedDate,
            slot = slot.name,
            status = status.name,
            createdAt = createdAt,
            updatedAt = createdAt
        )
        val itemEntities = items.mapIndexed { index, (itemUuid, description) ->
            PlannedEntryItemEntity(
                uuid = itemUuid,
                plannedEntryId = 0L,
                type = ItemType.FOOD.name,
                description = description,
                position = index
            )
        }
        return SyncRecord(
            entityType = SyncEntityType.PLANNED_ENTRY.name,
            entityKey = uuid,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.CONTENT to SyncGroupRegister(
                    contentHlc,
                    SyncRecordMappers.encodePlannedEntryContent(planEntity, itemEntities)
                ),
                SyncGroupNames.STATUS to SyncGroupRegister(
                    statusHlc,
                    SyncRecordMappers.encodePlannedEntryStatus(planEntity, loggedEntryUuid)
                )
            )
        )
    }
}
