package fyi.morsel.data.ai

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntryItemDraft
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryScheduleCalculator
import fyi.morsel.data.PlannedScheduleSpec
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

sealed interface MealPlanAiParseResult {
    data class Success(val draft: ParsedMealPlanDraft) : MealPlanAiParseResult
    data object Unavailable : MealPlanAiParseResult
    data object Failed : MealPlanAiParseResult
}

interface MealPlanAiParser {
    suspend fun isAvailable(): Boolean
    suspend fun parse(input: String, now: LocalDateTime): MealPlanAiParseResult
}

object MealPlanAiPrompt {
    const val MAX_OUTPUT_TOKENS = 160
    const val TEMPERATURE = 0.1

    /**
     * System prompt for Tier 2 on-device meal plan parsing. Passes ONLY the current civil date,
     * weekday, and local wall-clock time — never past meals or user history.
     */
    fun systemInstruction(now: LocalDateTime): String {
        val dateIso = now.toLocalDate().toString()
        val weekday = now.dayOfWeek.name
        val timeIso = now.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString()
        return """
            You parse a user's short meal planning phrase into structured JSON.
            Current local context: date=$dateIso, weekday=$weekday, time=$timeIso.
            Respond ONLY with a single JSON object and no other text:
            {"description":"<meal text or empty>","slot":"BREAKFAST"|"MORNING_SNACK"|"LUNCH"|"AFTERNOON_SNACK"|"DINNER"|null,"time":"HH:mm"|null,"mode":"SPAN"|"WEEKDAYS"|"SINGLE_DAY"|null,"startDate":"YYYY-MM-DD"|null,"dayCount":<1..30 or null>,"weekdays":["MONDAY",...]|null,"weekCount":<1..4 or null>}
            Rules:
            - Keep "description" concise and natural with no dates, times, or slot names.
            - Use null for any field not specified or implied by the phrase.
            - Cap dayCount at 30 and weekCount at 4.
            - No markdown, no explanations, no emojis.
        """.trimIndent()
    }

    fun userPrompt(input: String): String = "Parse this meal plan request: ${input.trim()}"
}

object MealPlanAiResponseParser {
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val json = Json { isLenient = true }

    fun parse(rawOutput: String, today: LocalDate): MealPlanAiParseResult {
        val obj = extractJsonObject(rawOutput) ?: return MealPlanAiParseResult.Failed

        val description = sanitizeDescription(obj.stringOrNull("description").orEmpty())
        val slot = parseSlot(obj.stringOrNull("slot"))
        val plannedTime = parseTime(obj.stringOrNull("time"))
        val schedule = parseSchedule(obj, today)

        val items = if (description.isNotEmpty()) {
            listOf(PlannedEntryItemDraft(type = ItemType.FOOD, description = description))
        } else {
            emptyList()
        }

        if (items.isEmpty() && slot == null && plannedTime == null && schedule == null) {
            return MealPlanAiParseResult.Failed
        }

        val confidence = when {
            items.isNotEmpty() && slot != null && schedule != null -> ParseConfidence.HIGH
            items.isNotEmpty() || slot != null || schedule != null -> ParseConfidence.PARTIAL
            else -> ParseConfidence.LOW
        }

        return MealPlanAiParseResult.Success(
            ParsedMealPlanDraft(
                items = items,
                slot = slot,
                plannedTime = plannedTime,
                schedule = schedule,
                confidence = confidence
            )
        )
    }

    private fun parseSchedule(obj: JsonObject, today: LocalDate): PlannedScheduleSpec? {
        val mode = obj.stringOrNull("mode")?.trim()?.uppercase(Locale.ROOT)
        val startDate = obj.stringOrNull("startDate")?.let(::parseDate)?.takeIf { !it.isBefore(today) } ?: today
        val dayCount = obj.intOrNull("dayCount")?.coerceIn(1, PlannedEntryScheduleCalculator.MAX_BATCH_DATES)
        val weekdays = parseWeekdays(obj["weekdays"] as? JsonArray)
        val weekCount = obj.intOrNull("weekCount")?.coerceIn(1, PlannedEntryScheduleCalculator.MAX_WEEK_COUNT)

        return when (mode) {
            "WEEKDAYS" -> if (weekdays.isNotEmpty()) {
                PlannedScheduleSpec.Weekdays(
                    startDate = startDate,
                    daysOfWeek = weekdays,
                    weekCount = weekCount ?: 1
                )
            } else {
                null
            }

            "SPAN" -> PlannedScheduleSpec.Span(
                startDate = startDate,
                dayCount = dayCount ?: 1
            )

            "SINGLE_DAY" -> PlannedScheduleSpec.SingleDay(startDate)

            else -> when {
                weekdays.isNotEmpty() -> PlannedScheduleSpec.Weekdays(
                    startDate = startDate,
                    daysOfWeek = weekdays,
                    weekCount = weekCount ?: 1
                )

                dayCount != null && dayCount > 1 -> PlannedScheduleSpec.Span(
                    startDate = startDate,
                    dayCount = dayCount
                )

                obj.stringOrNull("startDate")?.let(::parseDate) != null -> PlannedScheduleSpec.SingleDay(startDate)

                else -> null
            }
        }
    }

