package fyi.morsel.data.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Origin
import fyi.morsel.data.ParseConfidence
import java.time.LocalDate
import java.util.Locale

data class ParsedGoalDraft(val input: GoalInput, val confidence: ParseConfidence)

/**
 * Tier 1 deterministic offline parser converting natural-language goal phrases (e.g.,
 * `"eat out at most twice per week"`, `"finish eating before 9pm at least 5 days/week"`)
 * into a structured [ParsedGoalDraft] in < 5 ms with zero Android dependencies.
 */
object GoalTextParser {
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val DURATION_WEEKS_REGEX =
        Regex("(?i)\\bfor\\s+(\\d{1,2}|one|two|three|four|six|eight|twelve)\\s+weeks?\\b")
    private val DURATION_DAYS_REGEX = Regex("(?i)\\bfor\\s+(\\d{1,3}|one|two|three|seven|thirty|ninety)\\s+days?\\b")
    private val CUTOFF_TIME_REGEX = Regex(
        "(?i)\\b(?:before|by|after)\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\b"
    )
    private val MAX_WINDOW_HOURS_REGEX = Regex(
        "(?i)\\b(?:eating\\s+window|window)\\s+(?:under|below|max|at\\s+most|<=?)\\s+(\\d{1,2})\\s*(?:h|hr|hrs|hours?)\\b"
    )
    private val TARGET_COUNT_REGEX = Regex(
        "(?i)\\b(once|twice|thrice|one|two|three|four|five|six|seven|eight|nine|ten|" +
            "eleven|twelve|thirteen|fourteen|fifteen|twenty|\\d{1,2})\\s*" +
            "(?:x|×|times?|meals?|entries|items?|days?)?\\b"
    )
    private val NUMBER_WORDS: Map<String, Int> = mapOf(
        "once" to 1,
        "one" to 1,
        "twice" to 2,
        "two" to 2,
        "thrice" to 3,
        "three" to 3,
        "four" to 4,
        "five" to 5,
        "six" to 6,
        "seven" to 7,
        "eight" to 8,
        "nine" to 9,
        "ten" to 10,
        "eleven" to 11,
        "twelve" to 12,
        "thirteen" to 13,
        "fourteen" to 14,
        "fifteen" to 15,
        "twenty" to 20,
        "thirty" to 30,
        "ninety" to 90
    )

    private val DRINK_KEYWORDS: Set<String> = setOf(
        "coffee", "espresso", "latte", "tea", "matcha", "soda", "cola", "juice",
        "water", "beer", "wine", "alcohol", "cocktail", "kombucha", "smoothie", "caffeine"
    )

    private val STRIP_FOR_KEYWORD_REGEX = Regex(
        "(?i)\\b(?:at\\s+most|no\\s+more\\s+than|at\\s+least|maximum|minimum|max|min|under|limit\\s+to|" +
            "per\\s+week|a\\s+week|weekly|per\\s+day|a\\s+day|daily|" +
            "for\\s+\\w+\\s+(?:weeks?|days?)|" +
            "once|twice|thrice|one|two|three|four|five|six|seven|eight|nine|ten|\\d{1,2}|" +
            "times?|meals?|days?|items?|entries|drink|eat|have|only|less|more|than|of)\\b|[<=/>×,.;!?]+"
    )

