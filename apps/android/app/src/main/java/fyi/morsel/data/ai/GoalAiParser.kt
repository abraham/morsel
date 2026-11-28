package fyi.morsel.data.ai

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import fyi.morsel.data.ai.AiJsonResponseParser.booleanOrNull
import fyi.morsel.data.ai.AiJsonResponseParser.intOrNull
import fyi.morsel.data.ai.AiJsonResponseParser.stringOrNull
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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

    suspend fun systemInstruction(promptStore: AiPromptStore, today: LocalDate): String = AiPromptTemplate.render(
        promptStore.load(AiPromptAsset.GOAL_SYSTEM),
        mapOf("today" to today.toString())
    )

    suspend fun userPrompt(promptStore: AiPromptStore, input: String): String = AiPromptTemplate.render(
        promptStore.load(AiPromptAsset.GOAL_USER),
        mapOf("input" to input.trim())
    )
}

object GoalAiResponseParser {
    fun parse(rawOutput: String, today: LocalDate): GoalAiParseResult {
        val obj = AiJsonResponseParser.extractJsonObject(rawOutput) ?: return GoalAiParseResult.Failed
        val rawCategory = obj.stringOrNull("category") ?: return GoalAiParseResult.Failed
        val category = if (rawCategory.trim().equals("ORIGIN", ignoreCase = true)) {
            GoalCategory.PREPARATION
        } else {
            enumOrNull<GoalCategory>(rawCategory)
        } ?: return GoalAiParseResult.Failed
        val operator = obj.stringOrNull("operator")?.let { enumOrNull<GoalOperator>(it) } ?: GoalOperator.AT_LEAST
        val targetCount = (obj.intOrNull("targetCount") ?: 1)
            .coerceIn(GoalRepository.MIN_TARGET_COUNT, GoalRepository.MAX_TARGET_COUNT)
        val rawUnit = obj.stringOrNull("targetUnit")?.let { enumOrNull<GoalTargetUnit>(it) }
        val targetUnit = if (rawUnit != null && rawUnit in category.allowedUnits()) rawUnit else category.defaultUnit()
        val period = obj.stringOrNull("period")?.let { enumOrNull<GoalPeriod>(it) } ?: GoalPeriod.WEEKLY

        val preparations = parsePreparations((obj["preparations"] ?: obj["origins"]) as? JsonArray)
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
            GoalCategory.PREPARATION -> if (preparations.isEmpty()) return GoalAiParseResult.Failed

            GoalCategory.MEAL_SLOT_CONSISTENCY -> if (slot == null) return GoalAiParseResult.Failed

            GoalCategory.EATING_WINDOW -> if (cutoffMinute == null && maxWindowMinutes == null) {
                return GoalAiParseResult.Failed
            }

            GoalCategory.KEYWORD_FREQUENCY -> if (keyword == null) return GoalAiParseResult.Failed

            GoalCategory.LOGGING_HABIT,
            GoalCategory.PLAN_ADHERENCE -> Unit

            GoalCategory.PLATE_BALANCE -> if (fyi.morsel.data.goals.PlateBalanceGoalSpec.parse(keyword) == null) {
                return GoalAiParseResult.Failed
            }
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
                preparations = preparations,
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
                    preparations = if (category == GoalCategory.PREPARATION) preparations else emptySet(),
                    slot = if (category == GoalCategory.MEAL_SLOT_CONSISTENCY) slot else null,
                    cutoffMinute = if (category == GoalCategory.EATING_WINDOW) cutoffMinute else null,
                    maxWindowMinutes = if (category == GoalCategory.EATING_WINDOW) maxWindowMinutes else null,
                    keyword = if (category == GoalCategory.KEYWORD_FREQUENCY) keyword else null,
                    itemTypeFilter = if (category == GoalCategory.PREPARATION ||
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

    private fun parsePreparations(array: JsonArray?): Set<Preparation> {
        if (array == null) return emptySet()
        return buildSet {
            for (element in array) {
                val token = (element as? JsonPrimitive)?.contentOrNull ?: continue
                enumOrNull<Preparation>(token)?.let(::add)
            }
        }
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
}
