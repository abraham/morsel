package fyi.morsel.data.ai

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Origin
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.GoalTitleGenerator
import fyi.morsel.data.goals.ParsedGoalDraft
import java.time.LocalDate
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

sealed interface GoalAiParseResult {
    data class Success(val draft: ParsedGoalDraft) : GoalAiParseResult
    data object Unavailable : GoalAiParseResult
    data object Failed : GoalAiParseResult
}

interface GoalAiParser {
    suspend fun isAvailable(): Boolean
    suspend fun parse(input: String, today: LocalDate): GoalAiParseResult
}

object GoalAiPrompt {
    const val MAX_OUTPUT_TOKENS = 160
    const val TEMPERATURE = 0.1

    fun systemInstruction(today: LocalDate): String = """
        You parse a user's habit goal phrase into structured SMART goal JSON.
        Current local date: $today.
        Respond ONLY with a single JSON object and no other text:
        {"title":"<short title>","category":"ORIGIN"|"MEAL_SLOT_CONSISTENCY"|"EATING_WINDOW"|"KEYWORD_FREQUENCY"|"LOGGING_HABIT"|"PLAN_ADHERENCE","operator":"AT_MOST"|"AT_LEAST","targetCount":<1..99>,"targetUnit":"ENTRIES"|"ITEMS"|"DAYS","period":"DAILY"|"WEEKLY","origins":["HOMEMADE"|"PRE_MADE"|"TAKEOUT"|"DINING_OUT"]|null,"slot":"BREAKFAST"|"MORNING_SNACK"|"LUNCH"|"AFTERNOON_SNACK"|"DINNER"|null,"cutoffMinute":<0..1679>|null,"maxWindowMinutes":<60..1440>|null,"keyword":"<2..40 chars>"|null,"itemTypeFilter":"FOOD"|"DRINK"|null,"requireFlag":false,"endDate":"YYYY-MM-DD"|null}
        Rules:
        - Behavioral eating/drinking/logging goals only (never calories or weight).
        - Use null for unused fields; no markdown, no explanations, no emojis.
    """.trimIndent()

    fun userPrompt(input: String): String = "Parse this SMART goal request: ${input.trim()}"
}

object GoalAiResponseParser {
    private val json = Json { isLenient = true }