    fun parse(rawInput: String, today: LocalDate): ParsedGoalDraft {
        val cleaned = rawInput.trim().replace(WHITESPACE_REGEX, " ")
        if (cleaned.isEmpty()) {
            return lowConfidenceFallback(today)
        }
        val lower = cleaned.lowercase(Locale.ROOT)

        val period = parsePeriod(lower)
        val hasExplicitPeriod = period != null
        val resolvedPeriod = period ?: GoalPeriod.WEEKLY

        val endDate = parseEndDate(lower, today)
        val withoutDuration = lower
            .replace(DURATION_WEEKS_REGEX, " ")
            .replace(DURATION_DAYS_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        val explicitOperator = parseOperator(withoutDuration)
        val hasDaysUnit = Regex("(?i)\\bdays?\\b").containsMatchIn(withoutDuration)
        val hasItemsUnit = Regex("(?i)\\bitems?\\b").containsMatchIn(withoutDuration)

        // 1. Eating window ("finish eating before 9pm", "no food after 8:30pm", "eating window under 10 hours").
        val windowRule = parseEatingWindow(withoutDuration)
        if (windowRule != null) {
            val strippedTime = withoutDuration
                .replace(CUTOFF_TIME_REGEX, " ")
                .replace(MAX_WINDOW_HOURS_REGEX, " ")
            val count = extractTargetCount(strippedTime) ?: if (resolvedPeriod == GoalPeriod.WEEKLY) 5 else 1
            val operator = explicitOperator ?: GoalOperator.AT_LEAST
            val input = GoalInput(
                title = GoalTitleGenerator.generate(
                    category = GoalCategory.EATING_WINDOW,
                    operator = operator,
                    targetCount = count,
                    targetUnit = GoalTargetUnit.DAYS,
                    period = resolvedPeriod,
                    cutoffMinute = windowRule.first,
                    maxWindowMinutes = windowRule.second
                ),
                category = GoalCategory.EATING_WINDOW,
                operator = operator,
                targetCount = count,
                targetUnit = GoalTargetUnit.DAYS,
                period = resolvedPeriod,
                cutoffMinute = windowRule.first,
                maxWindowMinutes = windowRule.second,
                startDate = today,
                endDate = endDate
            )
            return ParsedGoalDraft(
                input = input,
                confidence = if (hasExplicitPeriod || extractTargetCount(strippedTime) != null) {
                    ParseConfidence.HIGH
                } else {
                    ParseConfidence.PARTIAL
                }
            )
        }

        val count = extractTargetCount(withoutDuration)

        // 2. Origin goals ("eat out", "dining out", "takeout", "home made", "cook at home", "pre-made").
        val origins = parseOrigins(withoutDuration)
        if (origins.isNotEmpty()) {
            val defaultOp = if (Origin.HOMEMADE in origins) GoalOperator.AT_LEAST else GoalOperator.AT_MOST
            val operator = explicitOperator ?: defaultOp
            val resolvedCount = count ?: if (operator == GoalOperator.AT_MOST) 2 else 5
            val unit = when {
                hasDaysUnit -> GoalTargetUnit.DAYS
                hasItemsUnit -> GoalTargetUnit.ITEMS
                else -> GoalTargetUnit.ENTRIES
            }
            val input = GoalInput(
                title = GoalTitleGenerator.generate(
                    category = GoalCategory.ORIGIN,
                    operator = operator,
                    targetCount = resolvedCount,
                    targetUnit = unit,
                    period = resolvedPeriod,
                    origins = origins
                ),
                category = GoalCategory.ORIGIN,
                operator = operator,
                targetCount = resolvedCount,
                targetUnit = unit,
                period = resolvedPeriod,
                origins = origins,
                startDate = today,
                endDate = endDate
            )
            return ParsedGoalDraft(
                input = input,
                confidence = if (count != null && hasExplicitPeriod) ParseConfidence.HIGH else ParseConfidence.PARTIAL
            )
        }

        // 3. Meal slot consistency ("eat breakfast 5 days a week").
        val slot = parseSlot(withoutDuration)
        if (slot != null) {
            val operator = explicitOperator ?: GoalOperator.AT_LEAST
            val resolvedCount = count ?: if (resolvedPeriod == GoalPeriod.WEEKLY) 5 else 1
            val input = GoalInput(
                title = GoalTitleGenerator.generate(
                    category = GoalCategory.MEAL_SLOT_CONSISTENCY,
                    operator = operator,
                    targetCount = resolvedCount,
                    targetUnit = GoalTargetUnit.DAYS,
                    period = resolvedPeriod,
                    slot = slot
                ),
                category = GoalCategory.MEAL_SLOT_CONSISTENCY,
                operator = operator,
                targetCount = resolvedCount,
                targetUnit = GoalTargetUnit.DAYS,
                period = resolvedPeriod,
                slot = slot,
                startDate = today,
                endDate = endDate
            )
            return ParsedGoalDraft(
                input = input,
                confidence = if (count != null && hasExplicitPeriod) ParseConfidence.HIGH else ParseConfidence.PARTIAL
            )
        }

        // 4. Plan adherence ("follow meal plan", "log planned meals").
        if (withoutDuration.contains("meal plan") || withoutDuration.contains("planned meal")) {
            val operator = explicitOperator ?: GoalOperator.AT_LEAST
            val resolvedCount = count ?: 5
            val unit = if (hasDaysUnit) GoalTargetUnit.DAYS else GoalTargetUnit.ENTRIES
            val requireUnchanged = withoutDuration.contains("as planned") || withoutDuration.contains("exact")
            val input = GoalInput(
                title = GoalTitleGenerator.generate(
                    category = GoalCategory.PLAN_ADHERENCE,
                    operator = operator,
                    targetCount = resolvedCount,
                    targetUnit = unit,
                    period = resolvedPeriod,
                    requireFlag = requireUnchanged
                ),
                category = GoalCategory.PLAN_ADHERENCE,
                operator = operator,
                targetCount = resolvedCount,
                targetUnit = unit,
                period = resolvedPeriod,
                requireFlag = requireUnchanged,
                startDate = today,
                endDate = endDate
            )
            return ParsedGoalDraft(
                input = input,
                confidence = if (count != null) ParseConfidence.HIGH else ParseConfidence.PARTIAL
            )
        }

        // 5. Logging habit ("log meals", "log with photo").
        if (Regex("(?i)\\blog(?:ging)?\\b").containsMatchIn(withoutDuration)) {
            val requirePhoto = withoutDuration.contains("photo") || withoutDuration.contains("picture")
            val operator = explicitOperator ?: GoalOperator.AT_LEAST
            val resolvedCount = count ?: if (resolvedPeriod == GoalPeriod.WEEKLY) 5 else 1
            val unit = if (hasDaysUnit) GoalTargetUnit.DAYS else GoalTargetUnit.ENTRIES
            val input = GoalInput(
                title = GoalTitleGenerator.generate(
                    category = GoalCategory.LOGGING_HABIT,
                    operator = operator,
                    targetCount = resolvedCount,
                    targetUnit = unit,
                    period = resolvedPeriod,
                    requireFlag = requirePhoto
                ),
                category = GoalCategory.LOGGING_HABIT,
                operator = operator,
                targetCount = resolvedCount,
                targetUnit = unit,
                period = resolvedPeriod,
                requireFlag = requirePhoto,
                startDate = today,
                endDate = endDate
            )
            return ParsedGoalDraft(
                input = input,
                confidence = if (count != null) ParseConfidence.HIGH else ParseConfidence.PARTIAL
            )
        }

        // 6. Fallback keyword frequency ("coffee at most once a day for 30 days") ONLY when numeric target + operator/period exist.
        val candidateKeyword = withoutDuration
            .replace(STRIP_FOR_KEYWORD_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (count != null &&
            (explicitOperator != null || hasExplicitPeriod) &&
            candidateKeyword.length in GoalRepository.MIN_KEYWORD_LENGTH..GoalRepository.MAX_KEYWORD_LENGTH
        ) {
            val operator = explicitOperator ?: GoalOperator.AT_LEAST
            val unit = when {
                hasDaysUnit -> GoalTargetUnit.DAYS
                hasItemsUnit -> GoalTargetUnit.ITEMS
                else -> GoalTargetUnit.ITEMS
            }
            val itemTypeFilter = if (candidateKeyword.split(" ").any { it in DRINK_KEYWORDS }) {
                ItemType.DRINK
            } else {
                null
            }
            val input = GoalInput(
                title = GoalTitleGenerator.generate(
                    category = GoalCategory.KEYWORD_FREQUENCY,
                    operator = operator,
                    targetCount = count,
                    targetUnit = unit,
                    period = resolvedPeriod,
                    keyword = candidateKeyword
                ),
                category = GoalCategory.KEYWORD_FREQUENCY,
                operator = operator,
                targetCount = count,
                targetUnit = unit,
                period = resolvedPeriod,
                keyword = candidateKeyword,
                itemTypeFilter = itemTypeFilter,
                startDate = today,
                endDate = endDate
            )
            return ParsedGoalDraft(
                input = input,
                confidence = if (explicitOperator != null && hasExplicitPeriod) {
                    ParseConfidence.HIGH
                } else {
                    ParseConfidence.PARTIAL
                }
            )
        }

        return lowConfidenceFallback(today)
    }

    private fun parsePeriod(lower: String): GoalPeriod? = when {
        Regex("(?i)\\b(?:per\\s+day|a\\s+day|daily|each\\s+day|every\\s+day)\\b|/\\s*day\\b")
            .containsMatchIn(lower) -> GoalPeriod.DAILY

        Regex("(?i)\\b(?:per\\s+week|a\\s+week|weekly|each\\s+week|every\\s+week)\\b|/\\s*week\\b|/\\s*wk\\b")
            .containsMatchIn(lower) -> GoalPeriod.WEEKLY

        else -> null
    }

    private fun parseEndDate(lower: String, today: LocalDate): LocalDate? {
        DURATION_WEEKS_REGEX.find(lower)?.let { match ->
            val weeks = parseNumberToken(match.groupValues[1]) ?: return@let
            return today.plusWeeks(weeks.toLong()).minusDays(1)
        }
        DURATION_DAYS_REGEX.find(lower)?.let { match ->
            val days = parseNumberToken(match.groupValues[1]) ?: return@let
            return today.plusDays(days.toLong().coerceAtLeast(1L) - 1L)
        }
        return null
    }

    private fun parseOperator(text: String): GoalOperator? = when {
        Regex("(?i)\\b(?:at\\s+most|no\\s+more\\s+than|max|maximum|under|limit\\s+to)\\b|<=")
            .containsMatchIn(text) -> GoalOperator.AT_MOST

        Regex("(?i)\\b(?:at\\s+least|min|minimum)\\b|>=")
            .containsMatchIn(text) -> GoalOperator.AT_LEAST

        else -> null
    }

    /** Returns `(cutoffMinute, maxWindowMinutes)` or `null` if not an eating-window phrase. */
    private fun parseEatingWindow(text: String): Pair<Int?, Int?>? {
        MAX_WINDOW_HOURS_REGEX.find(text)?.let { match ->
            val hours = match.groupValues[1].toIntOrNull()?.coerceIn(1, 24) ?: return@let
            return null to (hours * 60)
        }
        val mentionsEatingWindow = text.contains("finish eating") ||
            text.contains("stop eating") ||
            text.contains("no food after") ||
            text.contains("done eating") ||
            text.contains("eating window")
        if (!mentionsEatingWindow) return null

        val timeMatch = CUTOFF_TIME_REGEX.find(text) ?: return null
        val rawHour = timeMatch.groupValues[1].toIntOrNull() ?: return null
        val minute = timeMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
        val meridiem = timeMatch.groupValues[3].lowercase(Locale.ROOT)
        val hour24 = when (meridiem) {
            "pm" -> if (rawHour in 1..11) rawHour + 12 else rawHour
            "am" -> if (rawHour == 12) 0 else rawHour
            else -> if (rawHour in 1..11) rawHour + 12 else rawHour // Evening default for "before 9"
        }.coerceIn(0, 23)
        val logicalMinute = if (hour24 < 4) hour24 * 60 + minute + 1440 else hour24 * 60 + minute
        return logicalMinute to null
    }

    private fun parseOrigins(text: String): Set<Origin> = buildSet {
        if (text.contains("eat out") || text.contains("eating out") || text.contains("dining out") ||
            text.contains("restaurant")
        ) {
            add(Origin.DINING_OUT)
        }
        if (text.contains("takeout") || text.contains("take-out") || text.contains("take out") ||
            text.contains("delivery")
        ) {
            add(Origin.TAKEOUT)
        }
        if (text.contains("home made") || text.contains("homemade") || text.contains("home-made") ||
            text.contains("cook at home") || text.contains("cooking at home")
        ) {
            add(Origin.HOMEMADE)
        }
        if (text.contains("pre-made") || text.contains("premade") || text.contains("pre made")) {
            add(Origin.PRE_MADE)
        }
    }

    private fun parseSlot(text: String): EntrySlot? = when {
        text.contains("breakfast") -> EntrySlot.BREAKFAST
        text.contains("morning snack") -> EntrySlot.MORNING_SNACK
        text.contains("lunch") -> EntrySlot.LUNCH
        text.contains("afternoon snack") -> EntrySlot.AFTERNOON_SNACK
        text.contains("dinner") -> EntrySlot.DINNER
        else -> null
    }

    private fun extractTargetCount(text: String): Int? {
        for (match in TARGET_COUNT_REGEX.findAll(text)) {
            val number = parseNumberToken(match.groupValues[1]) ?: continue
            if (number in GoalRepository.MIN_TARGET_COUNT..GoalRepository.MAX_TARGET_COUNT) {
                return number
            }
        }
        return null
    }

    private fun parseNumberToken(token: String): Int? {
        val lower = token.trim().lowercase(Locale.ROOT)
        return lower.toIntOrNull() ?: NUMBER_WORDS[lower]
    }

    private fun lowConfidenceFallback(today: LocalDate): ParsedGoalDraft = ParsedGoalDraft(
        input = GoalStarterTemplates.ALL.first().input(today),
        confidence = ParseConfidence.LOW
    )
}
