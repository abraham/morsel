package fyi.morsel.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextWeekPlanSeedBuilderTest {
    private val utc = ZoneOffset.UTC
    private val baseNow = Instant.parse("2026-11-26T12:00:00Z") // Thursday, Nov 26, 2026

    @Test
    fun defaultTargetWeekStart_respectsLocaleFirstDayOfWeek() {
        val thursday = LocalDate.of(2026, 11, 26)
        assertEquals(
            LocalDate.of(2026, 11, 29),
            NextWeekPlanSeedBuilder.defaultTargetWeekStart(thursday, DayOfWeek.SUNDAY)
        )
        assertEquals(
            LocalDate.of(2026, 11, 30),
            NextWeekPlanSeedBuilder.defaultTargetWeekStart(thursday, DayOfWeek.MONDAY)
        )
    }

    @Test
    fun build_enforcesStrictFiveTierSeedPrecedenceAndExcludesSkippedPlans() {
        // Target week: Mon Nov 30 .. Sun Dec 6; Previous week: Mon Nov 23 .. Sun Nov 29.
        val targetStart = LocalDate.of(2026, 11, 30)
        val today = LocalDate.of(2026, 11, 26)
        val prevMon = LocalDate.of(2026, 11, 23)
        val prevTue = LocalDate.of(2026, 11, 24)
        val prevSat = LocalDate.of(2026, 11, 28)

        val loggedEntries = listOf(
            // Mon BREAKFAST logged explicitly (with photo, location, preparation -> none carried over).
            logEntry(
                id = 1L,
                date = prevMon,
                time = LocalTime.of(8, 15),
                slot = EntrySlot.BREAKFAST,
                items = listOf(
                    Triple(ItemType.FOOD, "Oatmeal and berries", Preparation.HOMEMADE),
                    Triple(ItemType.DRINK, "Black coffee", Preparation.HOMEMADE)
                )
            ),
            // Tue unslotted FOOD entry at 12:30 -> inferred as LUNCH (Priority 4).
            logEntry(
                id = 2L,
                date = prevTue,
                time = LocalTime.of(12, 30),
                slot = null,
                items = listOf(Triple(ItemType.FOOD, "Turkey wrap", Preparation.TAKEOUT))
            ),
            // Tue unslotted DRINK-only entry at 08:30 -> must NOT infer into BREAKFAST.
            logEntry(
                id = 3L,
                date = prevTue,
                time = LocalTime.of(8, 30),
                slot = null,
                items = listOf(Triple(ItemType.DRINK, "Water", null))
            )
        )

        val plannedEntries = listOf(
            // Target Mon BREAKFAST already planned -> Priority 1 beats previous week's logged breakfast!
            plannedEntry(
                id = 10L,
                date = targetStart,
                slot = EntrySlot.BREAKFAST,
                plannedTime = LocalTime.of(7, 45),
                status = PlannedEntryStatus.PLANNED,
                items = listOf(ItemType.FOOD to "Overnight oats")
            ),
            // Prev Mon BREAKFAST also had a LOGGED plan -> Priority 1 still wins for target Mon BREAKFAST.
            plannedEntry(
                id = 11L,
                date = prevMon,
                slot = EntrySlot.BREAKFAST,
                status = PlannedEntryStatus.LOGGED,
                items = listOf(ItemType.FOOD to "Old planned breakfast")
            ),
            // Prev Mon LUNCH was SKIPPED -> must NOT carry forward!
            plannedEntry(
                id = 12L,
                date = prevMon,
                slot = EntrySlot.LUNCH,
                status = PlannedEntryStatus.SKIPPED,
                items = listOf(ItemType.FOOD to "Skipped salad")
            ),
            // Prev Sat DINNER is still PLANNED (future weekend) -> Priority 3 carries forward with its time!
            plannedEntry(
                id = 13L,
                date = prevSat,
                slot = EntrySlot.DINNER,
                plannedTime = LocalTime.of(19, 0),
                status = PlannedEntryStatus.PLANNED,
                items = listOf(ItemType.FOOD to "Roast chicken")
            )
        )

        // Also seed a prev Tue DINNER logged entry to verify Priority 2 (logged) directly.
        val allLogged = loggedEntries + logEntry(
            id = 4L,
            date = prevTue,
            time = LocalTime.of(18, 45),
            slot = EntrySlot.DINNER,
            items = listOf(Triple(ItemType.FOOD, "Salmon and rice", Preparation.HOMEMADE))
        )

        val draft = NextWeekPlanSeedBuilder.build(
            targetWeekStart = targetStart,
            today = today,
            zoneId = utc,
            loggedEntries = allLogged,
            plannedEntries = plannedEntries,
            sourceWeeksBack = 1
        )

        assertEquals(7, draft.days.size)
        assertTrue(draft.days.all { it.isEditable })

        // Priority 1: Existing target plan preserved for Mon Nov 30 BREAKFAST.
        val targetMonBreakfast = draft.days[0].slots[EntrySlot.BREAKFAST]!!
        assertEquals(WeekSlotSeedSource.EXISTING_TARGET_PLAN, targetMonBreakfast.source)
        assertEquals(listOf(PlannedItemInput(ItemType.FOOD, "Overnight oats")), targetMonBreakfast.items)
        assertEquals(LocalTime.of(7, 45), targetMonBreakfast.plannedTime)

        // Skipped prev Mon LUNCH stays empty.
        val targetMonLunch = draft.days[0].slots[EntrySlot.LUNCH]!!
        assertEquals(WeekSlotSeedSource.EMPTY, targetMonLunch.source)
        assertTrue(targetMonLunch.isEmpty)

        // Priority 2: Logged explicit slot from prev Tue DINNER.
        val targetTueDinner = draft.days[1].slots[EntrySlot.DINNER]!!
        assertEquals(WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED, targetTueDinner.source)
        assertEquals(listOf(PlannedItemInput(ItemType.FOOD, "Salmon and rice")), targetTueDinner.items)
        assertNull(targetTueDinner.plannedTime)

        // Priority 3: Upcoming planned Sat DINNER carried forward with custom plannedTime.
        val targetSatDinner = draft.days[5].slots[EntrySlot.DINNER]!!
        assertEquals(WeekSlotSeedSource.PREVIOUS_WEEK_PLANNED, targetSatDinner.source)
        assertEquals(listOf(PlannedItemInput(ItemType.FOOD, "Roast chicken")), targetSatDinner.items)
        assertEquals(LocalTime.of(19, 0), targetSatDinner.plannedTime)

        // Priority 4: Unslotted FOOD entry inferred into Tue LUNCH; unslotted DRINK-only ignored for BREAKFAST.
        val targetTueLunch = draft.days[1].slots[EntrySlot.LUNCH]!!
        assertEquals(WeekSlotSeedSource.PREVIOUS_WEEK_INFERRED, targetTueLunch.source)
        assertEquals(listOf(PlannedItemInput(ItemType.FOOD, "Turkey wrap")), targetTueLunch.items)
        assertTrue(draft.days[1].slots[EntrySlot.BREAKFAST]!!.isEmpty)
    }

    @Test
    fun build_currentWeekMarksPastDaysReadOnlyAndBlankSourceClearsEditableSlots() {
        val currentWeekStart = LocalDate.of(2026, 11, 23) // Mon
        val today = LocalDate.of(2026, 11, 26) // Thu

        val existingPlan = plannedEntry(
            id = 20L,
            date = LocalDate.of(2026, 11, 27),
            slot = EntrySlot.LUNCH,
            status = PlannedEntryStatus.PLANNED,
            items = listOf(ItemType.FOOD to "Existing Friday lunch")
        )

        val currentDraft = NextWeekPlanSeedBuilder.build(
            targetWeekStart = currentWeekStart,
            today = today,
            zoneId = utc,
            loggedEntries = emptyList(),
            plannedEntries = listOf(existingPlan),
            sourceWeeksBack = 1
        )
        assertFalse(currentDraft.days[0].isEditable) // Mon
        assertFalse(currentDraft.days[2].isEditable) // Wed
        assertTrue(currentDraft.days[3].isEditable) // Thu (today)
        assertTrue(currentDraft.days[4].isEditable) // Fri
        assertEquals(WeekSlotSeedSource.EXISTING_TARGET_PLAN, currentDraft.days[4].slots[EntrySlot.LUNCH]!!.source)

        // Blank base clears editable slots cleanly.
        val blankDraft = NextWeekPlanSeedBuilder.build(
            targetWeekStart = currentWeekStart,
            today = today,
            zoneId = utc,
            loggedEntries = emptyList(),
            plannedEntries = listOf(existingPlan),
            sourceWeeksBack = null
        )
        assertTrue(blankDraft.editablePopulatedSlots.isEmpty())
    }

    private fun logEntry(
        id: Long,
        date: LocalDate,
        time: LocalTime,
        slot: EntrySlot?,
        items: List<Triple<ItemType, String, Preparation?>>
    ): LogEntry {
        val instant = date.atTime(time).atZone(utc).toInstant()
        return LogEntry(
            id = id,
            uuid = "00000000-0000-4000-8000-%012d".format(id),
            slot = slot,
            consumedAt = instant,
            location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
            createdAt = instant,
            updatedAt = instant,
            items = items.mapIndexed { idx, (type, desc, prep) ->
                LogItem(
                    id = id * 100 + idx,
                    uuid = "00000000-0000-4000-9000-%012d".format(id * 100 + idx),
                    entryId = id,
                    position = idx,
                    type = type,
                    preparation = prep,
                    description = desc,
                    createdAt = instant,
                    updatedAt = instant,
                    photos = listOf(ItemPhoto(idx.toLong(), id * 100 + idx, "photo-$id-$idx.enc", 0, instant))
                )
            }
        )
    }

    private fun plannedEntry(
        id: Long,
        date: LocalDate,
        slot: EntrySlot,
        plannedTime: LocalTime? = null,
        status: PlannedEntryStatus = PlannedEntryStatus.PLANNED,
        items: List<Pair<ItemType, String>>
    ): PlannedEntry = PlannedEntry(
        id = id,
        uuid = "00000000-0000-4000-a000-%012d".format(id),
        plannedDate = date,
        slot = slot,
        plannedTime = plannedTime,
        status = status,
        items = items.mapIndexed { idx, (type, desc) ->
            PlannedEntryItem(
                id = id * 100 + idx,
                plannedEntryId = id,
                position = idx,
                type = type,
                description = desc
            )
        },
        createdAt = baseNow,
        updatedAt = baseNow
    )
}
