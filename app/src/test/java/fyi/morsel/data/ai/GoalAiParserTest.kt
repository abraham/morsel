package fyi.morsel.data.ai

import fyi.morsel.data.Origin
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
                  "category": "ORIGIN",
                  "operator": "AT_MOST",
                  "targetCount": 2,
                  "targetUnit": "ENTRIES",
                  "period": "WEEKLY",
                  "origins": ["DINING_OUT", "TAKEOUT"],
                  "endDate": "2026-12-20"
                }
                ```
            """.trimIndent(),
            today = today
        ) as GoalAiParseResult.Success

        assertEquals(GoalCategory.ORIGIN, result.draft.input.category)
        assertEquals(setOf(Origin.DINING_OUT, Origin.TAKEOUT), result.draft.input.origins)
        assertEquals(GoalOperator.AT_MOST, result.draft.input.operator)
        assertEquals(2, result.draft.input.targetCount)
        assertEquals(GoalTargetUnit.ENTRIES, result.draft.input.targetUnit)
        assertEquals(GoalPeriod.WEEKLY, result.draft.input.period)
        assertEquals(LocalDate.of(2026, 12, 20), result.draft.input.endDate)

        // Missing origins for ORIGIN goal -> Failed.
        assertEquals(
            GoalAiParseResult.Failed,
            GoalAiResponseParser.parse("""{"category":"ORIGIN","operator":"AT_MOST","targetCount":2}""", today)
        )
        assertEquals(GoalAiParseResult.Failed, GoalAiResponseParser.parse("not json", today))
    }
}
