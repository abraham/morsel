package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object SyncGoalAndPlanRecordMappers {
    private val PLANNED_ITEM_KEYS = setOf("uuid", "position", "type", "description")
    private val PLANNED_CONTENT_KEYS = setOf("batchId", "plannedDate", "slot", "plannedTime", "items", "createdAt")
    private val PLANNED_STATUS_KEYS = setOf("status", "loggedEntryUuid", "loggedAsPlanned")
    private val GOAL_DEFINITION_KEYS = setOf(
        "title",
        "motivationNote",
        "category",
        "operator",
        "targetCount",
        "targetUnit",
        "period",
        "originsCsv",
        "slotId",
        "maxDriftMinutes",
        "cutoffMinute",
        "maxWindowMinutes",
        "keyword",
        "itemTypeFilter",
        "requireFlag",
        "startDate",
        "endDate",
        "createdAt"
    )
    private val GOAL_STATE_KEYS = setOf("status", "pinnedToHome")
    private val ITEM_PLATE_OVERRIDE_KEYS = setOf("descriptionHash", "spansJson", "source")
    private val PHRASE_PLATE_OVERRIDE_KEYS = setOf("displayPhrase", "categoriesCsv")

    // ---- PLANNED_ENTRY ----

    fun encodePlannedEntryContent(
        plan: PlannedEntryEntity,
        items: List<PlannedEntryItemEntity>,
        existingValue: JsonObject? = null
    ): JsonObject {
        val existingItemsByUuid = (existingValue?.get("items") as? JsonArray)
            ?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val uuid = obj.optionalString("uuid") ?: return@mapNotNull null
                uuid to obj
            }
            ?.toMap()
            .orEmpty()

        val encodedItems = items
            .sortedWith(compareBy<PlannedEntryItemEntity> { it.position }.thenBy { it.uuid })
            .map { item ->
                CanonicalJson.mergePreservingUnknownFields(
                    existing = existingItemsByUuid[item.uuid],
                    knownFields = mapOf(
                        "uuid" to JsonPrimitive(item.uuid),
                        "position" to JsonPrimitive(item.position),
                        "type" to JsonPrimitive(item.type),
                        "description" to JsonPrimitive(item.description)
                    ),
                    knownKeys = PLANNED_ITEM_KEYS
                )
            }

        return CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "batchId" to plan.batchId?.let(::JsonPrimitive),
                "plannedDate" to JsonPrimitive(plan.plannedDate),
                "slot" to JsonPrimitive(plan.slot),
                "plannedTime" to plan.plannedTime?.let(::JsonPrimitive),
                "items" to JsonArray(encodedItems),
                "createdAt" to JsonPrimitive(plan.createdAt)
            ),
            knownKeys = PLANNED_CONTENT_KEYS
        )
    }

    fun decodePlannedEntryContent(value: JsonObject): SyncDecodeResult<PlannedEntryContentPayload> {
        val plannedDate = value.optionalString("plannedDate")?.takeIf(::isValidSyncIsoDate)
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing valid plannedDate")
        val slotRaw = value.optionalString("slot")
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing slot")
        val slot = syncEnumValueOrNull<EntrySlot>(slotRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown PLANNED_ENTRY slot '$slotRaw'")
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing createdAt")
        val itemsArray = value["items"] as? JsonArray
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY missing items array")

        val decodedItems = ArrayList<PlannedItemPayload>(itemsArray.size)
        for (element in itemsArray) {
            val itemObj = element as? JsonObject
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item must be an object")
            val uuid = itemObj.optionalString("uuid")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing uuid")
            val position = itemObj.optionalInt("position")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing position")
            val typeRaw = itemObj.optionalString("type")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing type")
            val type = syncEnumValueOrNull<ItemType>(typeRaw)
                ?: return SyncDecodeResult.Unsupported("Unknown PLANNED_ENTRY item type '$typeRaw'")
            val description = itemObj.optionalString("description")
                ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY item missing description")
            decodedItems += PlannedItemPayload(
                uuid = uuid,
                position = position,
                type = type,
                description = description
            )
        }

        return SyncDecodeResult.Ok(
            PlannedEntryContentPayload(
                batchId = value.optionalString("batchId"),
                plannedDate = plannedDate,
                slot = slot,
                plannedTime = value.optionalString("plannedTime"),
                items = decodedItems,
                createdAt = createdAt
            )
        )
    }

    fun encodePlannedEntryStatus(
        plan: PlannedEntryEntity,
        loggedEntryUuid: String?,
        existingValue: JsonObject? = null
    ): JsonObject = CanonicalJson.mergePreservingUnknownFields(
        existing = existingValue,
        knownFields = mapOf(
            "status" to JsonPrimitive(plan.status),
            "loggedEntryUuid" to loggedEntryUuid?.let(::JsonPrimitive),
            "loggedAsPlanned" to plan.loggedAsPlanned?.let(::JsonPrimitive)
        ),
        knownKeys = PLANNED_STATUS_KEYS
    )

    fun decodePlannedEntryStatus(value: JsonObject): SyncDecodeResult<PlannedEntryStatusPayload> {
        val statusRaw = value.optionalString("status")
            ?: return SyncDecodeResult.Unsupported("PLANNED_ENTRY status missing")
        val status = syncEnumValueOrNull<PlannedEntryStatus>(statusRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown PlannedEntryStatus '$statusRaw'")
        return SyncDecodeResult.Ok(
            PlannedEntryStatusPayload(
                status = status,
                loggedEntryUuid = value.optionalString("loggedEntryUuid"),
                loggedAsPlanned = value.optionalBoolean("loggedAsPlanned")
            )
        )
    }

    fun toPlannedEntryEntities(
        uuid: String,
        content: PlannedEntryContentPayload,
        status: PlannedEntryStatusPayload,
        loggedEntryId: Long?,
        updatedAt: Long,
        id: Long = 0L
    ): Pair<PlannedEntryEntity, List<PlannedEntryItemEntity>> {
        val entity = PlannedEntryEntity(
            id = id,
            uuid = uuid,
            batchId = content.batchId,
            plannedDate = content.plannedDate,
            slot = content.slot.name,
            plannedTime = content.plannedTime,
            status = status.status.name,
            loggedEntryId = loggedEntryId,
            loggedAsPlanned = status.loggedAsPlanned,
            createdAt = content.createdAt,
            updatedAt = updatedAt
        )
        val itemEntities = content.items
            .sortedWith(compareBy<PlannedItemPayload> { it.position }.thenBy { it.uuid })
            .mapIndexed { compactedPos, item -> item.toEntity(plannedEntryId = id, position = compactedPos) }
        return entity to itemEntities
    }

    // ---- GOAL ----

    fun encodeGoalDefinition(goal: GoalEntity, existingValue: JsonObject? = null): JsonObject {
        val canonicalCategory = if (goal.category == "ORIGIN") GoalCategory.PREPARATION.name else goal.category
        return CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "title" to JsonPrimitive(goal.title),
                "motivationNote" to goal.motivationNote?.let(::JsonPrimitive),
                "category" to JsonPrimitive(canonicalCategory),
                "operator" to JsonPrimitive(goal.operator),
                "targetCount" to JsonPrimitive(goal.targetCount),
                "targetUnit" to JsonPrimitive(goal.targetUnit),
                "period" to JsonPrimitive(goal.period),
                "originsCsv" to goal.originsCsv?.let(::JsonPrimitive),
                "slotId" to goal.slotId?.let(::JsonPrimitive),
                "maxDriftMinutes" to goal.maxDriftMinutes?.let(::JsonPrimitive),
                "cutoffMinute" to goal.cutoffMinute?.let(::JsonPrimitive),
                "maxWindowMinutes" to goal.maxWindowMinutes?.let(::JsonPrimitive),
                "keyword" to goal.keyword?.let(::JsonPrimitive),
                "itemTypeFilter" to goal.itemTypeFilter?.let(::JsonPrimitive),
                "requireFlag" to JsonPrimitive(goal.requireFlag),
                "startDate" to JsonPrimitive(goal.startDate),
                "endDate" to goal.endDate?.let(::JsonPrimitive),
                "createdAt" to JsonPrimitive(goal.createdAt)
            ),
            knownKeys = GOAL_DEFINITION_KEYS
        )
    }

    fun decodeGoalDefinition(value: JsonObject): SyncDecodeResult<GoalDefinitionPayload> {
        val title = value.optionalString("title")
            ?: return SyncDecodeResult.Unsupported("GOAL missing title")
        val categoryRaw = value.optionalString("category")
            ?: return SyncDecodeResult.Unsupported("GOAL missing category")
        val category = if (categoryRaw == "ORIGIN") {
            GoalCategory.PREPARATION
        } else {
            syncEnumValueOrNull<GoalCategory>(categoryRaw)
                ?: return SyncDecodeResult.Unsupported("Unknown GoalCategory '$categoryRaw'")
        }
        val operatorRaw = value.optionalString("operator")
            ?: return SyncDecodeResult.Unsupported("GOAL missing operator")
        val operator = syncEnumValueOrNull<GoalOperator>(operatorRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalOperator '$operatorRaw'")
        val targetCount = value.optionalInt("targetCount")
            ?: return SyncDecodeResult.Unsupported("GOAL missing targetCount")
        val targetUnitRaw = value.optionalString("targetUnit")
            ?: return SyncDecodeResult.Unsupported("GOAL missing targetUnit")
        val targetUnit = syncEnumValueOrNull<GoalTargetUnit>(targetUnitRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalTargetUnit '$targetUnitRaw'")
        val periodRaw = value.optionalString("period")
            ?: return SyncDecodeResult.Unsupported("GOAL missing period")
        val period = syncEnumValueOrNull<GoalPeriod>(periodRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalPeriod '$periodRaw'")

        val originsCsv = value.optionalString("originsCsv")
        if (originsCsv != null) {
            for (token in originsCsv.split(',')) {
                val trimmed = token.trim()
                if (trimmed.isNotEmpty() && syncEnumValueOrNull<Preparation>(trimmed) == null) {
                    return SyncDecodeResult.Unsupported("Unknown Preparation '$trimmed' in GOAL originsCsv")
                }
            }
        }
        val slotId = when (val rawSlot = value.optionalString("slotId")) {
            null -> null

            else -> syncEnumValueOrNull<EntrySlot>(rawSlot)
                ?: return SyncDecodeResult.Unsupported("Unknown EntrySlot '$rawSlot' in GOAL")
        }
        val itemTypeFilter = when (val rawFilter = value.optionalString("itemTypeFilter")) {
            null -> null

            else -> syncEnumValueOrNull<ItemType>(rawFilter)
                ?: return SyncDecodeResult.Unsupported("Unknown ItemType '$rawFilter' in GOAL")
        }
        val requireFlag = value.optionalBoolean("requireFlag")
            ?: return SyncDecodeResult.Unsupported("GOAL missing requireFlag")
        val startDate = value.optionalString("startDate")?.takeIf(::isValidSyncIsoDate)
            ?: return SyncDecodeResult.Unsupported("GOAL missing valid startDate")
        val endDate = when (val rawEnd = value.optionalString("endDate")) {
            null -> null

            else -> rawEnd.takeIf(::isValidSyncIsoDate)
                ?: return SyncDecodeResult.Unsupported("GOAL has invalid endDate '$rawEnd'")
        }
        val createdAt = value.optionalLong("createdAt")
            ?: return SyncDecodeResult.Unsupported("GOAL missing createdAt")

        return SyncDecodeResult.Ok(
            GoalDefinitionPayload(
                title = title,
                motivationNote = value.optionalString("motivationNote"),
                category = category,
                operator = operator,
                targetCount = targetCount,
                targetUnit = targetUnit,
                period = period,
                originsCsv = originsCsv,
                slotId = slotId,
                maxDriftMinutes = value.optionalInt("maxDriftMinutes"),
                cutoffMinute = value.optionalInt("cutoffMinute"),
                maxWindowMinutes = value.optionalInt("maxWindowMinutes"),
                keyword = value.optionalString("keyword"),
                itemTypeFilter = itemTypeFilter,
                requireFlag = requireFlag,
                startDate = startDate,
                endDate = endDate,
                createdAt = createdAt
            )
        )
    }

    fun encodeGoalState(goal: GoalEntity, existingValue: JsonObject? = null): JsonObject =
        CanonicalJson.mergePreservingUnknownFields(
            existing = existingValue,
            knownFields = mapOf(
                "status" to JsonPrimitive(goal.status),
                "pinnedToHome" to JsonPrimitive(goal.pinnedToHome)
            ),
            knownKeys = GOAL_STATE_KEYS
        )

    fun decodeGoalState(value: JsonObject): SyncDecodeResult<GoalStatePayload> {
        val statusRaw = value.optionalString("status")
            ?: return SyncDecodeResult.Unsupported("GOAL state missing status")
        val status = syncEnumValueOrNull<GoalStatus>(statusRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown GoalStatus '$statusRaw'")
        val pinnedToHome = value.optionalBoolean("pinnedToHome")
            ?: return SyncDecodeResult.Unsupported("GOAL state missing pinnedToHome")
        return SyncDecodeResult.Ok(GoalStatePayload(status = status, pinnedToHome = pinnedToHome))
    }

    fun toGoalEntity(
        uuid: String,
        definition: GoalDefinitionPayload,
        state: GoalStatePayload,
        updatedAt: Long,
        id: Long = 0L
    ): GoalEntity = GoalEntity(
        id = id,
        uuid = uuid,
        title = definition.title,
        motivationNote = definition.motivationNote,
        category = definition.category.name,
        operator = definition.operator.name,
        targetCount = definition.targetCount,
        targetUnit = definition.targetUnit.name,
        period = definition.period.name,
        originsCsv = definition.originsCsv,
        slotId = definition.slotId?.name,
        maxDriftMinutes = definition.maxDriftMinutes,
        cutoffMinute = definition.cutoffMinute,
        maxWindowMinutes = definition.maxWindowMinutes,
        keyword = definition.keyword,
        itemTypeFilter = definition.itemTypeFilter?.name,
        requireFlag = definition.requireFlag,
        startDate = definition.startDate,
        endDate = definition.endDate,
        status = state.status.name,
        pinnedToHome = state.pinnedToHome,
        createdAt = definition.createdAt,
        updatedAt = updatedAt
    )

    // ---- ITEM_PLATE_OVERRIDE ----

    fun encodeItemPlateOverrideFields(
        override: ItemPlateOverrideEntity,
        existingValue: JsonObject? = null
    ): JsonObject = CanonicalJson.mergePreservingUnknownFields(
        existing = existingValue,
        knownFields = mapOf(
            "descriptionHash" to JsonPrimitive(override.descriptionHash),
            "spansJson" to JsonPrimitive(override.spansJson),
            "source" to JsonPrimitive(override.source)
        ),
        knownKeys = ITEM_PLATE_OVERRIDE_KEYS
    )

    fun decodeItemPlateOverrideFields(value: JsonObject): SyncDecodeResult<ItemPlateOverrideFieldsPayload> {
        val descriptionHash = value.optionalString("descriptionHash")
            ?: return SyncDecodeResult.Unsupported("ITEM_PLATE_OVERRIDE missing descriptionHash")
        val spansJson = value.optionalString("spansJson")
            ?: return SyncDecodeResult.Unsupported("ITEM_PLATE_OVERRIDE missing spansJson")
        val sourceRaw = value.optionalString("source")
            ?: return SyncDecodeResult.Unsupported("ITEM_PLATE_OVERRIDE missing source")
        val source = syncEnumValueOrNull<ParseSource>(sourceRaw)
            ?: return SyncDecodeResult.Unsupported("Unknown ParseSource '$sourceRaw'")
        return SyncDecodeResult.Ok(
            ItemPlateOverrideFieldsPayload(
                descriptionHash = descriptionHash,
                spansJson = spansJson,
                source = source
            )
        )
    }

    // ---- PHRASE_PLATE_OVERRIDE ----

    fun encodePhrasePlateOverrideFields(
        override: PhrasePlateOverrideEntity,
        existingValue: JsonObject? = null
    ): JsonObject = CanonicalJson.mergePreservingUnknownFields(
        existing = existingValue,
        knownFields = mapOf(
            "displayPhrase" to JsonPrimitive(override.displayPhrase),
            "categoriesCsv" to JsonPrimitive(override.categoriesCsv)
        ),
        knownKeys = PHRASE_PLATE_OVERRIDE_KEYS
    )

    fun decodePhrasePlateOverrideFields(value: JsonObject): SyncDecodeResult<PhrasePlateOverrideFieldsPayload> {
        val displayPhrase = value.optionalString("displayPhrase")
            ?: return SyncDecodeResult.Unsupported("PHRASE_PLATE_OVERRIDE missing displayPhrase")
        val categoriesCsv = value.optionalString("categoriesCsv")
            ?: return SyncDecodeResult.Unsupported("PHRASE_PLATE_OVERRIDE missing categoriesCsv")
        for (token in categoriesCsv.split(',')) {
            val trimmed = token.trim()
            if (trimmed.isNotEmpty() && syncEnumValueOrNull<PlateCategory>(trimmed) == null) {
                return SyncDecodeResult.Unsupported("Unknown PlateCategory '$trimmed'")
            }
        }
        return SyncDecodeResult.Ok(
            PhrasePlateOverrideFieldsPayload(
                displayPhrase = displayPhrase,
                categoriesCsv = categoriesCsv
            )
        )
    }
}
