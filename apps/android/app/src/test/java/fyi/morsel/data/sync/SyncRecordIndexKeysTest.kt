package fyi.morsel.data.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncRecordIndexKeysTest {
    private val entryUuid = "550e8400-e29b-41d4-a716-446655440000"
    private val itemUuid = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"
    private val photoUuid = "f47ac10b-58cc-4372-a567-0e02b2c3d479"
    private val planUuid = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val hlc = "000001a2191e561e.00000000.9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"

    @Test
    fun parentKeyFor_derivesParentKeysForChildEntitiesAndNullForRoots() {
        val itemRecord = SyncRecord(
            entityType = SyncEntityType.ITEM.name,
            entityKey = itemUuid,
            groups = mapOf(
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("entryUuid" to JsonPrimitive(entryUuid)))
                )
            )
        )
        assertEquals("ENTRY:$entryUuid", SyncRecordIndexKeys.parentKeyFor(itemRecord))

        val photoRecord = SyncRecord(
            entityType = SyncEntityType.ITEM_PHOTO.name,
            entityKey = photoUuid,
            groups = mapOf(
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("itemUuid" to JsonPrimitive(itemUuid)))
                )
            )
        )
        assertEquals("ITEM:$itemUuid", SyncRecordIndexKeys.parentKeyFor(photoRecord))

        val loggedPlanRecord = SyncRecord(
            entityType = SyncEntityType.PLANNED_ENTRY.name,
            entityKey = planUuid,
            groups = mapOf(
                SyncGroupNames.STATUS to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("loggedEntryUuid" to JsonPrimitive(entryUuid)))
                )
            )
        )
        assertEquals("ENTRY:$entryUuid", SyncRecordIndexKeys.parentKeyFor(loggedPlanRecord))

        val unloggedPlanRecord = SyncRecord(
            entityType = SyncEntityType.PLANNED_ENTRY.name,
            entityKey = planUuid,
            groups = mapOf(
                SyncGroupNames.STATUS to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("status" to JsonPrimitive("PLANNED")))
                )
            )
        )
        assertNull(SyncRecordIndexKeys.parentKeyFor(unloggedPlanRecord))

        val lifecycleGroup = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false))
        )
        val overrideKey = SyncOverrideKey.loggedItem(itemUuid).encode()
        val overrideRecord = SyncRecord(
            entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
            entityKey = overrideKey,
            groups = lifecycleGroup
        )
        assertEquals(overrideKey, SyncRecordIndexKeys.parentKeyFor(overrideRecord))

        val unknownRecord = SyncRecord(entityType = "FUTURE_ENTITY", entityKey = entryUuid, groups = lifecycleGroup)
        assertNull(SyncRecordIndexKeys.parentKeyFor(unknownRecord))
    }

    @Test
    fun groupKeyFor_derivesGroupKeysForSlottedEntriesAndPlansOnly() {
        val slottedEntry = SyncRecord(
            entityType = SyncEntityType.ENTRY.name,
            entityKey = entryUuid,
            groups = mapOf(
                SyncGroupNames.HEADER to SyncGroupRegister(
                    hlc,
                    JsonObject(
                        mapOf(
                            "localDate" to JsonPrimitive("2026-11-28"),
                            "slot" to JsonPrimitive("LUNCH")
                        )
                    )
                )
            )
        )
        assertEquals("ENTRY:2026-11-28|LUNCH", SyncRecordIndexKeys.groupKeyFor(slottedEntry))

        val slotlessEntry = SyncRecord(
            entityType = SyncEntityType.ENTRY.name,
            entityKey = entryUuid,
            groups = mapOf(
                SyncGroupNames.HEADER to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("localDate" to JsonPrimitive("2026-11-28")))
                )
            )
        )
        assertNull(SyncRecordIndexKeys.groupKeyFor(slotlessEntry))

        val plan = SyncRecord(
            entityType = SyncEntityType.PLANNED_ENTRY.name,
            entityKey = planUuid,
            groups = mapOf(
                SyncGroupNames.CONTENT to SyncGroupRegister(
                    hlc,
                    JsonObject(
                        mapOf(
                            "plannedDate" to JsonPrimitive("2026-11-29"),
                            "slot" to JsonPrimitive("DINNER")
                        )
                    )
                )
            )
        )
        assertEquals("PLANNED_ENTRY:2026-11-29|DINNER", SyncRecordIndexKeys.groupKeyFor(plan))
    }

    @Test
    fun syncOverrideKey_roundTripsValidKeysAndRejectsMalformedKeys() {
        val logged = SyncOverrideKey.loggedItem(itemUuid)
        assertEquals(logged, SyncOverrideKey.parse(logged.encode()))

        val planned = SyncOverrideKey.plannedItem(planUuid)
        assertEquals(planned, SyncOverrideKey.parse(planned.encode()))

        assertNull(SyncOverrideKey.parse("UNKNOWN:$itemUuid"))
        assertNull(SyncOverrideKey.parse("LOGGED_ITEM:not-a-uuid"))
    }
}
