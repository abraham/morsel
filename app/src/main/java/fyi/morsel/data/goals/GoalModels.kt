package fyi.morsel.data.goals

import androidx.annotation.Keep
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.PlateCategory
import java.time.Instant
import java.time.LocalDate

@Keep
enum class PlateBalanceGoalRuleType {
    BALANCED_MEALS,
    BALANCED_DAYS,
    INCLUDE_CATEGORY,
    LIMIT_CATEGORY;

    fun allowedUnits(): List<GoalTargetUnit> = when (this) {
        BALANCED_MEALS -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
        BALANCED_DAYS -> listOf(GoalTargetUnit.DAYS)
        INCLUDE_CATEGORY -> listOf(GoalTargetUnit.DAYS, GoalTargetUnit.ENTRIES, GoalTargetUnit.ITEMS)
        LIMIT_CATEGORY -> listOf(GoalTargetUnit.ITEMS, GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
    }

    fun defaultOperator(): GoalOperator = if (this == LIMIT_CATEGORY) GoalOperator.AT_MOST else GoalOperator.AT_LEAST

    fun requiresCategory(): Boolean = this == INCLUDE_CATEGORY || this == LIMIT_CATEGORY
}

data class PlateBalanceGoalSpec(val ruleType: PlateBalanceGoalRuleType, val category: PlateCategory? = null) {
    fun encode(): String = when (ruleType) {
        PlateBalanceGoalRuleType.BALANCED_MEALS -> CODE_BALANCED_MEALS

        PlateBalanceGoalRuleType.BALANCED_DAYS -> CODE_BALANCED_DAYS

        PlateBalanceGoalRuleType.INCLUDE_CATEGORY ->
            "$PREFIX_INCLUDE${(category ?: PlateCategory.VEGETABLES).name}"

        PlateBalanceGoalRuleType.LIMIT_CATEGORY ->
            "$PREFIX_LIMIT${(category ?: PlateCategory.SUGARY_DRINK).name}"
    }

    companion object {
        private const val CODE_BALANCED_MEALS = "BALANCED_MEALS"
        private const val CODE_BALANCED_DAYS = "BALANCED_DAYS"
        private const val PREFIX_INCLUDE = "INCLUDE:"
        private const val PREFIX_LIMIT = "LIMIT:"

        fun parse(raw: String?): PlateBalanceGoalSpec? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                trimmed == CODE_BALANCED_MEALS -> PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_MEALS)

                trimmed == CODE_BALANCED_DAYS -> PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_DAYS)

                trimmed.startsWith(PREFIX_INCLUDE) -> {
                    val catName = trimmed.removePrefix(PREFIX_INCLUDE)
                    val cat = PlateCategory.entries.firstOrNull { it.name == catName } ?: return null
                    PlateBalanceGoalSpec(PlateBalanceGoalRuleType.INCLUDE_CATEGORY, cat)
                }

                trimmed.startsWith(PREFIX_LIMIT) -> {
                    val catName = trimmed.removePrefix(PREFIX_LIMIT)
                    val cat = PlateCategory.entries.firstOrNull { it.name == catName } ?: return null
                    PlateBalanceGoalSpec(PlateBalanceGoalRuleType.LIMIT_CATEGORY, cat)
                }

                else -> null
            }
        }
    }
}

@Keep
enum class GoalCategory {
    PREPARATION,
    MEAL_SLOT_CONSISTENCY,
    EATING_WINDOW,
    KEYWORD_FREQUENCY,
    LOGGING_HABIT,
    PLAN_ADHERENCE,
    PLATE_BALANCE;

