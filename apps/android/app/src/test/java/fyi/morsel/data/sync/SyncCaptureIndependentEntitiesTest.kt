package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.MutableClock
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncCaptureIndependentEntitiesTest {
    private lateinit var clock: MutableClock
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var syncRecordDao: FakeSyncRecordDao
    private lateinit var syncBucketStateDao: FakeSyncBucketStateDao
    private lateinit var syncLocalStateDao: FakeSyncLocalStateDao
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedEntryDao: FakePlannedEntryDao
    private lateinit var savedPlaceDao: FakeSavedPlaceDao
    private lateinit var goalDao: FakeGoalDao
    private lateinit var mealBalanceDao: FakeMealBalanceDao

    private var syncEnabled = false
    private var localMutationSignals = 0
    private val selfDeviceId = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"

    private lateinit var writer: SyncRecordWriter
    private lateinit var projector: SyncProjector
    private lateinit var savedPlaceRepo: SavedPlaceRepository
    private lateinit var goalRepo: GoalRepository
    private lateinit var overrideRepo: MealBalanceOverrideRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-27T12:00:00Z"))
        txRunner = RecordingTransactionRunner()
        syncRecordDao = FakeSyncRecordDao()
        syncBucketStateDao = FakeSyncBucketStateDao()
        syncLocalStateDao = FakeSyncLocalStateDao()
        entryDao = FakeEntryDao()
        plannedEntryDao = FakePlannedEntryDao(entryDao)
        savedPlaceDao = FakeSavedPlaceDao(entryDao)
        goalDao = FakeGoalDao()
        mealBalanceDao = FakeMealBalanceDao()
        syncEnabled = false
        localMutationSignals = 0

        writer = SyncRecordWriter(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            hlcClock = PersistentHlcClock(syncLocalStateDao, clock),
            isSyncEnabled = { syncEnabled },
            selfDeviceIdProvider = { selfDeviceId },
            onLocalMutation = { localMutationSignals += 1 }
        )
        projector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            savedPlaceDao = savedPlaceDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao
        )
        savedPlaceRepo = SavedPlaceRepository(savedPlaceDao, txRunner, clock, writer)
        goalRepo = GoalRepository(goalDao, txRunner, clock, writer)
        overrideRepo = MealBalanceOverrideRepository(
            mealBalanceDao = mealBalanceDao,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer,
            itemUuidById = { id -> entryDao.getItemById(id)?.uuid },
            plannedItemUuidById = { id -> plannedEntryDao.getPlannedEntryItemById(id)?.uuid }
        )
    }

    @Test
    fun whenSyncDisabled_allRepositoryWritesAccumulateZeroSyncRows() = runTest {
        syncEnabled = false
        val placeId = savedPlaceRepo.savePlace(label = "Home", latitude = 37.75, longitude = -122.42)
        savedPlaceRepo.updateSavedPlace(placeId, label = "Home 2")
        savedPlaceRepo.deleteSavedPlace(placeId)

        val goalId = goalRepo.createGoal(sampleGoalInput("Eat home"))
        goalRepo.setPinned(goalId, true)
        goalRepo.setStatus(goalId, GoalStatus.PAUSED)
        goalRepo.deleteGoal(goalId)

        overrideRepo.savePhraseOverride("Oatmeal", listOf(PlateCategory.WHOLE_GRAINS))
        overrideRepo.deletePhraseOverride("oatmeal")

        assertTrue(syncRecordDao.getAllRecords().isEmpty())
        assertTrue(syncBucketStateDao.getAllBuckets().isEmpty())
        assertEquals(null, syncLocalStateDao.row)
        assertEquals(0, localMutationSignals)
    }

    @Test
    fun groupHlcBumping_onlyAdvancesGroupsWhoseCanonicalValueChanged() = runTest {
        syncEnabled = true
        val goalId = goalRepo.createGoal(sampleGoalInput("Cook at home", pinned = false))
        val uuid = goalRepo.getGoal(goalId)!!.uuid

        val initialRecord = syncRecordDao.getRecord(SyncEntityType.GOAL.name, uuid)!!.toDomain()
        val initialDefHlc = initialRecord.groups.getValue(SyncGroupNames.DEFINITION).hlc
        val initialStateHlc = initialRecord.groups.getValue(SyncGroupNames.STATE).hlc
        val initialLifecycleHlc = initialRecord.groups.getValue(SyncGroupNames.LIFECYCLE).hlc

        // Pinning the goal changes ONLY `state`, leaving `definition` and `lifecycle` HLCs untouched.
        clock.advance(Duration.ofSeconds(10))
        goalRepo.setPinned(goalId, true)
        val afterPin = syncRecordDao.getRecord(SyncEntityType.GOAL.name, uuid)!!.toDomain()
        assertEquals(initialDefHlc, afterPin.groups.getValue(SyncGroupNames.DEFINITION).hlc)
        assertEquals(initialLifecycleHlc, afterPin.groups.getValue(SyncGroupNames.LIFECYCLE).hlc)
        assertNotEquals(initialStateHlc, afterPin.groups.getValue(SyncGroupNames.STATE).hlc)

        // Writing the exact same pin state again is a no-op (no HLC bump, no extra mutation callback).
        val signalsBefore = localMutationSignals
        clock.advance(Duration.ofSeconds(10))
        goalRepo.setPinned(goalId, true)
        assertEquals(signalsBefore, localMutationSignals)

        // Updating only title changes `definition`, leaving `state` HLC untouched.
        val pinStateHlc = afterPin.groups.getValue(SyncGroupNames.STATE).hlc
        clock.advance(Duration.ofSeconds(10))
        goalRepo.updateGoal(goalId, sampleGoalInput("Cook at home 5x", pinned = true))
        val afterTitle = syncRecordDao.getRecord(SyncEntityType.GOAL.name, uuid)!!.toDomain()
        assertNotEquals(initialDefHlc, afterTitle.groups.getValue(SyncGroupNames.DEFINITION).hlc)
        assertEquals(pinStateHlc, afterTitle.groups.getValue(SyncGroupNames.STATE).hlc)
    }

    @Test
    fun itemPlateOverrides_captureAndDeleteWithPrefixedKeys() = runTest {
        syncEnabled = true
        val entryId = entryDao.insertEntry(
            EntryEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440000",
                consumedAt = 1000L,
                localDate = "2026-11-27",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val itemUuid = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"
        val itemId = entryDao.insertItem(
            ItemEntity(
                uuid = itemUuid,
                entryId = entryId,
                position = 0,
                description = "Acai bowl",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val span = ParsedFoodSpan(
            startIndex = 0,
            endIndex = 4,
            text = "Acai",
            normalizedPhrase = "acai",
            categories = listOf(PlateCategory.FRUITS),
            source = ParseSource.USER_OVERRIDE
        )

        overrideRepo.saveLoggedItemOverride(itemId, "Acai bowl", listOf(span), ParseSource.USER_OVERRIDE)
        val overrideKey = SyncOverrideKey.loggedItem(itemUuid).encode()
        val captured = syncRecordDao.getRecord(SyncEntityType.ITEM_PLATE_OVERRIDE.name, overrideKey)!!.toDomain()
        assertTrue(SyncVisibility.isAlive(captured))

        clock.advance(Duration.ofSeconds(5))
        overrideRepo.clearLoggedItemOverride(itemId)
        val deleted = syncRecordDao.getRecord(SyncEntityType.ITEM_PLATE_OVERRIDE.name, overrideKey)!!.toDomain()
        assertTrue(!SyncVisibility.isAlive(deleted))
    }

    @Test
    fun projectionInvariant_holdsAfterRandomLocalWritesAcrossIndependentRepositories() = runTest {
        syncEnabled = true
        val rng = Random(20261127L)
        val placeIds = ArrayList<Long>()
        val goalIds = ArrayList<Long>()
        val phrases = listOf("oatmeal", "matcha", "salmon", "tofu", "berries")

        repeat(120) { step ->
            clock.advance(Duration.ofSeconds(1))
            when (rng.nextInt(9)) {
                0 -> {
                    val lat = (rng.nextInt(-89_000, 89_000)) / 1000.0
                    val lon = (rng.nextInt(-179_000, 179_000)) / 1000.0
                    val withOsm = rng.nextBoolean()
                    placeIds += savedPlaceRepo.savePlace(
                        label = "Place $step",
                        address = if (rng.nextBoolean()) "Addr $step" else null,
                        latitude = lat,
                        longitude = lon,
                        osmType = if (withOsm) OsmElementType.NODE else null,
                        osmId = if (withOsm) step.toLong() + 1L else null
                    )
                }

                1 -> if (placeIds.isNotEmpty()) {
                    val id = placeIds[rng.nextInt(placeIds.size)]
                    if (savedPlaceRepo.getSavedPlace(id) != null) {
                        savedPlaceRepo.updateSavedPlace(id, label = "Updated place $step")
                    }
                }

                2 -> if (placeIds.isNotEmpty()) {
                    val id = placeIds.removeAt(rng.nextInt(placeIds.size))
                    val deleted = savedPlaceRepo.deleteSavedPlaceReturning(id)
                    if (deleted != null && rng.nextInt(100) < 35) {
                        clock.advance(Duration.ofSeconds(1))
                        placeIds += savedPlaceRepo.restoreSavedPlace(deleted)
                    }
                }

                3 -> {
                    goalIds += goalRepo.createGoal(sampleGoalInput("Goal $step", pinned = rng.nextBoolean()))
                }

                4 -> if (goalIds.isNotEmpty()) {
                    val id = goalIds[rng.nextInt(goalIds.size)]
                    if (goalRepo.getGoal(id) != null) {
                        goalRepo.updateGoal(id, sampleGoalInput("Goal edit $step", pinned = rng.nextBoolean()))
                    }
                }

                5 -> if (goalIds.isNotEmpty()) {
                    val id = goalIds[rng.nextInt(goalIds.size)]
                    val status = GoalStatus.entries[rng.nextInt(GoalStatus.entries.size)]
                    goalRepo.setStatus(id, status)
                }

                6 -> if (goalIds.isNotEmpty()) {
                    val id = goalIds.removeAt(rng.nextInt(goalIds.size))
                    val deleted = goalRepo.deleteGoal(id)
                    if (deleted != null && rng.nextInt(100) < 35) {
                        clock.advance(Duration.ofSeconds(1))
                        goalIds += goalRepo.restoreGoal(deleted)
                    }
                }

                7 -> {
                    val p = phrases[rng.nextInt(phrases.size)]
                    val cat = PlateCategory.entries[rng.nextInt(4)]
                    overrideRepo.savePhraseOverride(p, listOf(cat))
                }

                else -> {
                    val p = phrases[rng.nextInt(phrases.size)]
                    overrideRepo.deletePhraseOverride(p)
                }
            }
        }

        // Snapshot Room tables (ignoring autoincrement id & updated_at which is derived from HLC wallMs on projection).
        val placesBefore = savedPlaceDao.observeSavedPlaces().first()
            .map { it.copy(id = 0L, updatedAt = 0L) }
            .sortedBy { it.uuid }
        val goalsBefore = goalDao.observeAllGoals().first()
            .map { it.copy(id = 0L, updatedAt = 0L) }
            .sortedBy { it.uuid }
        val phrasesBefore = mealBalanceDao.observePhraseOverrides().first()
            .map { it.copy(updatedAt = 0L) }
            .sortedBy { it.normalizedPhrase }

        projector.reprojectAllFromScratch()

        val placesAfter = savedPlaceDao.observeSavedPlaces().first()
            .map { it.copy(id = 0L, updatedAt = 0L) }
            .sortedBy { it.uuid }
        val goalsAfter = goalDao.observeAllGoals().first()
            .map { it.copy(id = 0L, updatedAt = 0L) }
            .sortedBy { it.uuid }
        val phrasesAfter = mealBalanceDao.observePhraseOverrides().first()
            .map { it.copy(updatedAt = 0L) }
            .sortedBy { it.normalizedPhrase }

        assertEquals(placesBefore, placesAfter)
        assertEquals(goalsBefore, goalsAfter)
        assertEquals(phrasesBefore, phrasesAfter)
        assertTrue(syncBucketStateDao.getDirtyBuckets().isNotEmpty())
    }

    private fun sampleGoalInput(title: String, pinned: Boolean = false): GoalInput = GoalInput(
        title = title,
        category = GoalCategory.PREPARATION,
        operator = GoalOperator.AT_LEAST,
        targetCount = 4,
        targetUnit = GoalTargetUnit.ENTRIES,
        period = GoalPeriod.WEEKLY,
        preparations = setOf(Preparation.HOMEMADE),
        slot = EntrySlot.DINNER,
        startDate = LocalDate.of(2026, 11, 22),
        status = GoalStatus.ACTIVE,
        pinnedToHome = pinned
    )
}
