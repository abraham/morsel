package fyi.morsel.data.sync

/**
 * Deterministic `parent_key` and `group_key` derivation for `sync_records` indexing (Section 7.1).
 */
object SyncRecordIndexKeys {
    fun entryParentKey(entryUuid: String): String = "ENTRY:$entryUuid"

    fun itemParentKey(itemUuid: String): String = "ITEM:$itemUuid"

    fun entryGroupKey(localDate: String, slot: String): String = "ENTRY:$localDate|$slot"

    fun plannedEntryGroupKey(plannedDate: String, slot: String): String = "PLANNED_ENTRY:$plannedDate|$slot"

    fun parentKeyFor(record: SyncRecord): String? = when (record.knownEntityType) {
        SyncEntityType.ITEM -> {
            val fields = record.groups[SyncGroupNames.FIELDS]?.value ?: return null
            val entryUuid = fields.optionalString("entryUuid") ?: return null
            entryParentKey(entryUuid)
        }

        SyncEntityType.ITEM_PHOTO -> {
            val fields = record.groups[SyncGroupNames.FIELDS]?.value ?: return null
            val itemUuid = fields.optionalString("itemUuid") ?: return null
            itemParentKey(itemUuid)
        }

        SyncEntityType.PLANNED_ENTRY -> {
            val status = record.groups[SyncGroupNames.STATUS]?.value ?: return null
            val loggedEntryUuid = status.optionalString("loggedEntryUuid") ?: return null
            entryParentKey(loggedEntryUuid)
        }

        SyncEntityType.ITEM_PLATE_OVERRIDE -> record.entityKey

        SyncEntityType.ENTRY,
        SyncEntityType.SAVED_PLACE,
        SyncEntityType.SAVED_MEAL,
        SyncEntityType.GOAL,
        SyncEntityType.PHRASE_PLATE_OVERRIDE,
        null -> null
    }

    fun groupKeyFor(record: SyncRecord): String? = when (record.knownEntityType) {
        SyncEntityType.ENTRY -> {
            val header = record.groups[SyncGroupNames.HEADER]?.value ?: return null
            val localDate = header.optionalString("localDate") ?: return null
            val slot = header.optionalString("slot") ?: return null
            entryGroupKey(localDate, slot)
        }

        SyncEntityType.PLANNED_ENTRY -> {
            val content = record.groups[SyncGroupNames.CONTENT]?.value ?: return null
            val plannedDate = content.optionalString("plannedDate") ?: return null
            val slot = content.optionalString("slot") ?: return null
            plannedEntryGroupKey(plannedDate, slot)
        }

        else -> null
    }
}
