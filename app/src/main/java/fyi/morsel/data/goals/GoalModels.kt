package fyi.morsel.data.goals

import androidx.annotation.Keep
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Origin
import java.time.Instant
import java.time.LocalDate

@Keep
enum class GoalCategory {
    ORIGIN,
    MEAL_SLOT_CONSISTENCY,
    EATING_WINDOW,
    KEYWORD_FREQUENCY,
    LOGGING_HABIT,
    PLAN_ADHERENCE;

    fun allowedUnits(): List<GoalTargetUnit> = when (this) {
        ORIGIN -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.ITEMS, GoalTargetUnit.DAYS)
        MEAL_SLOT_CONSISTENCY -> listOf(GoalTargetUnit.DAYS)
        EATING_WINDOW -> listOf(GoalTargetUnit.DAYS)
        KEYWORD_FREQUENCY -> listOf(GoalTargetUnit.ITEMS, GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
        LOGGING_HABIT -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
        PLAN_ADHERENCE -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
    }

    fun defaultUnit(): GoalTargetUnit = allowedUnits().first()
}

@Keep
enum class GoalOperator {
    AT_MOST,
    AT_LEAST
}

@Keep
enum class GoalTargetUnit {
    ENTRIES,
    ITEMS,
    DAYS
}

@Keep
enum class GoalPeriod {
    DAILY,
    WEEKLY
}

@Keep
enum class GoalStatus {
    ACTIVE,
    PAUSED,
    ARCHIVED
}

enum class GoalPeriodStatus {
    ON_TRACK,
    AT_LIMIT,
    OVER_LIMIT,
    MET,
    NOT_MET,
    UNLIKELY,
    NO_DATA,
    COMPLETED
}

data class Goal(
    val id: Long,
    val uuid: String,
    val title: String,
    val motivationNote: String? = null,
    val category: GoalCategory,
    val operator: GoalOperator,
    val targetCount: Int,
    val targetUnit: GoalTargetUnit,
    val period: GoalPeriod,
    val origins: Set<Origin> = emptySet(),
    val slot: EntrySlot? = null,
    val maxDriftMinutes: Int? = null,
    val cutoffMinute: Int? = null,
    val maxWindowMinutes: Int? = null,
    val keyword: String? = null,
    val itemTypeFilter: ItemType? = null,
    val requireFlag: Boolean = false,
    val startDate: LocalDate,
    val endDate: LocalDate? = null,
    val status: GoalStatus = GoalStatus.ACTIVE,
    val pinnedToHome: Boolean = false,
    val createdAt: Instant,
    val updatedAt: Instant
) {
    fun isCompletedOn(today: LocalDate): Boolean = endDate != null && today.isAfter(endDate)
}

data class GoalInput(
    val title: String,
    val motivationNote: String? = null,
    val category: GoalCategory,
    val operator: GoalOperator,
    val targetCount: Int,
    val targetUnit: GoalTargetUnit = category.defaultUnit(),
    val period: GoalPeriod = GoalPeriod.WEEKLY,
    val origins: Set<Origin> = emptySet(),
    val slot: EntrySlot? = null,
    val maxDriftMinutes: Int? = null,
    val cutoffMinute: Int? = null,
    val maxWindowMinutes: Int? = null,
    val keyword: String? = null,
    val itemTypeFilter: ItemType? = null,
    val requireFlag: Boolean = false,
    val startDate: LocalDate,
    val endDate: LocalDate? = null,
    val status: GoalStatus = GoalStatus.ACTIVE,
    val pinnedToHome: Boolean = false
)

data class GoalPeriodEvaluation(
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val actualCount: Int,
    val targetCount: Int,
    val remainingDays: Int,
    val isCurrentPeriod: Boolean,
    val status: GoalPeriodStatus,
    val untaggedOriginCount: Int = 0
)

data class GoalEvaluation(
    val goal: Goal,
    val isCompleted: Boolean,
    val currentPeriod: GoalPeriodEvaluation,
    val recentPeriods: List<GoalPeriodEvaluation>
)

data class GoalBaseline(val averagePerPeriod: Float, val activeDaysSampled: Int)

data class GoalsSummarySnapshot(
    val activeGoalCount: Int,
    val onTrackOrMetCount: Int,
    val hitRatePercent: Int?,
    val goals: List<GoalEvaluation>
)

sealed interface PinGoalResult {
    data object Updated : PinGoalResult
    data object LimitReached : PinGoalResult
    data object NotFound : PinGoalResult
}

data class GoalStarterTemplate(val id: String, val label: String, val input: (today: LocalDate) -> GoalInput)

