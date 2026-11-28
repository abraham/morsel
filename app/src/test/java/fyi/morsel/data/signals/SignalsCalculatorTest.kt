package fyi.morsel.data.signals

import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemPhoto
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.Preparation
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.notifications.MealReminderConfig
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderSlot
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalsCalculatorTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val chicago: ZoneId = ZoneId.of("America/Chicago")

    // 2026-11-22 is a Sunday.
    private val today: LocalDate = LocalDate.of(2026, 11, 22)
    private val nowUtc: Instant = today.atTime(18, 0).atZone(utc).toInstant()

    private var nextEntryId = 1L
    private var nextEventId = 1L

    @Test
    fun emptyHistory_returnsAllNullSignalsAndHasAnyLoggedEntriesFalse() {
        val snapshot = calculate(entries = emptyList(), events = emptyList())

        assertFalse(snapshot.hasAnyLoggedEntries)
        assertFalse(snapshot.hasActionEventsInWindow)
        assertEquals(30, snapshot.windowDays)
        assertEquals(today.minusDays(29), snapshot.windowStartDate)
        assertEquals(today, snapshot.windowEndDate)
        assertNull(snapshot.mealTimingConsistency)
        assertNull(snapshot.dailyEatingWindow)
        assertNull(snapshot.loggingRhythm)
        assertNull(snapshot.foodDrinkCadence)
        assertNull(snapshot.placesHabits)
        assertNull(snapshot.loggingHabits)
    }

    @Test
    fun mealTimingConsistency_computesExactMedianMadQuartilesScoreAndBands() {
        // MAD = 10 -> score 100 (VERY_CONSISTENT).
        val veryConsistentEntries = listOf(
            foodEntry(today.minusDays(4), 8, 0, slot = EntrySlot.BREAKFAST),
            foodEntry(today.minusDays(3), 8, 10, slot = EntrySlot.BREAKFAST),
            foodEntry(today.minusDays(2), 8, 20, slot = EntrySlot.BREAKFAST),
            foodEntry(today.minusDays(1), 8, 10, slot = EntrySlot.BREAKFAST),
            foodEntry(today, 8, 0, slot = EntrySlot.BREAKFAST)
        )
        val veryConsistent = calculate(entries = veryConsistentEntries).mealTimingConsistency!!
        assertEquals(100, veryConsistent.overallScore)
        assertEquals(ConsistencyBand.VERY_CONSISTENT, veryConsistent.band)
        val bSlot = veryConsistent.slots.single()
        assertEquals(EntrySlot.BREAKFAST, bSlot.slot)
        assertEquals(5, bSlot.sampleDays)
        assertEquals(490, bSlot.medianMinuteOfDay) // 8:10 AM
        assertEquals(10, bSlot.madMinutes)
        assertEquals(480, bSlot.q1MinuteOfDay)
        assertEquals(495, bSlot.q3MinuteOfDay)
        assertEquals(100, bSlot.slotScore)

        // MAD = 20 -> score 91; MAD = 40 -> score 73 (CONSISTENT).
        val consistentEntries = listOf(
            foodEntry(today.minusDays(2), 11, 20, slot = EntrySlot.LUNCH),
            foodEntry(today.minusDays(1), 12, 0, slot = EntrySlot.LUNCH),
            foodEntry(today, 12, 40, slot = EntrySlot.LUNCH)
        )
        val consistent = calculate(entries = consistentEntries).mealTimingConsistency!!
        assertEquals(40, consistent.slots.single().madMinutes)
        assertEquals(73, consistent.overallScore)
        assertEquals(ConsistencyBand.CONSISTENT, consistent.band)

        // MAD = 65 -> score 50 (SOMEWHAT_VARIABLE).
        val variableEntries = listOf(
            foodEntry(today.minusDays(2), 16, 55, slot = EntrySlot.DINNER),
            foodEntry(today.minusDays(1), 18, 0, slot = EntrySlot.DINNER),
            foodEntry(today, 19, 5, slot = EntrySlot.DINNER)
        )
        val variable = calculate(entries = variableEntries).mealTimingConsistency!!
        assertEquals(65, variable.slots.single().madMinutes)
        assertEquals(50, variable.overallScore)
        assertEquals(ConsistencyBand.SOMEWHAT_VARIABLE, variable.band)

        // MAD = 120 -> score 0 (IRREGULAR).
        val irregularEntries = listOf(
            foodEntry(today.minusDays(2), 16, 0, slot = EntrySlot.DINNER),
            foodEntry(today.minusDays(1), 18, 0, slot = EntrySlot.DINNER),
            foodEntry(today, 20, 0, slot = EntrySlot.DINNER)
        )
        val irregular = calculate(entries = irregularEntries).mealTimingConsistency!!
        assertEquals(120, irregular.slots.single().madMinutes)
        assertEquals(0, irregular.overallScore)
        assertEquals(ConsistencyBand.IRREGULAR, irregular.band)
    }

    @Test
    fun mealTimingConsistency_suppressesSlotsBelowThreeDaysAndRespectsExplicitAndEarliestDeduplication() {
        val entries = listOf(
            // Only 2 Breakfast days -> suppressed.
            foodEntry(today.minusDays(1), 8, 0, slot = EntrySlot.BREAKFAST),
            foodEntry(today, 8, 15, slot = EntrySlot.BREAKFAST),
            // Explicit MORNING_SNACK must not be reassigned into Breakfast or Lunch.
            foodEntry(today.minusDays(2), 10, 30, slot = EntrySlot.MORNING_SNACK),
            foodEntry(today.minusDays(1), 10, 30, slot = EntrySlot.MORNING_SNACK),
            foodEntry(today, 10, 30, slot = EntrySlot.MORNING_SNACK),
            // Explicit LUNCH at 10:15 AM (outside default 11:00..15:29) still counts as Lunch!
            // Plus a second Lunch entry later the same day -> earliest (10:15) wins.
            foodEntry(today.minusDays(2), 10, 15, slot = EntrySlot.LUNCH),
            foodEntry(today.minusDays(2), 13, 45, slot = EntrySlot.LUNCH),
            foodEntry(today.minusDays(1), 12, 0, slot = EntrySlot.LUNCH),
            foodEntry(today, 12, 0, slot = EntrySlot.LUNCH),
            // Drink-only entries must be ignored for meal timing.
            drinkEntry(today.minusDays(2), 8, 0, slot = EntrySlot.BREAKFAST)
        )

        val signal = calculate(entries = entries).mealTimingConsistency!!
        assertEquals(listOf(EntrySlot.LUNCH), signal.slots.map { it.slot })
        val lunch = signal.slots.single()
        assertEquals(3, lunch.sampleDays)
        assertEquals(720, lunch.medianMinuteOfDay) // [615, 720, 720] -> 720
        assertEquals(0, lunch.madMinutes)
    }

    @Test
    fun mealTimingConsistency_usesEnabledReminderAnchorsForUnslottedEntriesAndFallsBackToDefaultsForDisabledSlots() {
        // Enable custom Lunch reminder at 14:30 (window 12:00..17:00); Breakfast & Dinner reminders disabled.
        val schedule = MealReminderSchedule(
            reminders = MealReminderSlot.entries.map { slot ->
                if (slot == MealReminderSlot.LUNCH) {
                    MealReminderConfig(slot, enabled = true, time = LocalTime.of(14, 30))
                } else {
                    MealReminderConfig(slot, enabled = false, time = slot.defaultTime)
                }
            }
        )
        val entries = listOf(
            // Unslotted at 16:00 -> within +/-2.5h of enabled Lunch (14:30), overrides default Dinner (15:30+).
            foodEntry(today.minusDays(2), 16, 0, slot = null),
            foodEntry(today.minusDays(1), 15, 45, slot = null),
            foodEntry(today, 16, 15, slot = null),
            // Unslotted at 11:15 -> outside enabled Lunch anchor (12:00..17:00) AND Lunch reminder is enabled,
            // so it must NOT fall back to Lunch's default window (11:00..15:29).
            foodEntry(today.minusDays(3), 11, 15, slot = null),
            // Unslotted Breakfast entries -> Breakfast reminder disabled, so default 04:00..10:59 applies.
            foodEntry(today.minusDays(2), 8, 0, slot = null),
            foodEntry(today.minusDays(1), 8, 0, slot = null),
            foodEntry(today, 8, 0, slot = null)
        )

        val signal = calculate(entries = entries, reminderSchedule = schedule).mealTimingConsistency!!
        assertEquals(listOf(EntrySlot.BREAKFAST, EntrySlot.LUNCH), signal.slots.map { it.slot })
        val lunch = signal.slots.first { it.slot == EntrySlot.LUNCH }
        assertEquals(3, lunch.sampleDays)
        assertEquals(960, lunch.medianMinuteOfDay) // 16:00
    }

    @Test
    fun mealTimingConsistency_detectsPositiveNegativeAndNegligibleWeekdayWeekendDrift() {
        // Weekdays (Mon Nov 16..Fri Nov 20): 8:00 AM; Weekends (Sat Nov 14, Sun Nov 15, Sat Nov 21, Sun Nov 22): 8:45 AM
        val laterWeekends = listOf(
            foodEntry(LocalDate.of(2026, 11, 16), 8, 0, slot = EntrySlot.BREAKFAST),
            foodEntry(LocalDate.of(2026, 11, 17), 8, 0, slot = EntrySlot.BREAKFAST),
            foodEntry(LocalDate.of(2026, 11, 18), 8, 0, slot = EntrySlot.BREAKFAST),
            foodEntry(LocalDate.of(2026, 11, 21), 8, 45, slot = EntrySlot.BREAKFAST),
            foodEntry(LocalDate.of(2026, 11, 22), 8, 45, slot = EntrySlot.BREAKFAST)
        )
        val positiveDrift = calculate(entries = laterWeekends).mealTimingConsistency!!.weekdayWeekendDrift!!
        assertEquals(45, positiveDrift.driftMinutes)
        assertTrue(positiveDrift.isSignificant)

        // Earlier weekends: -25 min.
        val earlierWeekends = listOf(
            foodEntry(LocalDate.of(2026, 11, 16), 12, 30, slot = EntrySlot.LUNCH),
            foodEntry(LocalDate.of(2026, 11, 17), 12, 30, slot = EntrySlot.LUNCH),
            foodEntry(LocalDate.of(2026, 11, 21), 12, 5, slot = EntrySlot.LUNCH),
            foodEntry(LocalDate.of(2026, 11, 22), 12, 5, slot = EntrySlot.LUNCH)
        )
        val negativeDrift = calculate(entries = earlierWeekends).mealTimingConsistency!!.weekdayWeekendDrift!!
        assertEquals(-25, negativeDrift.driftMinutes)
        assertTrue(negativeDrift.isSignificant)

        // Negligible drift: +10 min (< 15 min threshold).
        val similarWeekends = listOf(
            foodEntry(LocalDate.of(2026, 11, 16), 18, 0, slot = EntrySlot.DINNER),
            foodEntry(LocalDate.of(2026, 11, 17), 18, 0, slot = EntrySlot.DINNER),
            foodEntry(LocalDate.of(2026, 11, 21), 18, 10, slot = EntrySlot.DINNER),
            foodEntry(LocalDate.of(2026, 11, 22), 18, 10, slot = EntrySlot.DINNER)
        )
        val negligible = calculate(entries = similarWeekends).mealTimingConsistency!!.weekdayWeekendDrift!!
        assertEquals(10, negligible.driftMinutes)
        assertFalse(negligible.isSignificant)
    }

    @Test
    fun dailyEatingWindow_rolls0030LateNightSnackToPreviousLogicalDayAndRespectsLateNightHour() {
        // Day 1 (Nov 20): 8:00 AM and 6:30 PM -> span 630m (10h 30m), not late at 21:00.
        // Day 2 (Nov 21): 8:00 AM, 6:00 PM, plus 00:30 AM on Nov 22 -> rolls to Nov 21 as 1470m (24:30)!
        //   span = 1470 - 480 = 990m, late at any threshold.
        // Day 3 (Nov 22): 9:00 AM and 8:30 PM (20:30) -> span 690m, late at 20:00 but NOT at 21:00.
        // Day 4 (Nov 19): single meal only -> counts in foodActiveDays (4) but not qualifyingDays (3).
        val entries = listOf(
            foodEntry(LocalDate.of(2026, 11, 19), 12, 0),
            foodEntry(LocalDate.of(2026, 11, 20), 8, 0),
            foodEntry(LocalDate.of(2026, 11, 20), 18, 30),
            foodEntry(LocalDate.of(2026, 11, 21), 8, 0),
            foodEntry(LocalDate.of(2026, 11, 21), 18, 0),
            foodEntry(LocalDate.of(2026, 11, 22), 0, 30), // rolls to Nov 21 (1470m)
            foodEntry(LocalDate.of(2026, 11, 22), 9, 0),
            foodEntry(LocalDate.of(2026, 11, 22), 20, 30)
        )

        val defaultLateNight = calculate(
            entries = entries,
            preferences = SignalsPreferences(lateNightHour = 21)
        ).dailyEatingWindow!!
        assertEquals(3, defaultLateNight.qualifyingDays)
        assertEquals(4, defaultLateNight.foodActiveDays)
        // First foods: [480 (Nov 20), 480 (Nov 21), 540 (Nov 22)] -> median 480 (8:00 AM, NOT 00:30 AM!).
        assertEquals(480, defaultLateNight.medianFirstFoodMinute)
        // Last foods: [1110 (18:30), 1470 (24:30), 1230 (20:30)] -> median 1230 (20:30).
        assertEquals(1230, defaultLateNight.medianLastFoodMinute)
        // Spans: [630, 990, 690] -> median 690 (11h 30m).
        assertEquals(690, defaultLateNight.medianWindowMinutes)
        assertEquals(1440 - 690, defaultLateNight.medianOvernightGapMinutes)
        assertEquals(1, defaultLateNight.lateNightFoodDays)

        val earlierCutoff = calculate(
            entries = entries,
            preferences = SignalsPreferences(lateNightHour = 20)
        ).dailyEatingWindow!!
        assertEquals(2, earlierCutoff.lateNightFoodDays)
    }

    @Test
    fun dailyEatingWindow_handlesDstSpringForwardAndFallBackCleanly() {
        // America/Chicago spring forward: 2026-03-08 (clocks jump 02:00 -> 03:00).
        val springDay = LocalDate.of(2026, 3, 9)
        val springNow = springDay.atTime(20, 0).atZone(chicago).toInstant()
        val springEntries = listOf(
            foodEntry(LocalDate.of(2026, 3, 7), 8, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 3, 7), 18, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 3, 8), 8, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 3, 8), 18, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 3, 9), 8, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 3, 9), 18, 0, zoneId = chicago)
        )
        val springWindow = SignalsCalculator.calculate(
            entries = springEntries,
            events = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            savedPlaces = emptyList(),
            preferences = SignalsPreferences(selectedWindowDays = 7),
            zoneId = chicago,
            now = springNow
        ).dailyEatingWindow!!
        assertEquals(480, springWindow.medianFirstFoodMinute)
        assertEquals(1080, springWindow.medianLastFoodMinute)
        assertEquals(600, springWindow.medianWindowMinutes)

        // America/Chicago fall back: 2026-11-01 (clocks repeat 01:00..01:59).
        val fallDay = LocalDate.of(2026, 11, 2)
        val fallNow = fallDay.atTime(20, 0).atZone(chicago).toInstant()
        val fallEntries = listOf(
            foodEntry(LocalDate.of(2026, 10, 31), 8, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 11, 1), 1, 30, zoneId = chicago), // rolls to Oct 31 as 1530m
            foodEntry(LocalDate.of(2026, 11, 1), 8, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 11, 1), 18, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 11, 2), 8, 0, zoneId = chicago),
            foodEntry(LocalDate.of(2026, 11, 2), 18, 0, zoneId = chicago)
        )
        val fallWindow = SignalsCalculator.calculate(
            entries = fallEntries,
            events = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            savedPlaces = emptyList(),
            preferences = SignalsPreferences(selectedWindowDays = 7),
            zoneId = chicago,
            now = fallNow
        ).dailyEatingWindow!!
        assertEquals(3, fallWindow.qualifyingDays)
        assertEquals(480, fallWindow.medianFirstFoodMinute)
        assertEquals(1, fallWindow.lateNightFoodDays)
    }

    @Test
    fun loggingRhythm_computesRunsYesterdayGraceGapExcludingPreFirstLogAndPhotoRate() {
        // Window is 30 days ending today (Nov 22). User started logging 7 days ago (Nov 15):
        // Logged: Nov 15, Nov 16, Nov 17 (run 3), missed Nov 18 & Nov 19 (gap 2), logged Nov 20, Nov 21 (current run 2
        // via yesterday grace since nothing logged yet on Nov 22).
        val entries = listOf(
            foodEntry(today.minusDays(7), 8, 0, withPhoto = true),
            foodEntry(today.minusDays(6), 12, 0, withPhoto = false),
            foodEntry(today.minusDays(5), 18, 0, withPhoto = true, itemCount = 3),
            foodEntry(today.minusDays(2), 9, 0, withPhoto = true),
            foodEntry(today.minusDays(1), 13, 0, withPhoto = false)
        )

        val rhythm = calculate(entries = entries, preferences = SignalsPreferences(selectedWindowDays = 30))
            .loggingRhythm!!
        assertEquals(5, rhythm.activeDays)
        assertEquals(30, rhythm.windowDays)
        assertEquals(17, rhythm.activeDayPercent) // round(5/30 * 100) = 17
        assertEquals(2, rhythm.currentRunDays) // Nov 20 + Nov 21 via yesterday grace
        assertEquals(3, rhythm.longestRunInWindowDays) // Nov 15..17
        assertEquals(2, rhythm.longestGapDays) // Nov 18..19 (NOT penalized for pre-Nov-15 days or today)
        assertEquals(5, rhythm.totalEntries)
        assertEquals(7, rhythm.totalItems)
        assertEquals(1.0f, rhythm.avgEntriesPerActiveDay, 0.001f)
        assertEquals(1.4f, rhythm.avgItemsPerActiveDay, 0.001f)
        assertEquals(60, rhythm.photoRatePercent) // 3 of 5 entries have photos
    }

    @Test
    fun foodDrinkCadence_computesCountsAvgSpacingAndTimeOfDayPercentages() {
        // 2 active days:
        // Day 1: 1 food + 2 drinks in one entry (08:00), drink at 11:00 (gap 180m), drink at 15:00 (gap 240m)
        // Day 2: 1 food (12:30), drink at 13:00, drink at 19:00 (gap 360m)
        val day1 = today.minusDays(1)
        val day2 = today
        val entries = listOf(
            makeEntry(
                consumedAt = day1.atTime(8, 0).atZone(utc).toInstant(),
                itemTypes = listOf(ItemType.FOOD, ItemType.DRINK, ItemType.DRINK)
            ),
            drinkEntry(day1, 11, 0),
            drinkEntry(day1, 15, 0),
            foodEntry(day2, 12, 30),
            drinkEntry(day2, 13, 0),
            drinkEntry(day2, 19, 0)
        )

        val cadence = calculate(entries = entries).foodDrinkCadence!!
        assertEquals(2, cadence.foodCount)
        assertEquals(6, cadence.drinkCount)
        assertEquals(2, cadence.daysWithDrinks)
        assertEquals(3.0f, cadence.avgDrinksPerActiveDay, 0.001f)
        // Gaps: [180, 240, 360] -> median 240 min (4h).
        assertEquals(240, cadence.medianDrinkSpacingMinutes)
        // Morning (04-11): 3 drinks (2 at 08:00 + 1 at 11:00) = 50%
        // Afternoon (12-17): 2 drinks (15:00 + 13:00) = 33%
        // Evening (18-03): 1 drink (19:00) = 17%
        val tod = cadence.drinkTimeOfDay!!
        assertEquals(50, tod.morningPercent)
        assertEquals(33, tod.afternoonPercent)
        assertEquals(17, tod.eveningPercent)
        assertEquals(100, tod.morningPercent + tod.afternoonPercent + tod.eveningPercent)
    }

    @Test
    fun placesHabits_countsEntryVisitsDeduplicatesPlaceKeyRanksTop5AndDetectsHomeVsPrimaryPlace() {
        val cafeOsm1 = EntryLocation(
            label = "Blue Bottle",
            osmType = OsmElementType.NODE,
            osmId = 42L,
            source = LocationSource.OSM_SEARCH
        )
        val cafeOsmRenamed = EntryLocation(
            label = "Blue Bottle Coffee",
            osmType = OsmElementType.NODE,
            osmId = 42L,
            source = LocationSource.OSM_SEARCH
        )
        val homeLoc = EntryLocation(
            label = "Home",
            latitude = 41.881832,
            longitude = -87.623177,
            source = LocationSource.SAVED_PLACE
        )
        val workLoc = EntryLocation(label = "Work Cafeteria", source = LocationSource.MANUAL)

        val entries = listOf(
            // Multi-item dinner at Home -> counts as 1 visit (not 3).
            makeEntry(
                consumedAt = today.minusDays(4).atTime(18, 0).atZone(utc).toInstant(),
                itemTypes = listOf(ItemType.FOOD, ItemType.FOOD, ItemType.DRINK),
                location = homeLoc,
                preparation = Preparation.HOMEMADE
            ),
            foodEntry(today.minusDays(3), 8, 0, location = homeLoc, preparation = Preparation.HOMEMADE),
            // Two visits to same OSM place (latest label "Blue Bottle Coffee" should be displayed).
            drinkEntry(today.minusDays(2), 9, 0, location = cafeOsm1, preparation = Preparation.DINING_OUT),
            drinkEntry(today.minusDays(1), 9, 0, location = cafeOsmRenamed, preparation = Preparation.DINING_OUT),
            // Tie on count=2 between Home and Blue Bottle Coffee -> Blue Bottle Coffee is more recent!
            foodEntry(today.minusDays(1), 12, 30, location = workLoc, preparation = Preparation.TAKEOUT),
            // Untagged entry.
            foodEntry(today, 12, 0, location = null)
        )

        val places = calculate(entries = entries).placesHabits!!
        assertEquals(6, places.totalEntries)
        assertEquals(5, places.taggedEntryCount)
        assertEquals(83, places.taggedPercent)
        assertEquals(3, places.topPlaces.size)
        // Blue Bottle Coffee (2, Nov 21) beats Home (2, Nov 19) on recency tie-breaker.
        assertEquals("Blue Bottle Coffee", places.topPlaces[0].displayLabel)
        assertEquals(2, places.topPlaces[0].count)
        assertEquals(40, places.topPlaces[0].shareOfTaggedPercent)
        assertEquals("Home", places.topPlaces[1].displayLabel)
        assertEquals(2, places.topPlaces[1].count)
        assertEquals("Work Cafeteria", places.topPlaces[2].displayLabel)

        val homeSplit = places.primaryPlaceSplit!!
        assertTrue(homeSplit.isHome)
        assertEquals("Home", homeSplit.label)
        assertEquals(2, homeSplit.primaryCount)
        assertEquals(3, homeSplit.otherCount)
        assertEquals(40, homeSplit.primaryPercent)
        assertEquals(60, homeSplit.otherPercent)
        assertEquals(3, places.preparationMix.size)

        // Without "Home" (neither logged nor saved), falls back to #1 most frequent place when >= 2 places exist.
        val noHomeEntries = listOf(
            drinkEntry(today.minusDays(2), 9, 0, location = cafeOsmRenamed),
            drinkEntry(today.minusDays(1), 9, 0, location = cafeOsmRenamed),
            foodEntry(today, 12, 0, location = workLoc)
        )
        val fallbackSplit = calculate(entries = noHomeEntries).placesHabits!!.primaryPlaceSplit!!
        assertFalse(fallbackSplit.isHome)
        assertEquals("Blue Bottle Coffee", fallbackSplit.label)
        assertEquals(67, fallbackSplit.primaryPercent)
        assertEquals(33, fallbackSplit.otherPercent)

        // SavedPlace named "Home" matches logged visits via PlaceKey even if logged label differs.
        val homeSaved = SavedPlace(
            id = 1L,
            label = "Home",
            latitude = 41.881832,
            longitude = -87.623177,
            osmType = OsmElementType.WAY,
            osmId = 999L,
            createdAt = nowUtc,
            updatedAt = nowUtc
        )
        val apartmentAtHomeOsm = EntryLocation(
            label = "My Apartment",
            osmType = OsmElementType.WAY,
            osmId = 999L,
            source = LocationSource.OSM_MAP_PIN
        )
        val savedHomeSplit = calculate(
            entries = listOf(
                foodEntry(today.minusDays(1), 8, 0, location = apartmentAtHomeOsm),
                foodEntry(today, 12, 0, location = workLoc)
            ),
            savedPlaces = listOf(homeSaved)
        ).placesHabits!!.primaryPlaceSplit!!
        assertTrue(savedHomeSplit.isHome)
        assertEquals(1, savedHomeSplit.primaryCount)
        assertEquals(50, savedHomeSplit.primaryPercent)
    }

    @Test
    fun loggingHabits_computesActionSignalMetricsAndFallsBackGracefullyWhenEventsEmpty() {
        val events = listOf(
            signalEvent(
                SignalEventType.ENTRY_SAVED,
                entrySource = SignalEntrySource.CAMERA_FIRST,
                durationMs = 2 * 60_000L
            ),
            signalEvent(
                SignalEventType.ENTRY_SAVED,
                entrySource = SignalEntrySource.CAMERA_FIRST,
                durationMs = 4 * 60_000L
            ),
            signalEvent(
                SignalEventType.ENTRY_SAVED,
                entrySource = SignalEntrySource.TEXT_FIRST,
                durationMs = 10 * 60_000L
            ),
            signalEvent(
                SignalEventType.ENTRY_SAVED,
                entrySource = SignalEntrySource.NOTIFICATION_DEEP_LINK,
                durationMs = 45 * 60_000L
            ),
            signalEvent(SignalEventType.ENTRY_EDITED),
            signalEvent(SignalEventType.ENTRY_DELETE_UNDONE),
            signalEvent(SignalEventType.REMINDER_FIRED),
            signalEvent(SignalEventType.REMINDER_SUPPRESSED),
            signalEvent(SignalEventType.REMINDER_TAPPED),
            signalEvent(SignalEventType.AI_PREFILL_GENERATED, durationMs = 1_500L),
            signalEvent(SignalEventType.AI_PREFILL_GENERATED, durationMs = 2_300L),
            signalEvent(SignalEventType.AI_PREFILL_OUTCOME, aiPrefillOutcome = AiPrefillOutcome.AI_ACCEPTED_UNCHANGED),
            signalEvent(SignalEventType.AI_PREFILL_OUTCOME, aiPrefillOutcome = AiPrefillOutcome.AI_EDITED),
            signalEvent(SignalEventType.AI_PREFILL_OUTCOME, aiPrefillOutcome = AiPrefillOutcome.AI_CLEARED),
            signalEvent(SignalEventType.AI_PREFILL_CANCELLED, durationMs = 400L),
            signalEvent(SignalEventType.AI_TYPE_SUGGESTION_OUTCOME, boolFlag = true),
            signalEvent(SignalEventType.AI_TYPE_SUGGESTION_OUTCOME, boolFlag = false)
        )

        val habits = calculate(events = events).loggingHabits!!
        val timeliness = habits.timeliness!!
        assertTrue(timeliness.fromActionEvents)
        assertEquals(7, timeliness.medianLogDelayMinutes) // median of [2, 4, 10, 45] = 7
        assertEquals(75, timeliness.inTheMomentPercent) // 3 of 4 <= 15m
        assertEquals(25, timeliness.retroactivePercent)

        val capture = habits.captureFlowMix!!
        assertEquals(4, capture.totalCount)
        assertEquals(50, capture.cameraFirstPercent)
        assertEquals(25, capture.textFirstPercent)
        assertEquals(25, capture.notificationDeepLinkPercent)

        val editUndo = habits.editUndo!!
        assertEquals(1, editUndo.editedCount)
        assertEquals(1, editUndo.deleteUndoneCount)

        val reminders = habits.reminderResponsiveness!!
        assertEquals(1, reminders.remindersFired)
        assertEquals(1, reminders.remindersTapped)
        assertEquals(1, reminders.loggedFromReminder)
        assertEquals(1, reminders.remindersAutoSuppressed)

        val ai = habits.aiAssist!!
        assertEquals(2, ai.prefillsGenerated)
        assertEquals(1, ai.acceptedUnchangedCount)
        assertEquals(1, ai.editedCount)
        assertEquals(1, ai.clearedCount)
        assertEquals(1, ai.cancelledCount)
        assertEquals(67, ai.keptPercent) // 2 of 3 kept
        assertEquals(1_900L, ai.medianLatencyMs)
        assertEquals(1, ai.typeSuggestionsAccepted)
        assertEquals(1, ai.typeSuggestionsDismissed)

        // When signal_events is empty, timeliness still falls back to entry.createdAt - entry.consumedAt
        // while capture mix, reminders, and AI subsections remain cleanly hidden (null).
        val fallbackEntries = listOf(
            foodEntry(today.minusDays(2), 12, 0, createdDelayMinutes = 3),
            foodEntry(today.minusDays(1), 12, 0, createdDelayMinutes = 5),
            foodEntry(today, 12, 0, createdDelayMinutes = 30)
        )
        val fallbackHabits = calculate(entries = fallbackEntries, events = emptyList()).loggingHabits!!
        val fallbackTimeliness = fallbackHabits.timeliness
        assertNotNull(fallbackTimeliness)
        assertFalse(fallbackTimeliness!!.fromActionEvents)
        assertEquals(5, fallbackTimeliness.medianLogDelayMinutes)
        assertEquals(67, fallbackTimeliness.inTheMomentPercent)
        assertNull(fallbackHabits.captureFlowMix)
        assertNull(fallbackHabits.editUndo)
        assertNull(fallbackHabits.reminderResponsiveness)
        assertNull(fallbackHabits.aiAssist)
    }

    @Test
    fun queryBounds_coversInclusiveWindowPlusOneDayEntryBuffer() {
        val bounds = SignalsCalculator.queryBounds(now = nowUtc, zoneId = utc, windowDays = 7)
        assertEquals(today.minusDays(6), bounds.windowStartDate)
        assertEquals(today, bounds.windowEndDate)
        assertEquals(today.minusDays(7), bounds.entryStartDate)
        assertEquals(today.plusDays(1), bounds.entryEndDate)
        assertEquals(today.minusDays(7).atStartOfDay(utc).toInstant(), bounds.entryStartInclusive)
        assertEquals(today.plusDays(2).atStartOfDay(utc).toInstant().minusMillis(1), bounds.entryEndInclusive)
        assertEquals(today.minusDays(6).atStartOfDay(utc).toInstant(), bounds.eventStartInclusive)
    }

    @Test
    fun entryWrittenInAnotherTimeZone_bucketsOnStoredLocalDateInSignals() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val newYork = ZoneId.of("America/New_York")
        // 7-day window in New York ending 2026-11-22 starts on 2026-11-16.
        // Entry logged on 2026-11-16 07:30 JST == 2026-11-15 17:30 EST (would fall outside window if using NY zone!).
        val tokyoEntry = foodEntry(date = LocalDate.of(2026, 11, 16), hour = 7, minute = 30, zoneId = tokyo)
        val nyEntry = foodEntry(date = LocalDate.of(2026, 11, 22), hour = 12, minute = 0, zoneId = newYork)

        val snapshot = calculate(
            entries = listOf(tokyoEntry, nyEntry),
            preferences = SignalsPreferences(selectedWindowDays = 7),
            zoneId = newYork,
            now = LocalDate.of(2026, 11, 22).atTime(18, 0).atZone(newYork).toInstant()
        )

        assertTrue(snapshot.hasAnyLoggedEntries)
        assertEquals(2, snapshot.loggingRhythm!!.activeDays)
        assertEquals(2, snapshot.loggingRhythm.totalEntries)
    }

    private fun calculate(
        entries: List<LogEntry> = emptyList(),
        events: List<SignalEvent> = emptyList(),
        reminderSchedule: MealReminderSchedule = MealReminderSchedule.default(),
        savedPlaces: List<SavedPlace> = emptyList(),
        preferences: SignalsPreferences = SignalsPreferences(),
        zoneId: ZoneId = utc,
        now: Instant = nowUtc
    ): SignalsSnapshot = SignalsCalculator.calculate(
        entries = entries,
        events = events,
        reminderSchedule = reminderSchedule,
        savedPlaces = savedPlaces,
        preferences = preferences,
        zoneId = zoneId,
        now = now
    )

    private fun foodEntry(
        date: LocalDate,
        hour: Int,
        minute: Int,
        slot: EntrySlot? = null,
        zoneId: ZoneId = utc,
        withPhoto: Boolean = false,
        itemCount: Int = 1,
        location: EntryLocation? = null,
        preparation: Preparation? = null,
        createdDelayMinutes: Long = 0L
    ): LogEntry = makeEntry(
        consumedAt = date.atTime(hour, minute).atZone(zoneId).toInstant(),
        localDate = date,
        slot = slot,
        itemTypes = List(itemCount) { ItemType.FOOD },
        withPhoto = withPhoto,
        location = location,
        preparation = preparation,
        createdDelayMinutes = createdDelayMinutes
    )

    private fun drinkEntry(
        date: LocalDate,
        hour: Int,
        minute: Int,
        slot: EntrySlot? = null,
        zoneId: ZoneId = utc,
        location: EntryLocation? = null,
        preparation: Preparation? = null
    ): LogEntry = makeEntry(
        consumedAt = date.atTime(hour, minute).atZone(zoneId).toInstant(),
        localDate = date,
        slot = slot,
        itemTypes = listOf(ItemType.DRINK),
        location = location,
        preparation = preparation
    )

    private fun makeEntry(
        consumedAt: Instant,
        localDate: LocalDate = consumedAt.atZone(utc).toLocalDate(),
        slot: EntrySlot? = null,
        itemTypes: List<ItemType>,
        withPhoto: Boolean = false,
        location: EntryLocation? = null,
        preparation: Preparation? = null,
        createdDelayMinutes: Long = 0L
    ): LogEntry {
        val entryId = nextEntryId++
        val createdAt = consumedAt.plusSeconds(createdDelayMinutes * 60L)
        val items = itemTypes.mapIndexed { index, type ->
            val itemId = entryId * 100L + index
            LogItem(
                id = itemId,
                uuid = "00000000-0000-4000-9000-%012d".format(itemId),
                entryId = entryId,
                position = index,
                type = type,
                preparation = preparation,
                description = "Item $itemId",
                createdAt = createdAt,
                updatedAt = createdAt,
                photos = if (withPhoto && index == 0) {
                    listOf(
                        ItemPhoto(
                            id = itemId,
                            itemId = itemId,
                            fileName = "p_$itemId.enc",
                            position = 0,
                            createdAt = createdAt
                        )
                    )
                } else {
                    emptyList()
                }
            )
        }
        return LogEntry(
            id = entryId,
            uuid = "00000000-0000-4000-8000-%012d".format(entryId),
            slot = slot,
            consumedAt = consumedAt,
            localDate = localDate,
            location = location,
            createdAt = createdAt,
            updatedAt = createdAt,
            items = items
        )
    }

    private fun signalEvent(
        type: SignalEventType,
        entrySource: SignalEntrySource? = null,
        aiPrefillOutcome: AiPrefillOutcome? = null,
        durationMs: Long? = null,
        boolFlag: Boolean? = null,
        occurredAt: Instant = nowUtc
    ): SignalEvent = SignalEvent(
        id = nextEventId++,
        eventType = type,
        occurredAt = occurredAt,
        utcOffsetMinutes = 0,
        entrySource = entrySource,
        aiPrefillOutcome = aiPrefillOutcome,
        durationMs = durationMs,
        boolFlag = boolFlag
    )
}
