package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParseSource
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncGoalAndPlanRecordMappersTest {
    private val planUuid = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val item1Uuid = "11111111-2222-4333-8444-555555555551"
    private val item2Uuid = "11111111-2222-4333-8444-555555555552"
    private val goalUuid = "22222222-3333-4444-8555-666666666666"

    @Test
    fun plannedEntry_sortsItemsPreservesUnknownItemFieldsAndCompactsPositions() {
        val plan = PlannedEntryEntity(
            uuid = planUuid,
            plannedDate = "2026-11-28",
            slot = EntrySlot.DINNER.name,
            status = PlannedEntryStatus.PLANNED.name,
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        val items = listOf(
            PlannedEntryItemEntity(
                uuid = item2Uuid,
                plannedEntryId = 0L,
                position = 5,
                type = ItemType.FOOD.name,
                description = "Bread"
            ),
            PlannedEntryItemEntity(
                uuid = item1Uuid,
                plannedEntryId = 0L,
                position = 2,
                type = ItemType.FOOD.name,
                description = "Soup"
            )
        )
        val existing = JsonObject(
            mapOf(
                "items" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "uuid" to JsonPrimitive(item1Uuid),
                                "futureItemProp" to JsonPrimitive("preserved")
                            )
                        )
                    )
                )
            )
        )

        val encoded = SyncGoalAndPlanRecordMappers.encodePlannedEntryContent(plan, items, existingValue = existing)
        val encodedItems = encoded["items"] as JsonArray
        assertEquals(JsonPrimitive("preserved"), (encodedItems[0] as JsonObject)["futureItemProp"])

        val decodedContent =
            (SyncGoalAndPlanRecordMappers.decodePlannedEntryContent(encoded) as SyncDecodeResult.Ok).value
        val decodedStatus = (
            SyncGoalAndPlanRecordMappers.decodePlannedEntryStatus(
                SyncGoalAndPlanRecordMappers.encodePlannedEntryStatus(plan, loggedEntryUuid = null)
            ) as SyncDecodeResult.Ok
            ).value
        val (_, projectedItems) = SyncGoalAndPlanRecordMappers.toPlannedEntryEntities(
            uuid = planUuid,
            content = decodedContent,
            status = decodedStatus,
            loggedEntryId = null,
            updatedAt = 2_000L,
            id = 7L
        )
        assertEquals(listOf("Soup", "Bread"), projectedItems.map { it.description })
        assertEquals(listOf(0, 1), projectedItems.map { it.position })
    }

    @Test
    fun goalDefinition_normalizesLegacyOriginCategoryAndRejectsInvalidOriginsOrEndDate() {
        val legacyGoal = GoalEntity(
            uuid = goalUuid,
            title = "Cook at home",
            category = "ORIGIN",
            operator = GoalOperator.AT_LEAST.name,
            targetCount = 5,
            targetUnit = GoalTargetUnit.ENTRIES.name,
            period = GoalPeriod.WEEKLY.name,
            originsCsv = Preparation.HOMEMADE.name,
            startDate = "2026-11-22",
            status = GoalStatus.ACTIVE.name,
            pinnedToHome = true,
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        val encoded = SyncGoalAndPlanRecordMappers.encodeGoalDefinition(legacyGoal)
        assertEquals(JsonPrimitive(GoalCategory.PREPARATION.name), encoded["category"])

        val legacyWirePayload = JsonObject(encoded + ("category" to JsonPrimitive("ORIGIN")))
        val decoded = (
            SyncGoalAndPlanRecordMappers.decodeGoalDefinition(
                legacyWirePayload
            ) as SyncDecodeResult.Ok
            ).value
        assertEquals(GoalCategory.PREPARATION, decoded.category)

        val invalidOrigins = JsonObject(encoded + ("originsCsv" to JsonPrimitive("HOMEMADE,UNKNOWN_PREP")))
        assertTrue(SyncGoalAndPlanRecordMappers.decodeGoalDefinition(invalidOrigins) is SyncDecodeResult.Unsupported)

        val invalidEndDate = JsonObject(encoded + ("endDate" to JsonPrimitive("not-a-date")))
        assertTrue(SyncGoalAndPlanRecordMappers.decodeGoalDefinition(invalidEndDate) is SyncDecodeResult.Unsupported)
    }

    @Test
    fun plateOverrideMappers_roundTripAndRejectUnknownEnums() {
        val itemOverride = ItemPlateOverrideEntity(
            descriptionHash = "abc123",
            spansJson = "[]",
            source = ParseSource.USER_OVERRIDE.name,
            updatedAt = 1_000L
        )
        val encodedItem = SyncGoalAndPlanRecordMappers.encodeItemPlateOverrideFields(itemOverride)
        val decodedItem =
            (SyncGoalAndPlanRecordMappers.decodeItemPlateOverrideFields(encodedItem) as SyncDecodeResult.Ok).value
        assertEquals(ParseSource.USER_OVERRIDE, decodedItem.source)
        assertTrue(
            SyncGoalAndPlanRecordMappers.decodeItemPlateOverrideFields(
                JsonObject(encodedItem + ("source" to JsonPrimitive("FUTURE_SOURCE")))
            ) is SyncDecodeResult.Unsupported
        )

        val phraseOverride = PhrasePlateOverrideEntity(
            normalizedPhrase = "oats",
            displayPhrase = "Oats",
            categoriesCsv = "WHOLE_GRAINS",
            updatedAt = 1_000L
        )
        val encodedPhrase = SyncGoalAndPlanRecordMappers.encodePhrasePlateOverrideFields(phraseOverride)
        val decodedPhrase =
            (SyncGoalAndPlanRecordMappers.decodePhrasePlateOverrideFields(encodedPhrase) as SyncDecodeResult.Ok).value
        assertEquals("WHOLE_GRAINS", decodedPhrase.categoriesCsv)
        assertTrue(
            SyncGoalAndPlanRecordMappers.decodePhrasePlateOverrideFields(
                JsonObject(encodedPhrase + ("categoriesCsv" to JsonPrimitive("FUTURE_PLATE")))
            ) is SyncDecodeResult.Unsupported
        )
    }
}
