package fyi.morsel.data.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GoalTextParserTest {
    private val today = LocalDate.of(2026, 11, 22)

    @Test
    fun parsesAllSpecExamplesDeterministically() {
        val eatOut = GoalTextParser.parse("eat out at most twice per week", today)
        assertEquals(ParseConfidence.HIGH, eatOut.confidence)
        assertEquals(GoalCategory.PREPARATION, eatOut.input.category)
        assertEquals(setOf(Preparation.DINING_OUT), eatOut.input.preparations)
        assertEquals(GoalOperator.AT_MOST, eatOut.input.operator)
        assertEquals(2, eatOut.input.targetCount)
        assertEquals(GoalTargetUnit.ENTRIES, eatOut.input.targetUnit)
        assertEquals(GoalPeriod.WEEKLY, eatOut.input.period)

        val takeout = GoalTextParser.parse("takeout max 1 time a week", today)
        assertEquals(ParseConfidence.HIGH, takeout.confidence)
        assertEquals(setOf(Preparation.TAKEOUT), takeout.input.preparations)
        assertEquals(GoalOperator.AT_MOST, takeout.input.operator)
        assertEquals(1, takeout.input.targetCount)

        val homemade = GoalTextParser.parse("home made meals at least 10 times a week", today)
        assertEquals(ParseConfidence.HIGH, homemade.confidence)
        assertEquals(setOf(Preparation.HOMEMADE), homemade.input.preparations)
        assertEquals(GoalOperator.AT_LEAST, homemade.input.operator)
        assertEquals(10, homemade.input.targetCount)

        val breakfast = GoalTextParser.parse("eat breakfast 5 days per week", today)
        assertEquals(ParseConfidence.HIGH, breakfast.confidence)
        assertEquals(GoalCategory.MEAL_SLOT_CONSISTENCY, breakfast.input.category)
        assertEquals(EntrySlot.BREAKFAST, breakfast.input.slot)
        assertEquals(GoalOperator.AT_LEAST, breakfast.input.operator)
        assertEquals(5, breakfast.input.targetCount)
        assertEquals(GoalTargetUnit.DAYS, breakfast.input.targetUnit)

        val cutoff = GoalTextParser.parse("finish eating before 9pm at least 5 days/week", today)
        assertEquals(ParseConfidence.HIGH, cutoff.confidence)
        assertEquals(GoalCategory.EATING_WINDOW, cutoff.input.category)
        assertEquals(21 * 60, cutoff.input.cutoffMinute)
        assertEquals(5, cutoff.input.targetCount)
        assertEquals(GoalTargetUnit.DAYS, cutoff.input.targetUnit)

        val coffee = GoalTextParser.parse("coffee at most once a day for 30 days", today)
        assertEquals(ParseConfidence.HIGH, coffee.confidence)
        assertEquals(GoalCategory.KEYWORD_FREQUENCY, coffee.input.category)
        assertEquals("coffee", coffee.input.keyword)
        assertEquals(ItemType.DRINK, coffee.input.itemTypeFilter)
        assertEquals(GoalOperator.AT_MOST, coffee.input.operator)
        assertEquals(1, coffee.input.targetCount)
        assertEquals(GoalPeriod.DAILY, coffee.input.period)
        assertEquals(today.plusDays(29), coffee.input.endDate)
    }

    @Test
    fun infersDrinkFilterFromUnifiedPipelineForMultiWordAndSpecialtyDrinks() {
        val drinkPhrases = listOf(
            "cold brew at most once a day",
            "oat milk latte max 2 times a week",
            "sparkling water at least 3 times a day",
            "kombucha at most twice a week",
            "caffeine at most once a day"
        )
        for (phrase in drinkPhrases) {
            val parsed = GoalTextParser.parse(phrase, today)
            assertEquals(
                "Expected KEYWORD_FREQUENCY for '$phrase'",
                GoalCategory.KEYWORD_FREQUENCY,
                parsed.input.category
            )
            assertEquals("Expected DRINK filter for '$phrase'", ItemType.DRINK, parsed.input.itemTypeFilter)
        }

        val food = GoalTextParser.parse("avocado at least 3 times a week", today)
        assertEquals(GoalCategory.KEYWORD_FREQUENCY, food.input.category)
        assertNull(food.input.itemTypeFilter)
    }

    @Test
    fun returnsLowConfidenceWithoutHallucinatingOnAmbiguousPhrases() {
        val ambiguous = GoalTextParser.parse("eat healthier", today)
        assertEquals(ParseConfidence.LOW, ambiguous.confidence)
        assertNull(ambiguous.input.endDate)

        assertEquals(ParseConfidence.LOW, GoalTextParser.parse("   ", today).confidence)
    }
}
