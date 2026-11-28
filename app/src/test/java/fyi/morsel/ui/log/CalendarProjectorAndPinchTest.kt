package fyi.morsel.ui.log

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarProjectorAndPinchTest {
    private val today = LocalDate.of(2026, 11, 21)

    @Test
    fun buildDaySections_insertsTodayAnchorBetweenFutureAndPastAndMarksMonthBoundaries() {
        val entries = listOf(
            entry(1, ItemType.FOOD, "Tomorrow brunch", Instant.parse("2026-11-22T15:00:00Z")),
            entry(2, ItemType.FOOD, "Earlier Nov", Instant.parse("2026-11-18T15:00:00Z")),
            entry(3, ItemType.DRINK, "October tea", Instant.parse("2026-10-30T15:00:00Z"))
        )

        val sections = CalendarProjector.buildDaySections(
            entries = entries,
            today = today,
            zoneId = ZoneOffset.UTC,
            includeEmptyTodayAnchor = true
        )

        assertEquals(
            listOf(
                LocalDate.of(2026, 11, 22),
                LocalDate.of(2026, 11, 21),
                LocalDate.of(2026, 11, 18),
                LocalDate.of(2026, 10, 30)
            ),
            sections.map { it.date }
        )
        assertTrue(sections[1].isToday)
        assertTrue(sections[1].entries.isEmpty())
        assertEquals(listOf(false, false, false, true), sections.map { it.showMonthHeader })
    }

    @Test
    fun buildWeekSections_respectsLocaleFirstDayOfWeek() {
        // Sunday 2026-11-15 belongs to Nov 15-21 for Sunday-start (US) and Nov 9-15 for Monday-start (DE/UK).
        val entries = listOf(
            entry(1, ItemType.FOOD, "Saturday dinner", Instant.parse("2026-11-21T18:00:00Z")),
            entry(2, ItemType.FOOD, "Sunday breakfast", Instant.parse("2026-11-15T10:00:00Z"))
        )

        val usWeeks = CalendarProjector.buildWeekSections(
            entries = entries,
            today = today,
            zoneId = ZoneOffset.UTC,
            firstDayOfWeek = DayOfWeek.SUNDAY,
            includeEmptyCurrentWeek = true
        )
        assertEquals(1, usWeeks.size)
        assertEquals(LocalDate.of(2026, 11, 15), usWeeks.single().weekStart)
        assertEquals(LocalDate.of(2026, 11, 21), usWeeks.single().weekEnd)
        assertTrue(usWeeks.single().isCurrentWeek)

        val euWeeks = CalendarProjector.buildWeekSections(
            entries = entries,
            today = today,
            zoneId = ZoneOffset.UTC,
            firstDayOfWeek = DayOfWeek.MONDAY,
            includeEmptyCurrentWeek = true
        )
        assertEquals(2, euWeeks.size)
        assertEquals(LocalDate.of(2026, 11, 16), euWeeks[0].weekStart)
        assertEquals(LocalDate.of(2026, 11, 22), euWeeks[0].weekEnd)
        assertTrue(euWeeks[0].isCurrentWeek)
        assertEquals(LocalDate.of(2026, 11, 9), euWeeks[1].weekStart)
        assertEquals(LocalDate.of(2026, 11, 15), euWeeks[1].weekEnd)
        assertFalse(euWeeks[1].isCurrentWeek)
    }

    @Test
    fun buildMonthSections_buildsContinuousGridsWithLeadingCellsLeapYearsAndCountsAcrossMultiItemEntries() {
        val leapToday = LocalDate.of(2024, 3, 5)
        val marchTime = Instant.parse("2024-03-05T12:00:00Z")
        val entries = listOf(
            LogEntry(
                id = 1,
                uuid = "00000000-0000-4000-8000-000000000001",
                slot = EntrySlot.LUNCH,
                consumedAt = marchTime,
                createdAt = marchTime,
                updatedAt = marchTime,
                items = listOf(
                    LogItem(
                        id = 10,
                        uuid = "00000000-0000-4000-9000-000000000010",
                        entryId = 1,
                        position = 0,
                        type = ItemType.FOOD,
                        description = "March meal",
                        createdAt = marchTime,
                        updatedAt = marchTime,
                        photos = emptyList()
                    ),
                    LogItem(
                        id = 11,
                        uuid = "00000000-0000-4000-9000-000000000011",
                        entryId = 1,
                        position = 1,
                        type = ItemType.DRINK,
                        description = "March coffee",
                        createdAt = marchTime,
                        updatedAt = marchTime,
                        photos = emptyList()
                    )
                )
            ),
            entry(3, ItemType.FOOD, "Jan soup", Instant.parse("2024-01-10T12:00:00Z"))
        )

        val months = CalendarProjector.buildMonthSections(
            entries = entries,
            today = leapToday,
            zoneId = ZoneOffset.UTC,
            firstDayOfWeek = DayOfWeek.SUNDAY
        )

        assertEquals(
            listOf(YearMonth.of(2024, 3), YearMonth.of(2024, 2), YearMonth.of(2024, 1)),
            months.map { it.yearMonth }
        )
        // 2024-03-01 is Friday -> 5 leading empty cells on a Sunday-first grid.
        assertEquals(5, months[0].leadingEmptyCells)
        val march5 = months[0].days.first { it.date == leapToday }
        assertTrue(march5.isToday)
        assertEquals(1, march5.foodCount)
        assertEquals(1, march5.drinkCount)
        assertEquals(2, march5.totalCount)

        // Leap year February 2024 has 29 days, even with 0 logged entries.
        assertEquals(29, months[1].days.size)
        assertTrue(months[1].days.all { it.totalCount == 0 })
    }

    @Test
    fun dstTransitions_keep23HourAnd25HourDaysAsSingleLocalDays() {
        val chicago = ZoneId.of("America/Chicago")
        // 2026-03-08 (23h spring-forward) and 2026-11-01 (25h fall-back) in America/Chicago.
        val entries = listOf(
            entry(
                1,
                ItemType.FOOD,
                "Before fall-back",
                ZonedDateTime.of(2026, 11, 1, 0, 30, 0, 0, chicago).toInstant(),
                zoneId = chicago
            ),
            entry(
                2,
                ItemType.DRINK,
                "After fall-back",
                ZonedDateTime.of(2026, 11, 1, 23, 30, 0, 0, chicago).toInstant(),
                zoneId = chicago
            ),
            entry(
                3,
                ItemType.FOOD,
                "Spring morning",
                ZonedDateTime.of(2026, 3, 8, 7, 0, 0, 0, chicago).toInstant(),
                zoneId = chicago
            ),
            entry(
                4,
                ItemType.DRINK,
                "Spring evening",
                ZonedDateTime.of(2026, 3, 8, 22, 0, 0, 0, chicago).toInstant(),
                zoneId = chicago
            )
        )

        val sections = CalendarProjector.buildDaySections(
            entries = entries,
            today = LocalDate.of(2026, 11, 1),
            zoneId = chicago,
            includeEmptyTodayAnchor = true
        )

        assertEquals(listOf(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 3, 8)), sections.map { it.date })
        assertEquals(2, sections[0].entries.size)
        assertEquals(2, sections[1].entries.size)
    }

    @Test
    fun entryWrittenInAnotherTimeZone_landsOnStoredLocalDateAcrossDayWeekAndMonthViews() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val newYork = ZoneId.of("America/New_York")
        // 2026-11-22 07:30 JST == 2026-11-21 17:30 EST; must still bucket on 2026-11-22 when viewed in New York.
        val tokyoEntry = entry(
            id = 1,
            type = ItemType.FOOD,
            description = "Onigiri",
            consumedAt = ZonedDateTime.of(2026, 11, 22, 7, 30, 0, 0, tokyo).toInstant(),
            zoneId = tokyo
        )

        val daySections = CalendarProjector.buildDaySections(
            entries = listOf(tokyoEntry),
            today = LocalDate.of(2026, 11, 22),
            zoneId = newYork,
            includeEmptyTodayAnchor = false
        )
        assertEquals(listOf(LocalDate.of(2026, 11, 22)), daySections.map { it.date })

        val weekSections = CalendarProjector.buildWeekSections(
            entries = listOf(tokyoEntry),
            today = LocalDate.of(2026, 11, 22),
            zoneId = newYork,
            firstDayOfWeek = DayOfWeek.SUNDAY,
            includeEmptyCurrentWeek = false
        )
        assertEquals(listOf(LocalDate.of(2026, 11, 22)), weekSections.single().days.map { it.date })

        val monthSections = CalendarProjector.buildMonthSections(
            entries = listOf(tokyoEntry),
            today = LocalDate.of(2026, 11, 22),
            zoneId = newYork,
            firstDayOfWeek = DayOfWeek.SUNDAY
        )
        val nov22 = monthSections.single().days.first { it.date == LocalDate.of(2026, 11, 22) }
        val nov21 = monthSections.single().days.first { it.date == LocalDate.of(2026, 11, 21) }
        assertEquals(1, nov22.foodCount)
        assertEquals(0, nov21.foodCount)
    }

    @Test
    fun targetIndexLookup_findsExactOrNearestPopulatedAnchorPreferringMoreRecentOnTies() {
        val entries = listOf(
            entry(1, ItemType.FOOD, "Nov 20", Instant.parse("2026-11-20T12:00:00Z")),
            entry(2, ItemType.FOOD, "Nov 16", Instant.parse("2026-11-16T12:00:00Z"))
        )
        val daySections = CalendarProjector.buildDaySections(
            entries = entries,
            today = today,
            zoneId = ZoneOffset.UTC,
            includeEmptyTodayAnchor = false
        )

        // Nov 18 is equidistant (2 days) from Nov 20 and Nov 16 -> prefers more recent (Nov 20, index 0).
        assertEquals(0, CalendarProjector.findDayTargetIndex(daySections, LocalDate.of(2026, 11, 18)))
        assertEquals(1, CalendarProjector.findDayTargetIndex(daySections, LocalDate.of(2026, 11, 17)))

        val monthSections = CalendarProjector.buildMonthSections(entries, today, ZoneOffset.UTC, DayOfWeek.SUNDAY)
        assertEquals(0, CalendarProjector.findMonthTargetIndex(monthSections, LocalDate.of(2027, 1, 1)))
        assertEquals(
            monthSections.lastIndex,
            CalendarProjector.findMonthTargetIndex(monthSections, LocalDate.of(2025, 1, 1))
        )
    }

    @Test
    fun pinchStateMachine_enforcesCommitThresholdsReleaseHysteresisAndBoundaryRubberBand() {
        // Pinch-out preview before threshold.
        val midOut = CalendarPinchStateMachine.evaluateStep(CalendarZoomLevel.DAY, 0.89f)
        assertNull(midOut.committedLevel)
        assertEquals(CalendarZoomLevel.WEEK, midOut.previewTarget)
        assertTrue(midOut.previewProgress in 0.4f..0.6f)
        assertTrue(midOut.visualScale < 1f)

        // Pinch-out crosses commit threshold -> DAY -> WEEK, resets cumulative scale.
        val commitOut = CalendarPinchStateMachine.evaluateStep(CalendarZoomLevel.DAY, 0.77f)
        assertEquals(CalendarZoomLevel.WEEK, commitOut.committedLevel)
        assertEquals(1f, commitOut.nextCumulativeScale, 0.001f)

        // Spread-in crosses commit threshold -> MONTH -> WEEK.
        val commitIn = CalendarPinchStateMachine.evaluateStep(CalendarZoomLevel.MONTH, 1.30f)
        assertEquals(CalendarZoomLevel.WEEK, commitIn.committedLevel)
        assertEquals(1f, commitIn.nextCumulativeScale, 0.001f)

        // Release hysteresis commits moderate pinch and springs back mild pinch.
        assertEquals(CalendarZoomLevel.MONTH, CalendarPinchStateMachine.evaluateRelease(CalendarZoomLevel.WEEK, 0.85f))
        assertNull(CalendarPinchStateMachine.evaluateRelease(CalendarZoomLevel.WEEK, 0.92f))
        assertEquals(CalendarZoomLevel.DAY, CalendarPinchStateMachine.evaluateRelease(CalendarZoomLevel.WEEK, 1.18f))
        assertNull(CalendarPinchStateMachine.evaluateRelease(CalendarZoomLevel.WEEK, 1.08f))

        // Boundaries clamp with damped rubber-band and never commit past DAY or MONTH.
        val dayZoomIn = CalendarPinchStateMachine.evaluateStep(CalendarZoomLevel.DAY, 1.8f)
        assertNull(dayZoomIn.committedLevel)
        assertNull(dayZoomIn.previewTarget)
        assertEquals(1.04f, dayZoomIn.visualScale, 0.001f)

        val monthZoomOut = CalendarPinchStateMachine.evaluateStep(CalendarZoomLevel.MONTH, 0.4f)
        assertNull(monthZoomOut.committedLevel)
        assertNull(monthZoomOut.previewTarget)
        assertEquals(0.96f, monthZoomOut.visualScale, 0.001f)
    }

    @Test
    fun pinchStateMachine_limitsZoomToOneLevelPerPinchGesture() {
        val afterOutStep = CalendarPinchStateMachine.evaluateStep(
            currentLevel = CalendarZoomLevel.WEEK,
            cumulativeScale = 0.4f,
            alreadyCommittedInGesture = true
        )
        assertNull(afterOutStep.committedLevel)
        assertNull(afterOutStep.previewTarget)
        assertEquals(0f, afterOutStep.previewProgress, 0.001f)
        assertEquals(1f, afterOutStep.visualScale, 0.001f)

        val afterInStep = CalendarPinchStateMachine.evaluateStep(
            currentLevel = CalendarZoomLevel.WEEK,
            cumulativeScale = 2.0f,
            alreadyCommittedInGesture = true
        )
        assertNull(afterInStep.committedLevel)
        assertNull(afterInStep.previewTarget)
        assertEquals(1f, afterInStep.visualScale, 0.001f)

        assertNull(
            CalendarPinchStateMachine.evaluateRelease(
                currentLevel = CalendarZoomLevel.WEEK,
                cumulativeScale = 0.5f,
                alreadyCommittedInGesture = true
            )
        )
        assertNull(
            CalendarPinchStateMachine.evaluateRelease(
                currentLevel = CalendarZoomLevel.WEEK,
                cumulativeScale = 1.8f,
                alreadyCommittedInGesture = true
            )
        )
    }

    private fun entry(
        id: Long,
        type: ItemType,
        description: String,
        consumedAt: Instant,
        zoneId: ZoneId = ZoneOffset.UTC
    ) = LogEntry(
        id = id,
        uuid = "00000000-0000-4000-8000-%012d".format(id),
        consumedAt = consumedAt,
        localDate = consumedAt.atZone(zoneId).toLocalDate(),
        createdAt = consumedAt,
        updatedAt = consumedAt,
        items = listOf(
            LogItem(
                id = id * 10,
                uuid = "00000000-0000-4000-9000-%012d".format(id),
                entryId = id,
                position = 0,
                type = type,
                description = description,
                createdAt = consumedAt,
                updatedAt = consumedAt,
                photos = emptyList()
            )
        )
    )
}