    private fun extractJsonObject(rawOutput: String): JsonObject? {
        val trimmed = stripCodeFence(rawOutput.trim())
        val direct = tryParseObject(trimmed)
        if (direct != null) return direct

        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return tryParseObject(trimmed.substring(start, end + 1))
    }

    private fun tryParseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun stripCodeFence(text: String): String {
        if (!text.startsWith("```")) return text
        val firstNewline = text.indexOf('\n')
        if (firstNewline < 0) return text
        val withoutOpening = text.substring(firstNewline + 1)
        val closingIndex = withoutOpening.lastIndexOf("```")
        return if (closingIndex >= 0) {
            withoutOpening.substring(0, closingIndex).trim()
        } else {
            withoutOpening.trim()
        }
    }

    private fun sanitizeDescription(raw: String): String {
        var cleaned = raw.trim()
        while (cleaned.length >= 2 && isMatchingQuotePair(cleaned.first(), cleaned.last())) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        cleaned = cleaned.replace(WHITESPACE_REGEX, " ").trim()
        if (cleaned.length > PlannedEntryRepository.MAX_DESCRIPTION_LENGTH) {
            cleaned = cleaned.take(PlannedEntryRepository.MAX_DESCRIPTION_LENGTH).trimEnd()
        }
        return cleaned
    }

    private fun isMatchingQuotePair(first: Char, last: Char): Boolean = (first == '"' && last == '"') ||
        (first == '\'' && last == '\'') ||
        (first == '\u201C' && last == '\u201D')

    private fun parseSlot(raw: String?): EntrySlot? = when (raw?.trim()?.uppercase(Locale.ROOT)?.replace(' ', '_')) {
        "BREAKFAST" -> EntrySlot.BREAKFAST
        "MORNING_SNACK" -> EntrySlot.MORNING_SNACK
        "LUNCH" -> EntrySlot.LUNCH
        "AFTERNOON_SNACK" -> EntrySlot.AFTERNOON_SNACK
        "DINNER", "SUPPER" -> EntrySlot.DINNER
        else -> null
    }

    private fun parseTime(raw: String?): LocalTime? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            LocalTime.parse(text).truncatedTo(ChronoUnit.MINUTES)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseDate(raw: String): LocalDate? {
        val text = raw.trim().takeIf { it.isNotEmpty() } ?: return null
        return try {
            LocalDate.parse(text)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseWeekdays(array: JsonArray?): Set<DayOfWeek> {
        if (array == null) return emptySet()
        return buildSet {
            for (element in array) {
                val token = (element as? JsonPrimitive)?.contentOrNull?.trim() ?: continue
                parseDayOfWeek(token)?.let(::add)
            }
        }
    }

    private fun parseDayOfWeek(token: String): DayOfWeek? = when {
        token.startsWith("mon", ignoreCase = true) -> DayOfWeek.MONDAY
        token.startsWith("tue", ignoreCase = true) -> DayOfWeek.TUESDAY
        token.startsWith("wed", ignoreCase = true) -> DayOfWeek.WEDNESDAY
        token.startsWith("thu", ignoreCase = true) -> DayOfWeek.THURSDAY
        token.startsWith("fri", ignoreCase = true) -> DayOfWeek.FRIDAY
        token.startsWith("sat", ignoreCase = true) -> DayOfWeek.SATURDAY
        token.startsWith("sun", ignoreCase = true) -> DayOfWeek.SUNDAY
        else -> null
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.contentOrNull?.takeUnless { it.equals("null", ignoreCase = true) }
    }

    private fun JsonObject.intOrNull(key: String): Int? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.intOrNull
    }
}