    fun parse(rawOutput: String, today: LocalDate): GoalAiParseResult {
        val obj = extractJsonObject(rawOutput) ?: return GoalAiParseResult.Failed
        val category = obj.stringOrNull("category")?.let { enumOrNull<GoalCategory>(it) }
            ?: return GoalAiParseResult.Failed
        val operator = obj.stringOrNull("operator")?.let { enumOrNull<GoalOperator>(it) } ?: GoalOperator.AT_LEAST
        val targetCount = (obj.intOrNull("targetCount") ?: 1)
            .coerceIn(GoalRepository.MIN_TARGET_COUNT, GoalRepository.MAX_TARGET_COUNT)
        val rawUnit = obj.stringOrNull("targetUnit")?.let { enumOrNull<GoalTargetUnit>(it) }
        val targetUnit = if (rawUnit != null && rawUnit in category.allowedUnits()) rawUnit else category.defaultUnit()
        val period = obj.stringOrNull("period")?.let { enumOrNull<GoalPeriod>(it) } ?: GoalPeriod.WEEKLY

        val origins = parseOrigins(obj["origins"] as? JsonArray)
        val slot = obj.stringOrNull("slot")?.let { enumOrNull<EntrySlot>(it) }
        val cutoffMinute = obj.intOrNull("cutoffMinute")?.takeIf { it in 0..1679 }
        val maxWindowMinutes = if (cutoffMinute == null) {
            obj.intOrNull("maxWindowMinutes")?.takeIf { it in 60..1440 }
        } else {
            null
        }
        val keyword = obj.stringOrNull("keyword")
            ?.trim()
            ?.takeIf { it.length in GoalRepository.MIN_KEYWORD_LENGTH..GoalRepository.MAX_KEYWORD_LENGTH }
        val itemTypeFilter = obj.stringOrNull("itemTypeFilter")?.let { enumOrNull<ItemType>(it) }
        val requireFlag = obj.booleanOrNull("requireFlag") ?: false
        val endDate = obj.stringOrNull("endDate")?.let(::parseDateOrNull)?.takeIf { !it.isBefore(today) }

        // Reject incomplete category-specific payloads instead of saving invalid goals.
        when (category) {
            GoalCategory.ORIGIN -> if (origins.isEmpty()) return GoalAiParseResult.Failed

            GoalCategory.MEAL_SLOT_CONSISTENCY -> if (slot == null) return GoalAiParseResult.Failed

            GoalCategory.EATING_WINDOW -> if (cutoffMinute == null && maxWindowMinutes == null) {
                return GoalAiParseResult.Failed
            }

            GoalCategory.KEYWORD_FREQUENCY -> if (keyword == null) return GoalAiParseResult.Failed

            GoalCategory.LOGGING_HABIT,
            GoalCategory.PLAN_ADHERENCE -> Unit
        }

        val title = obj.stringOrNull("title")
            ?.trim()
            ?.take(GoalRepository.MAX_TITLE_LENGTH)
            ?.takeIf { it.isNotEmpty() }
            ?: GoalTitleGenerator.generate(
                category = category,
                operator = operator,
                targetCount = targetCount,
                targetUnit = targetUnit,
                period = period,
                origins = origins,
                slot = slot,
                cutoffMinute = cutoffMinute,
                maxWindowMinutes = maxWindowMinutes,
                keyword = keyword,
                requireFlag = requireFlag
            )

        return GoalAiParseResult.Success(
            ParsedGoalDraft(
                input = GoalInput(
                    title = title,
                    category = category,
                    operator = operator,
                    targetCount = targetCount,
                    targetUnit = targetUnit,
                    period = period,
                    origins = if (category == GoalCategory.ORIGIN) origins else emptySet(),
                    slot = if (category == GoalCategory.MEAL_SLOT_CONSISTENCY) slot else null,
                    cutoffMinute = if (category == GoalCategory.EATING_WINDOW) cutoffMinute else null,
                    maxWindowMinutes = if (category == GoalCategory.EATING_WINDOW) maxWindowMinutes else null,
                    keyword = if (category == GoalCategory.KEYWORD_FREQUENCY) keyword else null,
                    itemTypeFilter = if (category == GoalCategory.ORIGIN ||
                        category == GoalCategory.KEYWORD_FREQUENCY
                    ) {
                        itemTypeFilter
                    } else {
                        null
                    },
                    requireFlag = if (category == GoalCategory.LOGGING_HABIT ||
                        category == GoalCategory.PLAN_ADHERENCE
                    ) {
                        requireFlag
                    } else {
                        false
                    },
                    startDate = today,
                    endDate = endDate
                ),
                confidence = ParseConfidence.HIGH
            )
        )
    }

    private fun parseOrigins(array: JsonArray?): Set<Origin> {
        if (array == null) return emptySet()
        return buildSet {
            for (element in array) {
                val token = (element as? JsonPrimitive)?.contentOrNull ?: continue
                enumOrNull<Origin>(token)?.let(::add)
            }
        }
    }

    private fun extractJsonObject(rawOutput: String): JsonObject? {
        val trimmed = stripCodeFence(rawOutput.trim())
        tryParseObject(trimmed)?.let { return it }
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
        val closing = withoutOpening.lastIndexOf("```")
        return if (closing >= 0) withoutOpening.substring(0, closing).trim() else withoutOpening.trim()
    }

    private fun parseDateOrNull(raw: String): LocalDate? = try {
        LocalDate.parse(raw.trim())
    } catch (_: Exception) {
        null
    }

    private inline fun <reified T : Enum<T>> enumOrNull(raw: String): T? {
        val normalized = raw.trim().uppercase(Locale.ROOT).replace(' ', '_').replace('-', '_')
        return enumValues<T>().firstOrNull { it.name == normalized }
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

    private fun JsonObject.booleanOrNull(key: String): Boolean? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.booleanOrNull
    }
}
