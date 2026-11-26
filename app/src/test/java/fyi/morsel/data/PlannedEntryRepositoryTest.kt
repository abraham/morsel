package fyi.morsel.data

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlannedEntryRepositoryTest {
    private lateinit var clock: MutableClock
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedDao: FakePlannedEntryDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var entryRepository: EntryRepository
    private lateinit var repository: PlannedEntryRepository
    private var foodChangedCalls = 0
    private val loggedPlannedSlots = mutableListOf<EntrySlot>()

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-22T14:00:00Z"), ZoneOffset.UTC)
        foodChangedCalls = 0
        loggedPlannedSlots.clear()
        lateinit var plannedDaoRef: FakePlannedEntryDao
        entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        txRunner = RecordingTransactionRunner()
        entryRepository = EntryRepository(
            entryDao = entryDao,
            transactionRunner = txRunner,
            clock = clock,
            onFoodItemsChanged = { foodChangedCalls += 1 },
            plannedEntryDao = plannedDao
        )
        repository = PlannedEntryRepository(
            plannedEntryDao = plannedDao,
            entryRepository = entryRepository,
            transactionRunner = txRunner,
            clock = clock,
            onPlannedSlotLogged = { slot -> loggedPlannedSlots += slot }
        )
    }

    @Test
    fun createPlannedEntries_materializesIndependentMultiItemRowsPerDateWithSharedBatchId() = runTest {
        val start = LocalDate.of(2026, 11, 22)
        val result = repository.createPlannedEntries(
            schedule = PlannedScheduleSpec.Span(startDate = start, dayCount = 7),
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(8, 15, 45),
            items = listOf(
                PlannedItemInput(
                    type = ItemType.FOOD,
                    description = "  Granola, frozen blueberries, and greek yogurt  "
                ),
                PlannedItemInput(
                    type = ItemType.DRINK,
                    description = "Black coffee"
                )
            )
        )

        assertEquals(4, UUID.fromString(result.batchId).version())
        assertEquals(7, result.plannedEntryIds.size)
        assertEquals(0, foodChangedCalls)

        val batch = repository.getPlannedEntriesByBatch(result.batchId)
        assertEquals(7, batch.size)
        assertEquals((0L..6L).map(start::plusDays), batch.map { it.plannedDate })
        assertEquals(7, batch.map { it.uuid }.distinct().size)
        batch.forEach { entry ->
            assertEquals(result.batchId, entry.batchId)
            assertEquals(EntrySlot.BREAKFAST, entry.slot)
            assertEquals(LocalTime.of(8, 15), entry.plannedTime)
            assertEquals(PlannedEntryStatus.PLANNED, entry.status)
            assertNull(entry.loggedEntryId)
            assertNull(entry.loggedAsPlanned)
            assertTrue(entry.hasFood)
            assertTrue(entry.hasDrink)
            assertEquals(
                listOf("Granola, frozen blueberries, and greek yogurt", "Black coffee"),
                entry.items.map { it.description }
            )
            assertEquals(listOf(0, 1), entry.items.map { it.position })
        }

        // Batch Undo removes all 7 rows atomically.
        assertEquals(7, repository.deleteBatch(result.batchId))
        assertTrue(repository.observeAllPlannedEntries().first().isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun createPlannedEntries_rejectsEmptyDates() = runTest {
        repository.createPlannedEntries(
            dates = emptyList(),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "Salad"))
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createPlannedEntries_rejectsMoreThan30Dates() = runTest {
        val start = LocalDate.of(2026, 11, 22)
        repository.createPlannedEntries(
            dates = List(31) { start.plusDays(it.toLong()) },
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "Salad"))
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createPlannedEntries_rejectsBlankDescription() = runTest {
        repository.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "   "))
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createPlannedEntries_rejectsDescriptionOver500Characters() = runTest {
        repository.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "a".repeat(501)))
        )
    }

    @Test
    fun updatePlannedEntry_onlyAffectsTargetDayWithoutMutatingSiblingsInBatch() = runTest {
        val batch = repository.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 23)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(description = "Oatmeal"))
        )

        clock.advance(Duration.ofMinutes(10))
        repository.updatePlannedEntry(
            plannedEntryId = batch.plannedEntryIds[0],
            plannedDate = LocalDate.of(2026, 11, 24),
            slot = EntrySlot.LUNCH,
            plannedTime = LocalTime.of(12, 30),
            items = listOf(
                PlannedItemInput(ItemType.FOOD, "Chicken bowl"),
                PlannedItemInput(ItemType.DRINK, "Iced matcha")
            )
        )

        val edited = repository.getPlannedEntry(batch.plannedEntryIds[0])!!
        val untouched = repository.getPlannedEntry(batch.plannedEntryIds[1])!!
        assertEquals(LocalDate.of(2026, 11, 24), edited.plannedDate)
        assertEquals(EntrySlot.LUNCH, edited.slot)
        assertEquals(LocalTime.of(12, 30), edited.plannedTime)
        assertEquals(listOf("Chicken bowl", "Iced matcha"), edited.items.map { it.description })
        assertEquals(LocalDate.of(2026, 11, 23), untouched.plannedDate)
        assertEquals(EntrySlot.BREAKFAST, untouched.slot)
        assertEquals(listOf("Oatmeal"), untouched.items.map { it.description })
    }

    @Test
    fun logPlannedEntry_andUndo_atomicallyCreateAndRevertLinkedLogEntry() = runTest {
        val today = LocalDate.of(2026, 11, 22)
        val batch = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(
                PlannedItemInput(ItemType.FOOD, "Granola and yogurt"),
                PlannedItemInput(ItemType.DRINK, "Black coffee")
            )
        )
        val plannedId = batch.plannedEntryIds.single()

        // Planned entries never count as eaten food before being logged.
        assertFalse(
            entryRepository.hasFoodConsumedBetween(
                clock.instant().minus(Duration.ofHours(2)),
                clock.instant().plus(Duration.ofHours(2))
            )
        )

        val logged = repository.logPlannedEntry(plannedId, zoneId = ZoneOffset.UTC)
        assertTrue(logged.loggedAsPlanned)
        assertEquals(1, foodChangedCalls)

        val updatedPlan = repository.getPlannedEntry(plannedId)!!
        assertEquals(PlannedEntryStatus.LOGGED, updatedPlan.status)
        assertEquals(logged.entryId, updatedPlan.loggedEntryId)
        assertEquals(true, updatedPlan.loggedAsPlanned)

        val createdEntry = entryRepository.getEntry(logged.entryId)!!
        assertEquals(EntrySlot.BREAKFAST, createdEntry.slot)
        assertEquals(clock.instant(), createdEntry.consumedAt)
        assertEquals(listOf("Granola and yogurt", "Black coffee"), createdEntry.items.map { it.description })
        assertTrue(
            entryRepository.hasFoodConsumedBetween(
                clock.instant().minus(Duration.ofMinutes(5)),
                clock.instant().plus(Duration.ofMinutes(5))
            )
        )

        // Immediate Undo deletes the created LogEntry and restores PLANNED atomically.
        val undoneEntry = repository.undoLogPlannedEntry(plannedId)
        assertNotNull(undoneEntry)
        assertEquals(logged.entryId, undoneEntry!!.id)
        assertEquals(2, foodChangedCalls)
        assertNull(entryRepository.getEntry(logged.entryId))

        val revertedPlan = repository.getPlannedEntry(plannedId)!!
        assertEquals(PlannedEntryStatus.PLANNED, revertedPlan.status)
        assertNull(revertedPlan.loggedEntryId)
        assertNull(revertedPlan.loggedAsPlanned)
    }

    @Test
    fun logPlannedEntry_yesterdayCatchUpUsesPlannedDateAndEffectiveTime() = runTest {
        val zone = ZoneId.of("America/Chicago")
        val yesterday = LocalDate.of(2026, 11, 21)
        val plannedId = repository.createPlannedEntries(
            dates = listOf(yesterday),
            slot = EntrySlot.DINNER,
            plannedTime = LocalTime.of(19, 15),
            items = listOf(PlannedItemInput(description = "Pasta"))
        ).plannedEntryIds.single()

        val result = repository.logPlannedEntry(plannedId, zoneId = zone)
        val entry = entryRepository.getEntry(result.entryId)!!
        val expectedInstant = yesterday.atTime(19, 15).atZone(zone).toInstant()
        assertEquals(expectedInstant, entry.consumedAt)
    }

    @Test
    fun logPlannedEntryFromEditor_tracksEditedVsAsPlannedAndPreservesLoggedWhenEntryDeletedLater() = runTest {
        val today = LocalDate.of(2026, 11, 22)
        val plannedId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "Chicken salad"))
        ).plannedEntryIds.single()

        val result = repository.logPlannedEntryFromEditor(
            plannedEntryId = plannedId,
            slot = EntrySlot.LUNCH,
            consumedAt = clock.instant(),
            location = EntryLocation(label = "Sweetgreen", source = LocationSource.MANUAL),
            items = listOf(
                NewItemInput(
                    type = ItemType.FOOD,
                    preparation = Preparation.TAKEOUT,
                    description = "Harvest bowl",
                    photoFileNames = listOf("bowl.enc")
                )
            )
        )

        assertFalse(result.loggedAsPlanned)
        val loggedPlan = repository.getPlannedEntry(plannedId)!!
        assertEquals(PlannedEntryStatus.LOGGED, loggedPlan.status)
        assertEquals(result.entryId, loggedPlan.loggedEntryId)
        assertEquals(false, loggedPlan.loggedAsPlanned)

        // Deleting the linked LogEntry later clears loggedEntryId (ON DELETE SET NULL) without resurrecting PLANNED.
        entryRepository.deleteEntry(result.entryId)
        val afterDelete = repository.getPlannedEntry(plannedId)!!
        assertEquals(PlannedEntryStatus.LOGGED, afterDelete.status)
        assertNull(afterDelete.loggedEntryId)
        assertEquals(false, afterDelete.loggedAsPlanned)
    }

    @Test
    fun logPlannedEntry_rejectsAlreadyLoggedPlan() = runTest {
        val plannedId = repository.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(description = "Toast"))
        ).plannedEntryIds.single()

        repository.logPlannedEntry(plannedId)
        assertEquals(listOf(EntrySlot.BREAKFAST), loggedPlannedSlots)
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.logPlannedEntry(plannedId)
            }
        }
        assertEquals(listOf(EntrySlot.BREAKFAST), loggedPlannedSlots)
    }

    @Test
    fun logPlannedEntry_notifiesOnlyWhenLoggedForTodayIncludingDrinkOnlyPlans() = runTest {
        val zone = ZoneId.of("America/Chicago")
        val today = LocalDate.of(2026, 11, 22)
        val yesterday = today.minusDays(1)
        val tomorrow = today.plusDays(1)

        val yesterdayId = repository.createPlannedEntries(
            dates = listOf(yesterday),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Yesterday oats"))
        ).plannedEntryIds.single()
        val tomorrowId = repository.createPlannedEntries(
            dates = listOf(tomorrow),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Tomorrow salad"))
        ).plannedEntryIds.single()
        val todayDrinkId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.MORNING_SNACK,
            items = listOf(PlannedItemInput(ItemType.DRINK, "Iced matcha"))
        ).plannedEntryIds.single()

        repository.logPlannedEntry(yesterdayId, zoneId = zone)
        repository.logPlannedEntry(tomorrowId, zoneId = zone)
        assertTrue(loggedPlannedSlots.isEmpty())

        repository.logPlannedEntry(todayDrinkId, zoneId = zone)
        assertEquals(listOf(EntrySlot.MORNING_SNACK), loggedPlannedSlots)
    }

    @Test
    fun logPlannedEntryFromEditor_notifiesMatchingAndChangedTodaySlotsOnly() = runTest {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 11, 22)
        val yesterday = today.minusDays(1)

        val todayClearedSlotId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Yogurt"))
        ).plannedEntryIds.single()
        val todayChangedSlotId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.MORNING_SNACK,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Apple"))
        ).plannedEntryIds.single()
        val yesterdayPastId = repository.createPlannedEntries(
            dates = listOf(yesterday),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Soup"))
        ).plannedEntryIds.single()
        val yesterdayMovedToTodayId = repository.createPlannedEntries(
            dates = listOf(yesterday),
            slot = EntrySlot.AFTERNOON_SNACK,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Trail mix"))
        ).plannedEntryIds.single()

        repository.logPlannedEntryFromEditor(
            plannedEntryId = todayClearedSlotId,
            slot = null,
            consumedAt = clock.instant(),
            location = null,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Yogurt")),
            zoneId = zone
        )
        assertEquals(listOf(EntrySlot.BREAKFAST), loggedPlannedSlots)

        loggedPlannedSlots.clear()
        repository.logPlannedEntryFromEditor(
            plannedEntryId = todayChangedSlotId,
            slot = EntrySlot.LUNCH,
            consumedAt = clock.instant(),
            location = null,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Apple")),
            zoneId = zone
        )
        assertEquals(setOf(EntrySlot.MORNING_SNACK, EntrySlot.LUNCH), loggedPlannedSlots.toSet())

        loggedPlannedSlots.clear()
        repository.logPlannedEntryFromEditor(
            plannedEntryId = yesterdayPastId,
            slot = EntrySlot.DINNER,
            consumedAt = yesterday.atTime(18, 30).atZone(zone).toInstant(),
            location = null,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Soup")),
            zoneId = zone
        )
        assertTrue(loggedPlannedSlots.isEmpty())

        repository.logPlannedEntryFromEditor(
            plannedEntryId = yesterdayMovedToTodayId,
            slot = EntrySlot.AFTERNOON_SNACK,
            consumedAt = clock.instant(),
            location = null,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Trail mix")),
            zoneId = zone
        )
        assertEquals(listOf(EntrySlot.AFTERNOON_SNACK), loggedPlannedSlots)
    }

    @Test
    fun skipUnskipDeleteAndRestorePlannedEntry() = runTest {
        val plannedId = repository.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.AFTERNOON_SNACK,
            items = listOf(PlannedItemInput(description = "Apple and peanut butter"))
        ).plannedEntryIds.single()

        assertTrue(repository.skipPlannedEntry(plannedId))
        assertEquals(PlannedEntryStatus.SKIPPED, repository.getPlannedEntry(plannedId)!!.status)

        assertTrue(repository.unskipPlannedEntry(plannedId))
        assertEquals(PlannedEntryStatus.PLANNED, repository.getPlannedEntry(plannedId)!!.status)

        val deleted = repository.deletePlannedEntry(plannedId)!!
        assertNull(repository.getPlannedEntry(plannedId))

        val restoredId = repository.restorePlannedEntry(deleted)
        assertEquals(plannedId, restoredId)
        assertEquals(deleted, repository.getPlannedEntry(plannedId))
    }

    @Test
    fun skipPlannedForDateAndSlot_skipsOnlyMatchingPlannedEntryForThatDateAndSlot() = runTest {
        val today = LocalDate.of(2026, 11, 22)
        val tomorrow = today.plusDays(1)

        val todayBreakfastAlreadyLogged = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(description = "Coffee"))
        ).plannedEntryIds.single()
        repository.logPlannedEntry(todayBreakfastAlreadyLogged)
        val todayBreakfastPlanned = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(description = "Oatmeal"))
        ).plannedEntryIds.single()
        val todayLunch = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "Salad"))
        ).plannedEntryIds.single()
        val tomorrowBreakfast = repository.createPlannedEntries(
            dates = listOf(tomorrow),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(description = "Yogurt"))
        ).plannedEntryIds.single()

        val skippedCount = repository.skipPlannedForDateAndSlot(today, EntrySlot.BREAKFAST)

        assertEquals(1, skippedCount)
        assertEquals(PlannedEntryStatus.SKIPPED, repository.getPlannedEntry(todayBreakfastPlanned)!!.status)
        assertEquals(PlannedEntryStatus.LOGGED, repository.getPlannedEntry(todayBreakfastAlreadyLogged)!!.status)
        assertEquals(PlannedEntryStatus.PLANNED, repository.getPlannedEntry(todayLunch)!!.status)
        assertEquals(PlannedEntryStatus.PLANNED, repository.getPlannedEntry(tomorrowBreakfast)!!.status)
    }

    @Test
    fun createAndUpdatePlannedEntries_enforceUniquePlannedSlotPerDay() = runTest {
        val today = LocalDate.of(2026, 11, 22)
        val tomorrow = today.plusDays(1)

        val firstBreakfastId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(8, 0),
            items = listOf(PlannedItemInput(description = "Toast"))
        ).plannedEntryIds.single()

        // Planning another Breakfast for the same day replaces the existing active PLANNED slot.
        val replacementBreakfastId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(8, 30),
            items = listOf(PlannedItemInput(description = "Oatmeal"))
        ).plannedEntryIds.single()

        assertNull(repository.getPlannedEntry(firstBreakfastId))
        val activeToday = repository.getNextPlannedForDateAndSlot(today, EntrySlot.BREAKFAST)
        assertEquals(replacementBreakfastId, activeToday?.id)
        assertEquals("Oatmeal", activeToday?.items?.single()?.description)

        // Updating another planned entry onto (today, BREAKFAST) overwrites the previous active plan.
        val tomorrowLunchId = repository.createPlannedEntries(
            dates = listOf(tomorrow),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "Smoothie bowl"))
        ).plannedEntryIds.single()

        repository.updatePlannedEntry(
            plannedEntryId = tomorrowLunchId,
            plannedDate = today,
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(9, 0),
            items = listOf(PlannedItemInput(description = "Smoothie bowl"))
        )

        assertNull(repository.getPlannedEntry(replacementBreakfastId))
        assertEquals(tomorrowLunchId, repository.getNextPlannedForDateAndSlot(today, EntrySlot.BREAKFAST)?.id)
    }

    @Test
    fun manuallyLoggingMealThroughEntryRepository_replacesPlannedSlotAndDismissesReminder() = runTest {
        val today = LocalDate.of(2026, 11, 22)
        val dismissedSlots = mutableListOf<EntrySlot>()
        val repoWithDismiss = EntryRepository(
            entryDao = entryDao,
            transactionRunner = txRunner,
            clock = clock,
            plannedEntryDao = plannedDao,
            onSlotLoggedToday = dismissedSlots::add
        )
        val plannedId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Chicken salad"))
        ).plannedEntryIds.single()

        // User manually adds Lunch through the FAB with a different meal -> replaces planned Lunch slot.
        val loggedEntryId = repoWithDismiss.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = clock.instant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Veggie tacos")),
            zoneId = ZoneOffset.UTC
        )

        val resolvedPlan = repository.getPlannedEntry(plannedId)!!
        assertEquals(PlannedEntryStatus.LOGGED, resolvedPlan.status)
        assertEquals(loggedEntryId, resolvedPlan.loggedEntryId)
        assertEquals(false, resolvedPlan.loggedAsPlanned)
        assertNull(repository.getNextPlannedForDateAndSlot(today, EntrySlot.LUNCH))
        assertEquals(listOf(EntrySlot.LUNCH), dismissedSlots)

        // When manual log matches planned items, loggedAsPlanned is recorded as true.
        val dinnerPlanId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Salmon and rice"))
        ).plannedEntryIds.single()
        val dinnerEntryId = repoWithDismiss.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = clock.instant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "salmon and rice")),
            zoneId = ZoneOffset.UTC
        )
        val resolvedDinner = repository.getPlannedEntry(dinnerPlanId)!!
        assertEquals(PlannedEntryStatus.LOGGED, resolvedDinner.status)
        assertEquals(dinnerEntryId, resolvedDinner.loggedEntryId)
        assertEquals(true, resolvedDinner.loggedAsPlanned)
    }

    @Test
    fun observeVisiblePlannedEntries_includesYesterdayTodayAndFutureButHidesOlderUnresolvedAndNonPlanned() = runTest {
        val today = LocalDate.of(2026, 11, 22)
        val twoDaysAgo = today.minusDays(2)
        val yesterday = today.minusDays(1)
        val tomorrow = today.plusDays(1)

        val oldId = repository.createPlannedEntries(
            dates = listOf(twoDaysAgo),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(description = "Old breakfast"))
        ).plannedEntryIds.single()
        val yesterdayId = repository.createPlannedEntries(
            dates = listOf(yesterday),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(description = "Yesterday dinner"))
        ).plannedEntryIds.single()
        val todaySkippedId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.MORNING_SNACK,
            items = listOf(PlannedItemInput(description = "Skipped snack"))
        ).plannedEntryIds.single()
        val todayPlannedId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(description = "Today lunch"))
        ).plannedEntryIds.single()
        val tomorrowId = repository.createPlannedEntries(
            dates = listOf(tomorrow),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(description = "Tomorrow breakfast"))
        ).plannedEntryIds.single()

        repository.skipPlannedEntry(todaySkippedId)

        val visible = repository.observeVisiblePlannedEntries(today).first()
        assertEquals(listOf(tomorrowId, todayPlannedId, yesterdayId), visible.map { it.id })

        // Old unresolved plans remain persisted and queryable for Signals.
        val all = repository.observeAllPlannedEntries().first()
        assertTrue(all.any { it.id == oldId })
    }

    @Test
    fun getNextPlannedForDateAndSlot_returnsActivePlanAndIgnoresLoggedOrSkipped() = runTest {
        val today = LocalDate.of(2026, 11, 22)
        val firstId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(9, 0),
            items = listOf(PlannedItemInput(description = "First breakfast"))
        ).plannedEntryIds.single()
        assertEquals(firstId, repository.getNextPlannedForDateAndSlot(today, EntrySlot.BREAKFAST)?.id)

        repository.skipPlannedEntry(firstId)
        assertNull(repository.getNextPlannedForDateAndSlot(today, EntrySlot.BREAKFAST))

        val secondId = repository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(7, 30),
            items = listOf(PlannedItemInput(description = "Replacement breakfast"))
        ).plannedEntryIds.single()
        assertEquals(secondId, repository.getNextPlannedForDateAndSlot(today, EntrySlot.BREAKFAST)?.id)

        repository.logPlannedEntry(secondId)
        assertNull(repository.getNextPlannedForDateAndSlot(today, EntrySlot.BREAKFAST))
    }

    @Test
    fun getRecentMealSuggestions_mergesLoggedAndPlannedDeduplicatesCaseInsensitivelyAndInfersSlot() = runTest {
        val zone = ZoneOffset.UTC
        // Older logged item at 08:10 without explicit slot -> infers BREAKFAST.
        entryRepository.createEntry(
            slot = null,
            consumedAt = Instant.parse("2026-11-20T08:10:00Z"),
            items = listOf(NewItemInput(ItemType.FOOD, description = "avocado toast"))
        )
        // Newer logged item at 12:20 with explicit slot.
        entryRepository.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = Instant.parse("2026-11-21T12:20:00Z"),
            items = listOf(
                NewItemInput(ItemType.FOOD, description = "Ramen"),
                NewItemInput(ItemType.DRINK, description = "Matcha latte")
            )
        )
        // Newest planned item repeats "Avocado Toast" with updated casing.
        clock.advance(Duration.ofMinutes(5))
        repository.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 23)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Avocado Toast"))
        )

        val suggestions = repository.getRecentMealSuggestions(limit = 12, zoneId = zone)
        assertEquals(3, suggestions.size)
        assertEquals(
            RecentMealSuggestion("Avocado Toast", ItemType.FOOD, EntrySlot.BREAKFAST),
            suggestions[0]
        )
        assertEquals(
            setOf(
                RecentMealSuggestion("Ramen", ItemType.FOOD, EntrySlot.LUNCH),
                RecentMealSuggestion("Matcha latte", ItemType.DRINK, EntrySlot.LUNCH)
            ),
            suggestions.drop(1).toSet()
        )
        assertNotEquals(suggestions[1].description, suggestions[2].description)
    }

    @Test
    fun replaceWeekPlanAndUndo_atomicallyReplacesActivePlansWhilePreservingLoggedAndSkipped() = runTest {
        val mon = LocalDate.of(2026, 11, 30)
        val tue = mon.plusDays(1)
        val wed = mon.plusDays(2)
        val sun = mon.plusDays(6)

        // Pre-existing state inside target week: 1 active PLANNED, 1 LOGGED, 1 SKIPPED.
        val existingPlannedId = repository.createPlannedEntries(
            dates = listOf(mon),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Old toast"))
        ).plannedEntryIds.single()
        val loggedPlanId = repository.createPlannedEntries(
            dates = listOf(mon),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Logged lunch"))
        ).plannedEntryIds.single()
        repository.logPlannedEntry(loggedPlanId)
        val skippedPlanId = repository.createPlannedEntries(
            dates = listOf(tue),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Skipped dinner"))
        ).plannedEntryIds.single()
        repository.skipPlannedEntry(skippedPlanId)

        val saveResult = repository.replaceWeekPlan(
            startDate = mon,
            endDate = sun,
            entries = listOf(
                WeekSlotDraft(
                    date = mon,
                    slot = EntrySlot.BREAKFAST,
                    items = listOf(PlannedItemInput(ItemType.FOOD, "Overnight oats")),
                    plannedTime = LocalTime.of(7, 30)
                ),
                WeekSlotDraft(
                    date = wed,
                    slot = EntrySlot.DINNER,
                    items = listOf(PlannedItemInput(ItemType.FOOD, "Salmon bowl"))
                ),
                // Empty draft slots are ignored cleanly.
                WeekSlotDraft(date = tue, slot = EntrySlot.BREAKFAST, items = emptyList())
            )
        )

        assertEquals(2, saveResult.savedCount)
        assertEquals(1, saveResult.removedCount)
        assertEquals(listOf(existingPlannedId), saveResult.previousPlans.map { it.id })
        assertNull(repository.getPlannedEntry(existingPlannedId))
        assertEquals(PlannedEntryStatus.LOGGED, repository.getPlannedEntry(loggedPlanId)!!.status)
        assertEquals(PlannedEntryStatus.SKIPPED, repository.getPlannedEntry(skippedPlanId)!!.status)
        assertEquals(
            "Overnight oats",
            repository.getNextPlannedForDateAndSlot(mon, EntrySlot.BREAKFAST)!!.items.single().description
        )
        assertEquals(
            "Salmon bowl",
            repository.getNextPlannedForDateAndSlot(wed, EntrySlot.DINNER)!!.items.single().description
        )

        // Undoing atomically removes the new batch and restores the exact prior active plan.
        repository.undoReplaceWeekPlan(saveResult.batchId, saveResult.previousPlans)

        assertEquals(
            "Old toast",
            repository.getNextPlannedForDateAndSlot(mon, EntrySlot.BREAKFAST)!!.items.single().description
        )
        assertNull(repository.getNextPlannedForDateAndSlot(wed, EntrySlot.DINNER))
        assertEquals(PlannedEntryStatus.LOGGED, repository.getPlannedEntry(loggedPlanId)!!.status)
        assertEquals(PlannedEntryStatus.SKIPPED, repository.getPlannedEntry(skippedPlanId)!!.status)
    }
}