    fun allowedUnits(): List<GoalTargetUnit> = when (this) {
        PREPARATION -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.ITEMS, GoalTargetUnit.DAYS)
        MEAL_SLOT_CONSISTENCY -> listOf(GoalTargetUnit.DAYS)
        EATING_WINDOW -> listOf(GoalTargetUnit.DAYS)
        KEYWORD_FREQUENCY -> listOf(GoalTargetUnit.ITEMS, GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
        LOGGING_HABIT -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
        PLAN_ADHERENCE -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.DAYS)
        PLATE_BALANCE -> listOf(GoalTargetUnit.ENTRIES, GoalTargetUnit.ITEMS, GoalTargetUnit.DAYS)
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
    val preparations: Set<Preparation> = emptySet(),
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
    val preparations: Set<Preparation> = emptySet(),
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
    val untaggedPreparationCount: Int = 0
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
                    category = GoalCategory.PREPARATION,
                    operator = GoalOperator.AT_MOST,
                    targetCount = 2,
                    targetUnit = GoalTargetUnit.ENTRIES,
                    period = GoalPeriod.WEEKLY,
                    preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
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
                    category = GoalCategory.PREPARATION,
                    operator = GoalOperator.AT_LEAST,
                    targetCount = 10,
                    targetUnit = GoalTargetUnit.ENTRIES,
                    period = GoalPeriod.WEEKLY,
                    preparations = setOf(Preparation.HOMEMADE),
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
        ),
        GoalStarterTemplate(
            id = "balanced_meals_2_day",
            label = "Balanced meals · 2×/day",
            input = { today ->
                GoalInput(
                    title = "Eat balanced meals at least twice per day",
                    category = GoalCategory.PLATE_BALANCE,
                    operator = GoalOperator.AT_LEAST,
                    targetCount = 2,
                    targetUnit = GoalTargetUnit.ENTRIES,
                    period = GoalPeriod.DAILY,
                    keyword = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_MEALS).encode(),
                    startDate = today
                )
            }
        ),
        GoalStarterTemplate(
            id = "balanced_days_5_week",
            label = "Roughly balanced days · 5 days/week",
            input = { today ->
                GoalInput(
                    title = "Have a roughly balanced day at least 5 days per week",
                    category = GoalCategory.PLATE_BALANCE,
                    operator = GoalOperator.AT_LEAST,
                    targetCount = 5,
                    targetUnit = GoalTargetUnit.DAYS,
                    period = GoalPeriod.WEEKLY,
                    keyword = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_DAYS).encode(),
                    startDate = today
                )
            }
        ),
        GoalStarterTemplate(
            id = "veggies_dinner_5_week",
            label = "Vegetables at dinner · 5 days/week",
            input = { today ->
                GoalInput(
                    title = "Include vegetables at dinner at least 5 days per week",
                    category = GoalCategory.PLATE_BALANCE,
                    operator = GoalOperator.AT_LEAST,
                    targetCount = 5,
                    targetUnit = GoalTargetUnit.DAYS,
                    period = GoalPeriod.WEEKLY,
                    slot = EntrySlot.DINNER,
                    keyword = PlateBalanceGoalSpec(
                        PlateBalanceGoalRuleType.INCLUDE_CATEGORY,
                        PlateCategory.VEGETABLES
                    ).encode(),
                    startDate = today
                )
            }
        ),
        GoalStarterTemplate(
            id = "sugary_drinks_max_1_week",
            label = "Sugary drinks at most 1×/week",
            input = { today ->
                GoalInput(
                    title = "Sugary drink at most 1 item per week",
                    category = GoalCategory.PLATE_BALANCE,
                    operator = GoalOperator.AT_MOST,
                    targetCount = 1,
                    targetUnit = GoalTargetUnit.ITEMS,
                    period = GoalPeriod.WEEKLY,
                    keyword = PlateBalanceGoalSpec(
                        PlateBalanceGoalRuleType.LIMIT_CATEGORY,
                        PlateCategory.SUGARY_DRINK
                    ).encode(),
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
        preparations: Set<Preparation> = emptySet(),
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
            GoalCategory.PREPARATION -> {
                val subject = when {
                    preparations == setOf(Preparation.DINING_OUT) ||
                        preparations == setOf(Preparation.DINING_OUT, Preparation.TAKEOUT) ->
                        "Eat out"

                    preparations == setOf(Preparation.TAKEOUT) -> "Get takeout"

                    preparations == setOf(Preparation.HOMEMADE) -> "Home made meals"

                    preparations == setOf(Preparation.PRE_MADE) -> "Pre-made meals"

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

            GoalCategory.PLATE_BALANCE -> {
                val spec = PlateBalanceGoalSpec.parse(keyword)
                    ?: PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_MEALS)
                val slotSuffix = slot?.let { " at ${slotDisplayName(it)}" }.orEmpty()
                when (spec.ruleType) {
                    PlateBalanceGoalRuleType.BALANCED_MEALS ->
                        "Eat balanced meals $opPhrase $countAndUnit $periodPhrase"

                    PlateBalanceGoalRuleType.BALANCED_DAYS ->
                        "Have a roughly balanced day $opPhrase $countAndUnit $periodPhrase"

                    PlateBalanceGoalRuleType.INCLUDE_CATEGORY -> {
                        val cat = plateCategoryDisplayName(spec.category ?: PlateCategory.VEGETABLES)
                        "Include $cat$slotSuffix $opPhrase $countAndUnit $periodPhrase"
                    }

                    PlateBalanceGoalRuleType.LIMIT_CATEGORY -> {
                        val cat = plateCategoryDisplayName(spec.category ?: PlateCategory.SUGARY_DRINK)
                            .replaceFirstChar { it.uppercaseChar() }
                        "$cat$slotSuffix $opPhrase $countAndUnit $periodPhrase"
                    }
                }
            }
        }.take(GoalRepository.MAX_TITLE_LENGTH)
    }

    private fun slotDisplayName(slot: EntrySlot): String = when (slot) {
        EntrySlot.BREAKFAST -> "breakfast"
        EntrySlot.MORNING_SNACK -> "morning snack"
        EntrySlot.LUNCH -> "lunch"
        EntrySlot.AFTERNOON_SNACK -> "afternoon snack"
        EntrySlot.DINNER -> "dinner"
    }

    private fun plateCategoryDisplayName(category: PlateCategory): String = when (category) {
        PlateCategory.VEGETABLES -> "vegetables"
        PlateCategory.FRUITS -> "fruits"
        PlateCategory.WHOLE_GRAINS -> "whole grains"
        PlateCategory.HEALTHY_PROTEIN -> "healthy protein"
        PlateCategory.HEALTHY_OILS -> "healthy oils"
        PlateCategory.HEALTHY_DRINK -> "water or tea"
        PlateCategory.POTATOES -> "potatoes"
        PlateCategory.REFINED_GRAINS -> "refined grains"
        PlateCategory.RED_OR_PROCESSED_MEAT -> "red or processed meat"
        PlateCategory.DAIRY -> "dairy"
        PlateCategory.FRUIT_JUICE -> "fruit juice"
        PlateCategory.SUGARY_DRINK -> "sugary drinks"
        PlateCategory.ALCOHOL -> "alcohol"
        PlateCategory.SWEETS_OR_TREATS -> "sweets"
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
