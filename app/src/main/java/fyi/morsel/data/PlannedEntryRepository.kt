package fyi.morsel.data

import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.PlannedEntryWithItems
import fyi.morsel.data.sync.SyncRecordWriter
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class PlannedEntryRepository(
    private val plannedEntryDao: PlannedEntryDao,
    private val entryRepository: EntryRepository,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val onPlannedSlotLogged: (EntrySlot) -> Unit = {},
    private val syncRecordWriter: SyncRecordWriter? = null
) {
    fun observeAllPlannedEntries(): Flow<List<PlannedEntry>> =
        plannedEntryDao.observeAllPlannedEntries().map { entries ->
            entries.map { it.toDomain() }.sortedWith(CALENDAR_DISPLAY_COMPARATOR)
        }

    suspend fun hasAnyPlannedEntries(): Boolean = plannedEntryDao.hasAnyPlannedEntries()

    /**
     * Observes `PLANNED` entries eligible for Home calendar display: today, future dates, and yesterday catch-up.
     * Unresolved plans older than 1 day remain persisted for Signals but are hidden from historical timeline rows.
     */
    fun observeVisiblePlannedEntries(today: LocalDate): Flow<List<PlannedEntry>> {
        val minDateIso = today.minusDays(YESTERDAY_CATCH_UP_DAYS).toString()
        return plannedEntryDao.observeVisiblePlannedEntries(minDateIso).map { entries ->
            entries.map { it.toDomain() }.sortedWith(CALENDAR_DISPLAY_COMPARATOR)
        }
    }

    /** Observes unresolved `PLANNED` entries from [today] onward in chronological order for shopping lists. */
    fun observeUpcomingPlannedEntries(today: LocalDate): Flow<List<PlannedEntry>> =
        plannedEntryDao.observeVisiblePlannedEntries(today.toString()).map { entries ->
            entries.map { it.toDomain() }.sortedWith(CHRONOLOGICAL_COMPARATOR)
        }

    fun observePlannedEntriesInDateRange(startInclusive: LocalDate, endInclusive: LocalDate): Flow<List<PlannedEntry>> {
        require(!endInclusive.isBefore(startInclusive)) {
            "End date $endInclusive must not precede start date $startInclusive"
        }
        return plannedEntryDao
            .observePlannedEntriesInDateRange(startInclusive.toString(), endInclusive.toString())
            .map { entries -> entries.map { it.toDomain() }.sortedWith(CHRONOLOGICAL_COMPARATOR) }
    }

    fun observePlannedEntry(plannedEntryId: Long): Flow<PlannedEntry?> =
        plannedEntryDao.observePlannedEntry(plannedEntryId).map { it?.toDomain() }

    suspend fun getPlannedEntry(plannedEntryId: Long): PlannedEntry? =
        plannedEntryDao.getPlannedEntry(plannedEntryId)?.toDomain()

    suspend fun getPlannedEntriesByBatch(batchId: String): List<PlannedEntry> =
        plannedEntryDao.getPlannedEntriesByBatchId(batchId).map { it.toDomain() }

    suspend fun getNextPlannedForDateAndSlot(date: LocalDate, slot: EntrySlot): PlannedEntry? = plannedEntryDao
        .getPlannedForDateAndSlot(date.toString(), slot.name)
        .map { it.toDomain() }
        .minWithOrNull(CHRONOLOGICAL_COMPARATOR)

    suspend fun getPlannedEntryByLoggedEntryId(loggedEntryId: Long): PlannedEntry? =
        plannedEntryDao.getPlannedEntryByLoggedEntryId(loggedEntryId)?.toDomain()

    /**
     * Creates one independent [PlannedEntry] (with cloned [items]) per distinct date in [dates], sharing [batchId]
     * for atomic batch Undo.
     */
    suspend fun createPlannedEntries(
        dates: List<LocalDate>,
        slot: EntrySlot,
        plannedTime: LocalTime? = null,
        items: List<PlannedItemInput>,
        batchId: String = UUID.randomUUID().toString()
    ): PlannedBatchResult {
        val distinctDates = dates.distinct().sorted()
        require(distinctDates.isNotEmpty()) { "At least one date must be selected" }
        require(distinctDates.size <= PlannedEntryScheduleCalculator.MAX_BATCH_DATES) {
            "At most ${PlannedEntryScheduleCalculator.MAX_BATCH_DATES} dates can be planned per batch " +
                "(got ${distinctDates.size})"
        }
        val validatedBatchId = validateUuid(batchId)
        val validatedItems = validateItems(items)
        val formattedTime = plannedTime?.let(::formatTime)
        val nowMillis = clock.instant().toEpochMilli()

        val createdIds = transactionRunner.runInTransaction {
            distinctDates.map { date ->
                // Slots are unique per day: overwrite any existing active PLANNED entry for (date, slot)
                // (and when sync is enabled, replace any prior row in the single (plannedDate, slot) sync group).
                val overwritten = plannedEntryDao.getPlannedForDateAndSlot(date.toString(), slot.name)
                if (syncRecordWriter?.isEnabled == true) {
                    plannedEntryDao.deleteAllForDateAndSlot(date.toString(), slot.name)
                } else {
                    plannedEntryDao.deletePlannedForDateAndSlot(date.toString(), slot.name)
                }
                for (old in overwritten) {
                    syncRecordWriter?.captureDeletePlannedEntry(old.plannedEntry)
                }
                val planEntity = PlannedEntryEntity(
                    uuid = UUID.randomUUID().toString(),
                    batchId = validatedBatchId,
                    plannedDate = date.toString(),
                    slot = slot.name,
                    plannedTime = formattedTime,
                    status = PlannedEntryStatus.PLANNED.name,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
                val plannedEntryId = plannedEntryDao.insertPlannedEntry(planEntity)
                val itemEntities = validatedItems.mapIndexed { position, item ->
                    PlannedEntryItemEntity(
                        plannedEntryId = plannedEntryId,
                        position = position,
                        type = item.type.name,
                        description = item.description
                    )
                }
                plannedEntryDao.insertPlannedEntryItems(itemEntities)
                syncRecordWriter?.capturePlannedEntry(
                    plan = planEntity.copy(id = plannedEntryId),
                    items = itemEntities,
                    loggedEntryUuid = null
                )
                plannedEntryId
            }
        }
        return PlannedBatchResult(batchId = validatedBatchId, plannedEntryIds = createdIds)
    }

    suspend fun createPlannedEntries(
        schedule: PlannedScheduleSpec,
        slot: EntrySlot,
        plannedTime: LocalTime? = null,
        items: List<PlannedItemInput>,
        batchId: String = UUID.randomUUID().toString()
    ): PlannedBatchResult = createPlannedEntries(
        dates = PlannedEntryScheduleCalculator.resolveDates(schedule),
        slot = slot,
        plannedTime = plannedTime,
        items = items,
        batchId = batchId
    )

    suspend fun updatePlannedEntry(
        plannedEntryId: Long,
        plannedDate: LocalDate,
        slot: EntrySlot,
        plannedTime: LocalTime?,
        items: List<PlannedItemInput>
    ) {
        val validatedItems = validateItems(items)
        val formattedTime = plannedTime?.let(::formatTime)
        val nowMillis = clock.instant().toEpochMilli()

        transactionRunner.runInTransaction {
            val existing = plannedEntryDao.getPlannedEntry(plannedEntryId)
                ?: throw NoSuchElementException("Planned entry $plannedEntryId not found")
            if (existing.plannedEntry.status == PlannedEntryStatus.PLANNED.name) {
                val overwritten = plannedEntryDao
                    .getPlannedForDateAndSlot(plannedDate.toString(), slot.name)
                    .filter { it.plannedEntry.id != plannedEntryId }
                if (syncRecordWriter?.isEnabled == true) {
                    plannedEntryDao.deleteOtherForDateAndSlot(plannedDate.toString(), slot.name, plannedEntryId)
                } else {
                    plannedEntryDao.deleteOtherPlannedForDateAndSlot(plannedDate.toString(), slot.name, plannedEntryId)
                }
                for (old in overwritten) {
                    syncRecordWriter?.captureDeletePlannedEntry(old.plannedEntry)
                }
            }
            val updatedPlan = existing.plannedEntry.copy(
                plannedDate = plannedDate.toString(),
                slot = slot.name,
                plannedTime = formattedTime,
                updatedAt = nowMillis
            )
            plannedEntryDao.updatePlannedEntry(updatedPlan)
            plannedEntryDao.deleteItemsForPlannedEntry(plannedEntryId)
            val newItems = validatedItems.mapIndexed { position, item ->
                PlannedEntryItemEntity(
                    plannedEntryId = plannedEntryId,
                    position = position,
                    type = item.type.name,
                    description = item.description
                )
            }
            plannedEntryDao.insertPlannedEntryItems(newItems)
            val loggedEntryUuid = updatedPlan.loggedEntryId?.let { entryRepository.getEntry(it)?.uuid }
            syncRecordWriter?.capturePlannedEntry(
                plan = updatedPlan,
                items = newItems,
                loggedEntryUuid = loggedEntryUuid,
                previousPlannedDate = existing.plannedEntry.plannedDate,
                previousSlot = existing.plannedEntry.slot
            )
        }
    }

    /**
     * One-tap check-off: atomically creates a [LogEntry] with all planned items and marks the planned entry
     * [PlannedEntryStatus.LOGGED] with `loggedAsPlanned = true`.
     */
    suspend fun logPlannedEntry(
        plannedEntryId: Long,
        consumedAt: Instant? = null,
        zoneId: ZoneId = clock.zone,
        discardDraftId: String? = null
    ): LogPlannedEntryResult {
        val now = clock.instant()
        val nowMillis = now.toEpochMilli()
        val today = LocalDate.now(clock.withZone(zoneId))
        var slotsToDismiss: Set<EntrySlot> = emptySet()

        return transactionRunner.runInTransaction {
            val existing = plannedEntryDao.getPlannedEntry(plannedEntryId)
                ?: throw NoSuchElementException("Planned entry $plannedEntryId not found")
            val plan = existing.toDomain()
            check(plan.status == PlannedEntryStatus.PLANNED) {
                "Planned entry $plannedEntryId cannot be logged from status ${plan.status}"
            }

            val resolvedConsumedAt = consumedAt ?: if (plan.plannedDate == today) {
                now
            } else {
                plan.plannedDate.atTime(plan.effectiveTime).atZone(zoneId).toInstant()
            }
            val consumedDate = resolvedConsumedAt.atZone(zoneId).toLocalDate()
            if (plan.plannedDate == today || consumedDate == today) {
                slotsToDismiss = setOf(plan.slot)
            }

            val entryId = entryRepository.createEntry(
                slot = plan.slot,
                consumedAt = resolvedConsumedAt,
                items = plan.items.map { item ->
                    NewItemInput(type = item.type, description = item.description)
                },
                discardDraftId = discardDraftId,
                zoneId = zoneId,
                excludePlannedEntryId = plannedEntryId
            )
            val updatedPlan = existing.plannedEntry.copy(
                status = PlannedEntryStatus.LOGGED.name,
                loggedEntryId = entryId,
                loggedAsPlanned = true,
                updatedAt = nowMillis
            )
            plannedEntryDao.updatePlannedEntry(updatedPlan)
            val loggedEntryUuid = entryRepository.getEntry(entryId)?.uuid
            syncRecordWriter?.capturePlannedEntry(
                plan = updatedPlan,
                items = existing.items,
                loggedEntryUuid = loggedEntryUuid
            )
            LogPlannedEntryResult(
                entryId = entryId,
                plannedEntryId = plannedEntryId,
                loggedAsPlanned = true
            )
        }.also {
            slotsToDismiss.forEach(onPlannedSlotLogged)
        }
    }

    /**
     * Saves a prefilled editor session for a planned entry: atomically creates the [LogEntry], discards any
     * [discardDraftId], marks the planned entry [PlannedEntryStatus.LOGGED], and records whether the logged items
     * matched the plan.
     */
    suspend fun logPlannedEntryFromEditor(
        plannedEntryId: Long,
        slot: EntrySlot?,
        consumedAt: Instant,
        location: EntryLocation?,
        items: List<NewItemInput>,
        discardDraftId: String? = null,
        zoneId: ZoneId = clock.zone
    ): LogPlannedEntryResult {
        val nowMillis = clock.instant().toEpochMilli()
        val today = LocalDate.now(clock.withZone(zoneId))
        var slotsToDismiss: Set<EntrySlot> = emptySet()

        return transactionRunner.runInTransaction {
            val existing = plannedEntryDao.getPlannedEntry(plannedEntryId)
                ?: throw NoSuchElementException("Planned entry $plannedEntryId not found")
            val plan = existing.toDomain()
            check(plan.status == PlannedEntryStatus.PLANNED) {
                "Planned entry $plannedEntryId cannot be logged from status ${plan.status}"
            }

            val consumedDate = consumedAt.atZone(zoneId).toLocalDate()
            slotsToDismiss = buildSet {
                if (plan.plannedDate == today) add(plan.slot)
                if (consumedDate == today && slot != null) add(slot)
            }

            val loggedAsPlanned = PlannedEntryScheduleCalculator.matchesPlannedItems(plan.items, items)
            val entryId = entryRepository.createEntry(
                slot = slot,
                consumedAt = consumedAt,
                location = location,
                items = items,
                discardDraftId = discardDraftId,
                zoneId = zoneId,
                excludePlannedEntryId = plannedEntryId
            )
            val updatedPlan = existing.plannedEntry.copy(
                status = PlannedEntryStatus.LOGGED.name,
                loggedEntryId = entryId,
                loggedAsPlanned = loggedAsPlanned,
                updatedAt = nowMillis
            )
            plannedEntryDao.updatePlannedEntry(updatedPlan)
            val loggedEntryUuid = entryRepository.getEntry(entryId)?.uuid
            syncRecordWriter?.capturePlannedEntry(
                plan = updatedPlan,
                items = existing.items,
                loggedEntryUuid = loggedEntryUuid
            )
            LogPlannedEntryResult(
                entryId = entryId,
                plannedEntryId = plannedEntryId,
                loggedAsPlanned = loggedAsPlanned
            )
        }.also {
            slotsToDismiss.forEach(onPlannedSlotLogged)
        }
    }

    /**
     * Atomically undoes logging of [plannedEntryId]: deletes the newly created [LogEntry] (cascading its items and
     * photos) and reverts the planned entry back to [PlannedEntryStatus.PLANNED].
     */
    suspend fun undoLogPlannedEntry(plannedEntryId: Long): LogEntry? {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val existing = plannedEntryDao.getPlannedEntry(plannedEntryId) ?: return@runInTransaction null
            val loggedEntryId = existing.plannedEntry.loggedEntryId ?: return@runInTransaction null
            if (existing.plannedEntry.status != PlannedEntryStatus.LOGGED.name) return@runInTransaction null

            val deletedEntry = entryRepository.deleteEntry(loggedEntryId)
            val updatedPlan = existing.plannedEntry.copy(
                status = PlannedEntryStatus.PLANNED.name,
                loggedEntryId = null,
                loggedAsPlanned = null,
                updatedAt = nowMillis
            )
            plannedEntryDao.updatePlannedEntry(updatedPlan)
            syncRecordWriter?.capturePlannedEntry(
                plan = updatedPlan,
                items = existing.items,
                loggedEntryUuid = null
            )
            deletedEntry
        }
    }

    suspend fun skipPlannedEntry(plannedEntryId: Long): Boolean {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val existing = plannedEntryDao.getPlannedEntry(plannedEntryId) ?: return@runInTransaction false
            if (existing.plannedEntry.status != PlannedEntryStatus.PLANNED.name) return@runInTransaction false
            val updatedPlan = existing.plannedEntry.copy(
                status = PlannedEntryStatus.SKIPPED.name,
                updatedAt = nowMillis
            )
            val updated = plannedEntryDao.updatePlannedEntry(updatedPlan) > 0
            if (updated) {
                syncRecordWriter?.capturePlannedEntry(
                    plan = updatedPlan,
                    items = existing.items,
                    loggedEntryUuid = null
                )
            }
            updated
        }
    }

    suspend fun skipPlannedForDateAndSlot(date: LocalDate, slot: EntrySlot): Int {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val matching = plannedEntryDao.getPlannedForDateAndSlot(date.toString(), slot.name)
            var skippedCount = 0
            for (entryWithItems in matching) {
                if (entryWithItems.plannedEntry.status != PlannedEntryStatus.PLANNED.name) continue
                val updatedPlan = entryWithItems.plannedEntry.copy(
                    status = PlannedEntryStatus.SKIPPED.name,
                    updatedAt = nowMillis
                )
                val updated = plannedEntryDao.updatePlannedEntry(updatedPlan)
                if (updated > 0) {
                    syncRecordWriter?.capturePlannedEntry(
                        plan = updatedPlan,
                        items = entryWithItems.items,
                        loggedEntryUuid = null
                    )
                    skippedCount += 1
                }
            }
            skippedCount
        }
    }

    suspend fun unskipPlannedEntry(plannedEntryId: Long): Boolean {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val existing = plannedEntryDao.getPlannedEntry(plannedEntryId) ?: return@runInTransaction false
            if (existing.plannedEntry.status != PlannedEntryStatus.SKIPPED.name) return@runInTransaction false
            val overwritten = plannedEntryDao
                .getPlannedForDateAndSlot(existing.plannedEntry.plannedDate, existing.plannedEntry.slot)
                .filter { it.plannedEntry.id != plannedEntryId }
            if (syncRecordWriter?.isEnabled == true) {
                plannedEntryDao.deleteOtherForDateAndSlot(
                    existing.plannedEntry.plannedDate,
                    existing.plannedEntry.slot,
                    plannedEntryId
                )
            } else {
                plannedEntryDao.deleteOtherPlannedForDateAndSlot(
                    existing.plannedEntry.plannedDate,
                    existing.plannedEntry.slot,
                    plannedEntryId
                )
            }
            for (old in overwritten) {
                syncRecordWriter?.captureDeletePlannedEntry(old.plannedEntry)
            }
            val updatedPlan = existing.plannedEntry.copy(
                status = PlannedEntryStatus.PLANNED.name,
                updatedAt = nowMillis
            )
            val updated = plannedEntryDao.updatePlannedEntry(updatedPlan) > 0
            if (updated) {
                syncRecordWriter?.capturePlannedEntry(
                    plan = updatedPlan,
                    items = existing.items,
                    loggedEntryUuid = null
                )
            }
            updated
        }
    }

    suspend fun deletePlannedEntry(plannedEntryId: Long): PlannedEntry? = transactionRunner.runInTransaction {
        val existing = plannedEntryDao.getPlannedEntry(plannedEntryId) ?: return@runInTransaction null
        plannedEntryDao.deletePlannedEntryById(plannedEntryId)
        syncRecordWriter?.captureDeletePlannedEntry(existing.plannedEntry)
        existing.toDomain()
    }

    suspend fun restorePlannedEntry(entry: PlannedEntry): Long {
        val validatedUuid = validateUuid(entry.uuid)
        val validatedBatchId = entry.batchId?.let(::validateUuid)
        val sortedItems = entry.items.sortedBy { it.position }
        require(sortedItems.isNotEmpty()) { "A planned entry must contain at least one item" }
        val validatedDescriptions = sortedItems.map { validateDescription(it.description) }
        val formattedTime = entry.plannedTime?.let(::formatTime)

        return transactionRunner.runInTransaction {
            if (entry.status == PlannedEntryStatus.PLANNED) {
                val overwritten = plannedEntryDao.getPlannedForDateAndSlot(
                    entry.plannedDate.toString(),
                    entry.slot.name
                )
                if (syncRecordWriter?.isEnabled == true) {
                    plannedEntryDao.deleteAllForDateAndSlot(entry.plannedDate.toString(), entry.slot.name)
                } else {
                    plannedEntryDao.deletePlannedForDateAndSlot(entry.plannedDate.toString(), entry.slot.name)
                }
                for (old in overwritten) {
                    syncRecordWriter?.captureDeletePlannedEntry(old.plannedEntry)
                }
            }
            val planEntity = PlannedEntryEntity(
                id = entry.id,
                uuid = validatedUuid,
                batchId = validatedBatchId,
                plannedDate = entry.plannedDate.toString(),
                slot = entry.slot.name,
                plannedTime = formattedTime,
                status = entry.status.name,
                loggedEntryId = entry.loggedEntryId,
                loggedAsPlanned = entry.loggedAsPlanned,
                createdAt = entry.createdAt.toEpochMilli(),
                updatedAt = entry.updatedAt.toEpochMilli()
            )
            val plannedEntryId = plannedEntryDao.insertPlannedEntry(planEntity)
            val itemEntities = sortedItems.mapIndexed { position, item ->
                PlannedEntryItemEntity(
                    id = item.id,
                    uuid = validateUuid(item.uuid),
                    plannedEntryId = plannedEntryId,
                    position = position,
                    type = item.type.name,
                    description = validatedDescriptions[position]
                )
            }
            plannedEntryDao.insertPlannedEntryItems(itemEntities)
            val loggedEntryUuid = entry.loggedEntryId?.let { entryRepository.getEntry(it)?.uuid }
            syncRecordWriter?.capturePlannedEntry(
                plan = planEntity.copy(id = plannedEntryId),
                items = itemEntities,
                loggedEntryUuid = loggedEntryUuid
            )
            plannedEntryId
        }
    }

    suspend fun deleteBatch(batchId: String): Int = transactionRunner.runInTransaction {
        val existing = plannedEntryDao.getPlannedEntriesByBatchId(batchId)
        val deletedCount = plannedEntryDao.deletePlannedEntriesByBatchId(batchId)
        for (plan in existing) {
            syncRecordWriter?.captureDeletePlannedEntry(plan.plannedEntry)
        }
        deletedCount
    }

    /**
     * Atomically replaces all active `PLANNED` entries inside `startDate..endDate` (inclusive, at
     * most 7 days) with [entries], preserving any historical `LOGGED` or `SKIPPED` entries in that
     * range and returning a snapshot of replaced plans for atomic Undo.
     */
    suspend fun replaceWeekPlan(
        startDate: LocalDate,
        endDate: LocalDate,
        entries: List<WeekSlotDraft>,
        batchId: String = UUID.randomUUID().toString()
    ): WeekPlanSaveResult {
        require(!endDate.isBefore(startDate)) {
            "End date $endDate must not precede start date $startDate"
        }
        val daySpan = ChronoUnit.DAYS.between(startDate, endDate) + 1
        require(daySpan <= WeekPlanDraft.DAYS_IN_WEEK) {
            "Week plan range must span at most ${WeekPlanDraft.DAYS_IN_WEEK} days (got $daySpan)"
        }
        val validatedBatchId = validateUuid(batchId)
        val nonEmpty = entries.filter { !it.isEmpty }
        val seenKeys = HashSet<Pair<LocalDate, EntrySlot>>(nonEmpty.size)
        val validatedEntries = nonEmpty.map { draft ->
            require(!draft.date.isBefore(startDate) && !draft.date.isAfter(endDate)) {
                "Entry date ${draft.date} is outside [$startDate..$endDate]"
            }
            require(seenKeys.add(draft.date to draft.slot)) {
                "Duplicate slot ${draft.slot} on ${draft.date} in week plan"
            }
            Triple(
                draft,
                validateItems(draft.items),
                draft.plannedTime?.let(::formatTime)
            )
        }

        val nowMillis = clock.instant().toEpochMilli()
        val startIso = startDate.toString()
        val endIso = endDate.toString()

        return transactionRunner.runInTransaction {
            val previousPlanEntities = plannedEntryDao
                .getPlannedEntriesInDateRange(startIso, endIso)
                .filter { it.plannedEntry.status == PlannedEntryStatus.PLANNED.name }
            val previousPlans = previousPlanEntities.map { it.toDomain() }

            val removedCount = plannedEntryDao.deletePlannedInDateRange(startIso, endIso)
            for (old in previousPlanEntities) {
                syncRecordWriter?.captureDeletePlannedEntry(old.plannedEntry)
            }

            for ((draft, validatedItems, formattedTime) in validatedEntries) {
                val planEntity = PlannedEntryEntity(
                    uuid = UUID.randomUUID().toString(),
                    batchId = validatedBatchId,
                    plannedDate = draft.date.toString(),
                    slot = draft.slot.name,
                    plannedTime = formattedTime,
                    status = PlannedEntryStatus.PLANNED.name,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
                val plannedEntryId = plannedEntryDao.insertPlannedEntry(planEntity)
                val itemEntities = validatedItems.mapIndexed { position, item ->
                    PlannedEntryItemEntity(
                        plannedEntryId = plannedEntryId,
                        position = position,
                        type = item.type.name,
                        description = item.description
                    )
                }
                plannedEntryDao.insertPlannedEntryItems(itemEntities)
                syncRecordWriter?.capturePlannedEntry(
                    plan = planEntity.copy(id = plannedEntryId),
                    items = itemEntities,
                    loggedEntryUuid = null
                )
            }

            WeekPlanSaveResult(
                batchId = validatedBatchId,
                savedCount = validatedEntries.size,
                removedCount = removedCount,
                previousPlans = previousPlans
            )
        }
    }

    /** Atomically undoes [replaceWeekPlan]: removes [batchId] and restores [previousPlans]. */
    suspend fun undoReplaceWeekPlan(batchId: String, previousPlans: List<PlannedEntry>) {
        val validatedBatchId = validateUuid(batchId)
        val validatedRestores = previousPlans.map { entry ->
            val validatedUuid = validateUuid(entry.uuid)
            val validatedEntryBatchId = entry.batchId?.let(::validateUuid)
            val sortedItems = entry.items.sortedBy { it.position }
            require(sortedItems.isNotEmpty()) { "A planned entry must contain at least one item" }
            val validatedDescriptions = sortedItems.map { validateDescription(it.description) }
            val formattedTime = entry.plannedTime?.let(::formatTime)
            RestorePlanPayload(
                entry = entry,
                uuid = validatedUuid,
                batchId = validatedEntryBatchId,
                formattedTime = formattedTime,
                sortedItems = sortedItems,
                validatedDescriptions = validatedDescriptions
            )
        }

        transactionRunner.runInTransaction {
            val batchPlans = plannedEntryDao.getPlannedEntriesByBatchId(validatedBatchId)
            plannedEntryDao.deletePlannedEntriesByBatchId(validatedBatchId)
            for (batchPlan in batchPlans) {
                syncRecordWriter?.captureDeletePlannedEntry(batchPlan.plannedEntry)
            }
            for (payload in validatedRestores) {
                val entry = payload.entry
                if (entry.status == PlannedEntryStatus.PLANNED) {
                    val overwritten = plannedEntryDao.getPlannedForDateAndSlot(
                        entry.plannedDate.toString(),
                        entry.slot.name
                    )
                    plannedEntryDao.deletePlannedForDateAndSlot(entry.plannedDate.toString(), entry.slot.name)
                    for (old in overwritten) {
                        syncRecordWriter?.captureDeletePlannedEntry(old.plannedEntry)
                    }
                }
                val planEntity = PlannedEntryEntity(
                    id = entry.id,
                    uuid = payload.uuid,
                    batchId = payload.batchId,
                    plannedDate = entry.plannedDate.toString(),
                    slot = entry.slot.name,
                    plannedTime = payload.formattedTime,
                    status = entry.status.name,
                    loggedEntryId = entry.loggedEntryId,
                    loggedAsPlanned = entry.loggedAsPlanned,
                    createdAt = entry.createdAt.toEpochMilli(),
                    updatedAt = entry.updatedAt.toEpochMilli()
                )
                val restoredId = plannedEntryDao.insertPlannedEntry(planEntity)
                val itemEntities = payload.sortedItems.mapIndexed { position, item ->
                    PlannedEntryItemEntity(
                        id = item.id,
                        uuid = validateUuid(item.uuid),
                        plannedEntryId = restoredId,
                        position = position,
                        type = item.type.name,
                        description = payload.validatedDescriptions[position]
                    )
                }
                plannedEntryDao.insertPlannedEntryItems(itemEntities)
                val loggedEntryUuid = entry.loggedEntryId?.let { entryRepository.getEntry(it)?.uuid }
                syncRecordWriter?.capturePlannedEntry(
                    plan = planEntity.copy(id = restoredId),
                    items = itemEntities,
                    loggedEntryUuid = loggedEntryUuid
                )
            }
        }
    }

    private data class RestorePlanPayload(
        val entry: PlannedEntry,
        val uuid: String,
        val batchId: String?,
        val formattedTime: String?,
        val sortedItems: List<PlannedEntryItem>,
        val validatedDescriptions: List<String>
    )

    /**
     * Returns up to [limit] distinct most-recent item descriptions across logged `items` and `planned_entry_items`,
     * deduplicated case-insensitively while preserving the most recent casing and inferring an [EntrySlot] from
     * historical time when the parent entry had no explicit slot.
     */
    suspend fun getRecentMealSuggestions(
        limit: Int = DEFAULT_RECENT_MEALS_LIMIT,
        zoneId: ZoneId = clock.zone
    ): List<RecentMealSuggestion> {
        require(limit >= 0) { "Recent meal limit must be non-negative (got $limit)" }
        if (limit == 0) return emptyList()

        val seenDescriptions = HashSet<String>()
        val results = ArrayList<RecentMealSuggestion>(limit)
        for (row in plannedEntryDao.getRecentItemCandidates()) {
            val trimmed = row.description.trim()
            if (trimmed.isEmpty()) continue
            val dedupKey = trimmed.lowercase(Locale.ROOT)
            if (seenDescriptions.add(dedupKey)) {
                val explicitSlot = row.slot?.let(EntrySlot::valueOf)
                val inferredSlot = explicitSlot ?: inferSlotFromTimestamp(row.timestampMillis, zoneId)
                results.add(
                    RecentMealSuggestion(
                        description = trimmed,
                        type = ItemType.valueOf(row.type),
                        inferredSlot = inferredSlot
                    )
                )
                if (results.size >= limit) break
            }
        }
        return results
    }

    private fun validateItems(items: List<PlannedItemInput>): List<PlannedItemInput> {
        require(items.isNotEmpty()) { "A planned entry must contain at least one item" }
        return items.map { input ->
            input.copy(description = validateDescription(input.description))
        }
    }

    private fun validateDescription(description: String): String {
        val trimmed = description.trim()
        require(trimmed.isNotEmpty()) { "Planned item description must not be blank" }
        require(trimmed.length <= MAX_DESCRIPTION_LENGTH) {
            "Planned item description must be at most $MAX_DESCRIPTION_LENGTH characters (got ${trimmed.length})"
        }
        return trimmed
    }

    private fun formatTime(time: LocalTime): String = time.truncatedTo(ChronoUnit.MINUTES).toString()

    private fun inferSlotFromTimestamp(timestampMillis: Long, zoneId: ZoneId): EntrySlot {
        val localTime = Instant.ofEpochMilli(timestampMillis).atZone(zoneId).toLocalTime()
        if (localTime.isBefore(LOGICAL_DAY_START)) return EntrySlot.DINNER
        val minutesOfDay = localTime.hour * MINUTES_PER_HOUR + localTime.minute
        return EntrySlot.entries.minBy { slot ->
            val slotMinutes = slot.defaultHour * MINUTES_PER_HOUR + slot.defaultMinute
            abs(minutesOfDay - slotMinutes)
        }
    }

    private fun PlannedEntryWithItems.toDomain(): PlannedEntry = PlannedEntry(
        id = plannedEntry.id,
        uuid = plannedEntry.uuid,
        batchId = plannedEntry.batchId,
        plannedDate = LocalDate.parse(plannedEntry.plannedDate),
        slot = EntrySlot.valueOf(plannedEntry.slot),
        plannedTime = plannedEntry.plannedTime?.let(LocalTime::parse),
        status = PlannedEntryStatus.valueOf(plannedEntry.status),
        loggedEntryId = plannedEntry.loggedEntryId,
        loggedAsPlanned = plannedEntry.loggedAsPlanned,
        createdAt = Instant.ofEpochMilli(plannedEntry.createdAt),
        updatedAt = Instant.ofEpochMilli(plannedEntry.updatedAt),
        items = items
            .sortedBy { it.position }
            .map { item ->
                PlannedEntryItem(
                    id = item.id,
                    plannedEntryId = item.plannedEntryId,
                    position = item.position,
                    type = ItemType.valueOf(item.type),
                    description = item.description,
                    uuid = item.uuid
                )
            }
    )

    companion object {
        const val MAX_DESCRIPTION_LENGTH = 500
        const val DEFAULT_RECENT_MEALS_LIMIT = 12
        const val YESTERDAY_CATCH_UP_DAYS = 1L
        private const val MINUTES_PER_HOUR = 60
        private val LOGICAL_DAY_START: LocalTime = LocalTime.of(4, 0)

        // Newest dates first (future days above today), chronological order within each day.
        private val CALENDAR_DISPLAY_COMPARATOR: Comparator<PlannedEntry> =
            compareByDescending<PlannedEntry> { it.plannedDate }
                .thenBy { it.effectiveTime }
                .thenBy { it.slot.ordinal }
                .thenBy { it.createdAt }
                .thenBy { it.id }

        private val CHRONOLOGICAL_COMPARATOR: Comparator<PlannedEntry> =
            compareBy<PlannedEntry> { it.plannedDate }
                .thenBy { it.effectiveTime }
                .thenBy { it.slot.ordinal }
                .thenBy { it.createdAt }
                .thenBy { it.id }
    }
}