object GoalStarterTemplates {
    val ALL: List<GoalStarterTemplate> = listOf(
        GoalStarterTemplate(
            id = "eat_out_2_week",
            label = "Eat out at most 2×/week",
            input = { today ->
                GoalInput(
                    title = "Eat out at most twice per week",
                    category = GoalCategory.ORIGIN,
                    operator = GoalOperator.AT_MOST,
                    targetCount = 2,
                    targetUnit = GoalTargetUnit.ENTRIES,
                    period = GoalPeriod.WEEKLY,
                    origins = setOf(Origin.DINING_OUT, Origin.TAKEOUT),
                    startDate = today
                )
            }
        ),
        GoalStarterTemplate(
            id = "homemade_10_week",
            label = "Home made meals at least 10×/week",
            input = { today ->
                GoalInput(
                    title = "Home made meals at least 10 times per week",
                    category = GoalCategory.ORIGIN,
                    operator = GoalOperator.AT_LEAST,
                    targetCount = 10,
                    targetUnit = GoalTargetUnit.ENTRIES,
                    period = GoalPeriod.WEEKLY,
                    origins = setOf(Origin.HOMEMADE),
                    startDate = today
                )
            }
        ),
        GoalStarterTemplate(
            id = "finish_by_9pm_5_days",
            label = "Finish eating by 9:00 PM · 5 days/week",
            input = { today ->
                GoalInput(
                    title = "Finish eating before 9:00 PM at least 5 days per week",
                    category = GoalCategory.EATING_WINDOW,
                    operator = GoalOperator.AT_LEAST,
                    targetCount = 5,
                    targetUnit = GoalTargetUnit.DAYS,
                    period = GoalPeriod.WEEKLY,
                    cutoffMinute = 21 * 60,
                    startDate = today
                )
            }
        ),
        GoalStarterTemplate(
            id = "breakfast_5_days",
            label = "Eat breakfast · 5 days/week",
            input = { today ->
                GoalInput(
                    title = "Eat breakfast at least 5 days per week",
                    category = GoalCategory.MEAL_SLOT_CONSISTENCY,
                    operator = GoalOperator.AT_LEAST,
                    targetCount = 5,
                    targetUnit = GoalTargetUnit.DAYS,
                    period = GoalPeriod.WEEKLY,
                    slot = EntrySlot.BREAKFAST,
                    startDate = today
                )
            }
        )
    )
}

object GoalTitleGenerator {
    fun generate(
        category: GoalCategory,
        operator: GoalOperator,
        targetCount: Int,
        targetUnit: GoalTargetUnit,
        period: GoalPeriod,
        origins: Set<Origin> = emptySet(),
        slot: EntrySlot? = null,
        cutoffMinute: Int? = null,
        maxWindowMinutes: Int? = null,
        keyword: String? = null,
        requireFlag: Boolean = false
    ): String {
        val opPhrase = if (operator == GoalOperator.AT_MOST) "at most" else "at least"
        val periodPhrase = if (period == GoalPeriod.DAILY) "per day" else "per week"
        val countAndUnit = formatCountAndUnit(targetCount, targetUnit)

        return when (category) {
            GoalCategory.ORIGIN -> {
                val subject = when {
                    origins == setOf(Origin.DINING_OUT) || origins == setOf(Origin.DINING_OUT, Origin.TAKEOUT) ->
                        "Eat out"

                    origins == setOf(Origin.TAKEOUT) -> "Get takeout"

                    origins == setOf(Origin.HOMEMADE) -> "Home made meals"

                    origins == setOf(Origin.PRE_MADE) -> "Pre-made meals"

                    else -> "Tagged meals"
                }
                "$subject $opPhrase $countAndUnit $periodPhrase"
            }

            GoalCategory.MEAL_SLOT_CONSISTENCY -> {
                val slotName = when (slot ?: EntrySlot.BREAKFAST) {
                    EntrySlot.BREAKFAST -> "breakfast"
                    EntrySlot.MORNING_SNACK -> "morning snack"
                    EntrySlot.LUNCH -> "lunch"
                    EntrySlot.AFTERNOON_SNACK -> "afternoon snack"
                    EntrySlot.DINNER -> "dinner"
                }
                "Eat $slotName $opPhrase $countAndUnit $periodPhrase"
            }

            GoalCategory.EATING_WINDOW -> {
                val ruleText = when {
                    cutoffMinute != null -> "Finish eating before ${formatSimpleClock(cutoffMinute)}"
                    maxWindowMinutes != null -> "Keep eating window under ${maxWindowMinutes / 60}h"
                    else -> "Keep eating window"
                }
                "$ruleText $opPhrase $countAndUnit $periodPhrase"
            }

            GoalCategory.KEYWORD_FREQUENCY -> {
                val term = keyword?.trim()?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercaseChar() }
                    ?: "Item"
                "$term $opPhrase $countAndUnit $periodPhrase"
            }

            GoalCategory.LOGGING_HABIT -> {
                val action = if (requireFlag) "Log with photos" else "Log meals"
                "$action $opPhrase $countAndUnit $periodPhrase"
            }

            GoalCategory.PLAN_ADHERENCE -> {
                val action = if (requireFlag) "Follow meal plans as planned" else "Log planned meals"
                "$action $opPhrase $countAndUnit $periodPhrase"
            }
        }.take(GoalRepository.MAX_TITLE_LENGTH)
    }

    private fun formatCountAndUnit(count: Int, unit: GoalTargetUnit): String = when (unit) {
        GoalTargetUnit.ENTRIES -> when (count) {
            1 -> "once"
            2 -> "twice"
            else -> "$count times"
        }

        GoalTargetUnit.ITEMS -> if (count == 1) "1 item" else "$count items"

        GoalTargetUnit.DAYS -> if (count == 1) "1 day" else "$count days"
    }

    private fun formatSimpleClock(minuteOfDay: Int): String {
        val normalized = ((minuteOfDay % 1440) + 1440) % 1440
        val hour24 = normalized / 60
        val minute = normalized % 60
        val suffix = if (hour24 >= 12) "PM" else "AM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return "$hour12:${minute.toString().padStart(2, '0')} $suffix"
    }
}
