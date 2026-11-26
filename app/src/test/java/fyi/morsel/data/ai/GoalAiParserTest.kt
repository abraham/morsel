package fyi.morsel.data.ai

import fyi.morsel.data.Preparation
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalTargetUnit
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class GoalAiParserTest {
    private val today = LocalDate.of(2026, 11, 22)

    @Test
    fun responseParser_parsesValidStructuredJsonAndRejectsIncompleteOrMalformed() {
        val result = GoalAiResponseParser.parse(
            rawOutput = """
                ```json
                {
                  "title": "Eat out at most twice per week",
                  "category": "PREPARATION",
                  "operator": "AT_MOST",
                  "targetCount": 2,
                  "targetUnit": "ENTRIES",
                  "period": "WEEKLY",
                  "preparations": ["DINING_OUT", "TAKEOUT"],
                  "endDate": "2026-12-20"
                }
                ```
            """.trimIndent(),
            today = today
        ) as GoalAiParseResult.Success

        assertEquals(GoalCategory.PREPARATION, result.draft.input.category)
        assertEquals(setOf(Preparation.DINING_OUT, Preparation.TAKEOUT), result.draft.input.preparations)
        assertEquals(GoalOperator.AT_MOST, result.draft.input.operator)
        assertEquals(2, result.draft.input.targetCount)
        assertEquals(GoalTargetUnit.ENTRIES, result.draft.input.targetUnit)
        assertEquals(GoalPeriod.WEEKLY, result.draft.input.period)
        assertEquals(LocalDate.of(2026, 12, 20), result.draft.input.endDate)

        // Legacy ORIGIN / origins payloads still parse cleanly into PREPARATION.
        val legacy = GoalAiResponseParser.parse(
            """{"category":"ORIGIN","operator":"AT_MOST","targetCount":2,"origins":["DINING_OUT"]}""",
            today
        ) as GoalAiParseResult.Success
        assertEquals(GoalCategory.PREPARATION, legacy.draft.input.category)
        assertEquals(setOf(Preparation.DINING_OUT), legacy.draft.input.preparations)

        // Missing preparations for PREPARATION goal -> Failed.
        assertEquals(
            GoalAiParseResult.Failed,
            GoalAiResponseParser.parse("""{"category":"PREPARATION","operator":"AT_MOST","targetCount":2}""", today)
        )
        assertEquals(GoalAiParseResult.Failed, GoalAiResponseParser.parse("not json", today))
    }
}
