package fyi.morsel.data

import androidx.room.withTransaction
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.EntryDraftDao
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.EntryWithItemsAndPhotos
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.sync.SyncRecordWriter
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface TransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T
}

class RoomTransactionRunner(private val database: MorselDatabase) : TransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T = database.withTransaction(block)
}

class EntryRepository(
    private val entryDao: EntryDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val onFoodItemsChanged: () -> Unit = {},
    private val entryDraftDao: EntryDraftDao? = null,
    private val plannedEntryDao: PlannedEntryDao? = null,
    private val onSlotLoggedToday: (EntrySlot) -> Unit = {},
    private val syncRecordWriter: SyncRecordWriter? = null,
    private val photoBlobIdResolver: (suspend (String) -> String?)? = null
) {
    fun observeEntries(): Flow<List<LogEntry>> = entryDao.observeEntriesWithItemsAndPhotos().map { entries ->
        entries.map { it.toDomain() }
    }

    fun observeEntriesInDateRange(startInclusive: LocalDate, endInclusive: LocalDate): Flow<List<LogEntry>> =
        entryDao.observeEntriesInDateRange(startInclusive.toString(), endInclusive.toString())
            .map { entries -> entries.map { it.toDomain() } }

    fun observeEntry(entryId: Long): Flow<LogEntry?> =
        entryDao.observeEntryWithItemsAndPhotos(entryId).map { it?.toDomain() }

    suspend fun getEntry(entryId: Long): LogEntry? = entryDao.getEntryWithItemsAndPhotos(entryId)?.toDomain()

    fun observeHasAnyEntries(): Flow<Boolean> = entryDao.observeHasAnyEntries()

    suspend fun hasAnyEntries(): Boolean = entryDao.hasAnyEntries()

    suspend fun hasFoodConsumedBetween(startInclusive: Instant, endInclusive: Instant): Boolean =
        entryDao.hasFoodConsumedBetween(startInclusive.toEpochMilli(), endInclusive.toEpochMilli())

    /**
     * Creates an entry with 1..N child items; [discardDraftId] is deleted in the same transaction.
     *
     * Meal slots are unique per local calendar day in [zoneId]:
     * - If a logged entry already exists for `(date, slot)`, the new items merge into it.
     * - If any active `PLANNED` entry exists for `(date, slot)` (other than [excludePlannedEntryId]),
     *   it is resolved as `LOGGED` and linked to the resulting entry, replacing the planned slot.
     */
    suspend fun createEntry(
        slot: EntrySlot? = null,
        consumedAt: Instant? = null,
        location: EntryLocation? = null,
        items: List<NewItemInput>,
        discardDraftId: String? = null,
        uuid: String = UUID.randomUUID().toString(),
        zoneId: ZoneId = clock.zone,
        excludePlannedEntryId: Long? = null
    ): Long {
        require(items.isNotEmpty()) { "An entry must contain at least one item" }
        val validatedEntryUuid = validateUuid(uuid)
        val validatedLocation = location?.let(::validateLocation)
        val validatedItems = items.map { input ->
            ValidatedNewItem(
                uuid = validateUuid(input.uuid ?: UUID.randomUUID().toString()),
                type = input.type,
                preparation = input.preparation,
                description = validateDescription(input.description),
                photoFileNames = validatePhotoFileNames(input.photoFileNames)
            )
        }
        validateNoDuplicatePhotosAcrossItems(validatedItems.map { it.photoFileNames })

        val now = clock.instant()
        val nowMillis = now.toEpochMilli()
        val resolvedConsumedAt = consumedAt ?: now
        val consumedAtMillis = resolvedConsumedAt.toEpochMilli()
        val consumedDate = resolvedConsumedAt.atZone(zoneId).toLocalDate()
        val today = LocalDate.now(clock.withZone(zoneId))
        val hasFood = validatedItems.any { it.type == ItemType.FOOD }

        return transactionRunner.runInTransaction {
            val existingSlotEntry = slot?.let { findEntryForSlotOnDate(it, consumedDate) }
            val (resolvedEntryId, resolvedEntryUuid) = if (existingSlotEntry != null) {
                val existingPhotoLists = existingSlotEntry.items.map { item -> item.photos.mapNotNull { it.fileName } }
                validateNoDuplicatePhotosAcrossItems(existingPhotoLists + validatedItems.map { it.photoFileNames })

                val updatedEntry = existingSlotEntry.entry.copy(
                    locationLabel = validatedLocation?.label ?: existingSlotEntry.entry.locationLabel,
                    locationAddress = validatedLocation?.address ?: existingSlotEntry.entry.locationAddress,
                    locationLatitude = validatedLocation?.latitude ?: existingSlotEntry.entry.locationLatitude,
                    locationLongitude = validatedLocation?.longitude ?: existingSlotEntry.entry.locationLongitude,
                    locationOsmType = validatedLocation?.osmType?.name ?: existingSlotEntry.entry.locationOsmType,
                    locationOsmId = validatedLocation?.osmId ?: existingSlotEntry.entry.locationOsmId,
                    locationSource = validatedLocation?.source?.name ?: existingSlotEntry.entry.locationSource,
                    updatedAt = nowMillis
                )
                entryDao.updateEntry(updatedEntry)
                syncRecordWriter?.captureEntry(updatedEntry)
                val startPosition = (existingSlotEntry.items.maxOfOrNull { it.item.position } ?: -1) + 1
                insertNewItemsLocked(
                    entryId = existingSlotEntry.entry.id,
                    entryUuid = existingSlotEntry.entry.uuid,
                    startPosition = startPosition,
                    validatedItems = validatedItems,
                    nowMillis = nowMillis
                )
                existingSlotEntry.entry.id to existingSlotEntry.entry.uuid
            } else {
                val newEntry = EntryEntity(
                    uuid = validatedEntryUuid,
                    slot = slot?.name,
                    consumedAt = consumedAtMillis,
                    localDate = consumedDate.toString(),
                    locationLabel = validatedLocation?.label,
                    locationAddress = validatedLocation?.address,
                    locationLatitude = validatedLocation?.latitude,
                    locationLongitude = validatedLocation?.longitude,
                    locationOsmType = validatedLocation?.osmType?.name,
                    locationOsmId = validatedLocation?.osmId,
                    locationSource = validatedLocation?.source?.name,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
                val entryId = entryDao.insertEntry(newEntry)
                syncRecordWriter?.captureEntry(newEntry.copy(id = entryId))
                insertNewItemsLocked(
                    entryId = entryId,
                    entryUuid = validatedEntryUuid,
                    startPosition = 0,
                    validatedItems = validatedItems,
                    nowMillis = nowMillis
                )
                entryId to validatedEntryUuid
            }

            if (slot != null) {
                resolveConflictingPlannedEntriesLocked(
                    date = consumedDate,
                    slot = slot,
                    loggedEntryId = resolvedEntryId,
                    loggedEntryUuid = resolvedEntryUuid,
                    loggedItems = items,
                    nowMillis = nowMillis,
                    excludePlannedEntryId = excludePlannedEntryId
                )
            }

            discardDraftId?.let { entryDraftDao?.deleteDraft(it) }
            resolvedEntryId
        }.also {
            if (hasFood) onFoodItemsChanged()
            if (slot != null && consumedDate == today) onSlotLoggedToday(slot)
        }
    }

    suspend fun updateEntry(
        entryId: Long,
        slot: EntrySlot?,
        consumedAt: Instant,
        location: EntryLocation?,
        items: List<UpdateItemInput>,
        discardDraftId: String? = null,
        zoneId: ZoneId = clock.zone
    ): UpdateEntryResult {
        require(items.isNotEmpty()) { "An entry must contain at least one item" }
        val validatedLocation = location?.let(::validateLocation)
        val validatedItems = items.map { input ->
            ValidatedUpdateItem(
                id = input.id,
                uuid = input.uuid?.let(::validateUuid),
                type = input.type,
                preparation = input.preparation,
                description = validateDescription(input.description),
                photoFileNames = validatePhotoFileNames(input.photoFileNames)
            )
        }
        validateNoDuplicatePhotosAcrossItems(validatedItems.map { it.photoFileNames })

        val nowMillis = clock.instant().toEpochMilli()
        val consumedAtMillis = consumedAt.toEpochMilli()
        val today = LocalDate.now(clock.withZone(zoneId))
        var foodAffected = validatedItems.any { it.type == ItemType.FOOD }
        var resolvedTargetDate = consumedAt.atZone(zoneId).toLocalDate()

        return transactionRunner.runInTransaction {
            val existing = entryDao.getEntryWithItemsAndPhotos(entryId)
                ?: throw NoSuchElementException("Entry $entryId not found")
            if (existing.items.any { it.item.type == ItemType.FOOD.name }) {
                foodAffected = true
            }
            val targetLocalDate = if (consumedAtMillis == existing.entry.consumedAt) {
                LocalDate.parse(existing.entry.localDate)
            } else {
                consumedAt.atZone(zoneId).toLocalDate()
            }
            resolvedTargetDate = targetLocalDate

            val existingItemsById = existing.items.associateBy { it.item.id }
            val retainedIds = validatedItems.mapNotNull { it.id }.toSet()
            val allExistingPhotos = existing.items
                .sortedBy { it.item.position }
                .flatMap { itemWithPhotos ->
                    itemWithPhotos.photos.sortedBy { it.position }.mapNotNull { it.fileName }
                }
            val nextPhotoSet = validatedItems.flatMap { it.photoFileNames }.toSet()
            val removedPhotoFileNames = allExistingPhotos.filter { it !in nextPhotoSet }

            val conflictingTarget = slot?.let {
                findEntryForSlotOnDate(it, targetLocalDate, excludeEntryId = entryId)
            }

            val (resolvedEntryId, resolvedEntryUuid) = if (conflictingTarget != null) {
                val targetPhotoLists = conflictingTarget.items.map { item -> item.photos.mapNotNull { it.fileName } }
                validateNoDuplicatePhotosAcrossItems(targetPhotoLists + validatedItems.map { it.photoFileNames })

                // Delete removed child items from the source entry first (cascades their removed photos).
                for (existingItem in existing.items) {
                    if (existingItem.item.id !in retainedIds) {
                        entryDao.deleteItemById(existingItem.item.id)
                        syncRecordWriter?.captureDeleteItem(existingItem.item.uuid)
                    }
                }

                val updatedTarget = conflictingTarget.entry.copy(
                    locationLabel = validatedLocation?.label ?: conflictingTarget.entry.locationLabel,
                    locationAddress = validatedLocation?.address ?: conflictingTarget.entry.locationAddress,
                    locationLatitude = validatedLocation?.latitude ?: conflictingTarget.entry.locationLatitude,
                    locationLongitude = validatedLocation?.longitude ?: conflictingTarget.entry.locationLongitude,
                    locationOsmType = validatedLocation?.osmType?.name ?: conflictingTarget.entry.locationOsmType,
                    locationOsmId = validatedLocation?.osmId ?: conflictingTarget.entry.locationOsmId,
                    locationSource = validatedLocation?.source?.name ?: conflictingTarget.entry.locationSource,
                    updatedAt = nowMillis
                )
                entryDao.updateEntry(updatedTarget)
                syncRecordWriter?.captureEntry(updatedTarget)

                val startPosition = (conflictingTarget.items.maxOfOrNull { it.item.position } ?: -1) + 1
                upsertItemsLocked(
                    targetEntryId = conflictingTarget.entry.id,
                    targetEntryUuid = conflictingTarget.entry.uuid,
                    startPosition = startPosition,
                    validatedItems = validatedItems,
                    existingItemsById = existingItemsById,
                    nowMillis = nowMillis
                )
                // All retained items have been re-parented to conflictingTarget; delete the empty source entry
                // (and any other members of the source entry's old merged slot group).
                entryDao.deleteEntryById(entryId)
                syncRecordWriter?.captureDeleteEntry(existing.entry)
                conflictingTarget.entry.id to conflictingTarget.entry.uuid
            } else {
                val movedDateOrSlot = existing.entry.slot != slot?.name ||
                    existing.entry.localDate != targetLocalDate.toString()
                val clearedLocation = existing.entry.locationLabel != null && validatedLocation == null

                val updatedEntry = existing.entry.copy(
                    slot = slot?.name,
                    consumedAt = consumedAtMillis,
                    localDate = targetLocalDate.toString(),
                    locationLabel = validatedLocation?.label,
                    locationAddress = validatedLocation?.address,
                    locationLatitude = validatedLocation?.latitude,
                    locationLongitude = validatedLocation?.longitude,
                    locationOsmType = validatedLocation?.osmType?.name,
                    locationOsmId = validatedLocation?.osmId,
                    locationSource = validatedLocation?.source?.name,
                    updatedAt = nowMillis
                )
                entryDao.updateEntry(updatedEntry)
                syncRecordWriter?.captureEntry(updatedEntry)

                // Delete removed child items first (cascades their item_photos).
                for (existingItem in existing.items) {
                    if (existingItem.item.id !in retainedIds) {
                        entryDao.deleteItemById(existingItem.item.id)
                        syncRecordWriter?.captureDeleteItem(existingItem.item.uuid)
                    }
                }

                // Shift retained items to negative temporary positions so reordering never violates UNIQUE(entry_id, position).
                existing.items.forEachIndexed { idx, existingItem ->
                    if (existingItem.item.id in retainedIds) {
                        entryDao.updateItem(existingItem.item.copy(position = -(idx + 1)))
                    }
                }

                upsertItemsLocked(
                    targetEntryId = entryId,
                    targetEntryUuid = existing.entry.uuid,
                    startPosition = 0,
                    validatedItems = validatedItems,
                    existingItemsById = existingItemsById,
                    nowMillis = nowMillis
                )

                // Moving a merged entry to another date/slot (or clearing a merged location) absorbs all
                // non-canonical members of the old group into the canonical entry (Section 5.5 step 2).
                if (existing.entry.slot != null && (movedDateOrSlot || clearedLocation)) {
                    syncRecordWriter?.absorbOtherEntryMembers(
                        localDate = existing.entry.localDate,
                        slot = existing.entry.slot,
                        canonicalUuid = existing.entry.uuid
                    )
                }
                entryId to existing.entry.uuid
            }

            if (slot != null) {
                resolveConflictingPlannedEntriesLocked(
                    date = targetLocalDate,
                    slot = slot,
                    loggedEntryId = resolvedEntryId,
                    loggedEntryUuid = resolvedEntryUuid,
                    loggedItems = validatedItems.map { item ->
                        NewItemInput(
                            type = item.type,
                            preparation = item.preparation,
                            description = item.description,
                            photoFileNames = item.photoFileNames
                        )
                    },
                    nowMillis = nowMillis,
                    excludePlannedEntryId = null
                )
            }

            discardDraftId?.let { entryDraftDao?.deleteDraft(it) }
            UpdateEntryResult(removedPhotoFileNames = removedPhotoFileNames)
        }.also {
            if (foodAffected) onFoodItemsChanged()
            if (slot != null && resolvedTargetDate == today) onSlotLoggedToday(slot)
        }
    }

    private suspend fun findEntryForSlotOnDate(
        slot: EntrySlot,
        date: LocalDate,
        excludeEntryId: Long? = null
    ): EntryWithItemsAndPhotos? = entryDao.getEntriesForSlotOnDate(date.toString(), slot.name)
        .firstOrNull { excludeEntryId == null || it.entry.id != excludeEntryId }

    private suspend fun insertNewItemsLocked(
        entryId: Long,
        entryUuid: String,
        startPosition: Int,
        validatedItems: List<ValidatedNewItem>,
        nowMillis: Long
    ) {
        validatedItems.forEachIndexed { index, item ->
            val itemEntity = ItemEntity(
                uuid = item.uuid,
                entryId = entryId,
                position = startPosition + index,
                type = item.type.name,
                origin = item.preparation?.name,
                description = item.description,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
            val itemId = entryDao.insertItem(itemEntity)
            syncRecordWriter?.captureItem(itemEntity.copy(id = itemId), entryUuid = entryUuid)
            if (item.photoFileNames.isNotEmpty()) {
                val photoEntities = item.photoFileNames.mapIndexed { photoIndex, fileName ->
                    val blobId = resolveBlobIdIfSyncEnabled(fileName)
                    ItemPhotoEntity(
                        itemId = itemId,
                        fileName = fileName,
                        blobId = blobId,
                        position = photoIndex,
                        createdAt = nowMillis
                    )
                }
                entryDao.insertPhotos(photoEntities)
                for (photoEntity in photoEntities) {
                    syncRecordWriter?.captureItemPhoto(photoEntity, itemUuid = item.uuid)
                }
            }
        }
    }

    private suspend fun upsertItemsLocked(
        targetEntryId: Long,
        targetEntryUuid: String,
        startPosition: Int,
        validatedItems: List<ValidatedUpdateItem>,
        existingItemsById: Map<Long, fyi.morsel.data.db.ItemWithPhotos>,
        nowMillis: Long
    ) {
        validatedItems.forEachIndexed { index, itemInput ->
            val position = startPosition + index
            val existingItemWithPhotos = itemInput.id?.let { existingItemsById[it] }
            if (existingItemWithPhotos != null) {
                val existingEntity = existingItemWithPhotos.item
                val existingByFileName = existingItemWithPhotos.photos
                    .mapNotNull { photo -> photo.fileName?.let { it to photo } }
                    .toMap()
                val existingOrder = existingItemWithPhotos.photos
                    .sortedBy { it.position }
                    .mapNotNull { it.fileName }
                val contentChanged = existingEntity.type != itemInput.type.name ||
                    existingEntity.origin != itemInput.preparation?.name ||
                    existingEntity.description != itemInput.description ||
                    existingOrder != itemInput.photoFileNames
                val updatedItem = existingEntity.copy(
                    entryId = targetEntryId,
                    position = position,
                    type = itemInput.type.name,
                    origin = itemInput.preparation?.name,
                    description = itemInput.description,
                    updatedAt = if (contentChanged) nowMillis else existingEntity.updatedAt
                )
                entryDao.updateItem(updatedItem)
                syncRecordWriter?.captureItem(updatedItem, entryUuid = targetEntryUuid)
                if (existingOrder != itemInput.photoFileNames) {
                    val nextFileNames = itemInput.photoFileNames.toSet()
                    val removedPhotos = existingItemWithPhotos.photos.filter { photo ->
                        photo.fileName != null && photo.fileName !in nextFileNames
                    }
                    val preservedPending = existingItemWithPhotos.photos
                        .filter { it.fileName == null }
                        .sortedBy { it.position }
                    entryDao.deletePhotosForItem(existingEntity.id)
                    for (removed in removedPhotos) {
                        syncRecordWriter?.captureDeleteItemPhoto(removed.uuid)
                    }
                    val localPhotoEntities = itemInput.photoFileNames.mapIndexed { photoIndex, fileName ->
                        val previous = existingByFileName[fileName]
                        val blobId = previous?.blobId ?: resolveBlobIdIfSyncEnabled(fileName)
                        ItemPhotoEntity(
                            uuid = previous?.uuid ?: UUID.randomUUID().toString(),
                            itemId = existingEntity.id,
                            fileName = fileName,
                            blobId = blobId,
                            position = photoIndex,
                            createdAt = previous?.createdAt ?: nowMillis
                        )
                    }
                    val pendingPhotoEntities = preservedPending.mapIndexed { idx, pending ->
                        pending.copy(id = 0, position = localPhotoEntities.size + idx)
                    }
                    val allPhotoEntities = localPhotoEntities + pendingPhotoEntities
                    if (allPhotoEntities.isNotEmpty()) {
                        entryDao.insertPhotos(allPhotoEntities)
                        for (photoEntity in localPhotoEntities) {
                            syncRecordWriter?.captureItemPhoto(photoEntity, itemUuid = existingEntity.uuid)
                        }
                    }
                }
            } else {
                val newItemUuid = itemInput.uuid ?: UUID.randomUUID().toString()
                val newItemEntity = ItemEntity(
                    uuid = newItemUuid,
                    entryId = targetEntryId,
                    position = position,
                    type = itemInput.type.name,
                    origin = itemInput.preparation?.name,
                    description = itemInput.description,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
                val newItemId = entryDao.insertItem(newItemEntity)
                syncRecordWriter?.captureItem(newItemEntity.copy(id = newItemId), entryUuid = targetEntryUuid)
                if (itemInput.photoFileNames.isNotEmpty()) {
                    val photoEntities = itemInput.photoFileNames.mapIndexed { photoIndex, fileName ->
                        val blobId = resolveBlobIdIfSyncEnabled(fileName)
                        ItemPhotoEntity(
                            itemId = newItemId,
                            fileName = fileName,
                            blobId = blobId,
                            position = photoIndex,
                            createdAt = nowMillis
                        )
                    }
                    entryDao.insertPhotos(photoEntities)
                    for (photoEntity in photoEntities) {
                        syncRecordWriter?.captureItemPhoto(photoEntity, itemUuid = newItemUuid)
                    }
                }
            }
        }
    }

    private suspend fun resolveConflictingPlannedEntriesLocked(
        date: LocalDate,
        slot: EntrySlot,
        loggedEntryId: Long,
        loggedEntryUuid: String,
        loggedItems: List<NewItemInput>,
        nowMillis: Long,
        excludePlannedEntryId: Long?
    ) {
        val dao = plannedEntryDao ?: return
        val activePlans = dao.getPlannedForDateAndSlot(date.toString(), slot.name)
        for (planWithItems in activePlans) {
            if (excludePlannedEntryId != null && planWithItems.plannedEntry.id == excludePlannedEntryId) continue
            val plannedItems = planWithItems.items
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
            val loggedAsPlanned = PlannedEntryScheduleCalculator.matchesPlannedItems(plannedItems, loggedItems)
            val updatedPlan = planWithItems.plannedEntry.copy(
                status = PlannedEntryStatus.LOGGED.name,
                loggedEntryId = loggedEntryId,
                loggedAsPlanned = loggedAsPlanned,
                updatedAt = nowMillis
            )
            dao.updatePlannedEntry(updatedPlan)
            syncRecordWriter?.capturePlannedEntry(
                plan = updatedPlan,
                items = planWithItems.items,
                loggedEntryUuid = loggedEntryUuid
            )
        }
    }

    suspend fun appendItemToEntry(entryId: Long, item: NewItemInput): Long {
        val validatedItem = ValidatedNewItem(
            uuid = validateUuid(item.uuid ?: UUID.randomUUID().toString()),
            type = item.type,
            preparation = item.preparation,
            description = validateDescription(item.description),
            photoFileNames = validatePhotoFileNames(item.photoFileNames)
        )
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = entryDao.getEntryWithItemsAndPhotos(entryId)
                ?: throw NoSuchElementException("Entry $entryId not found")
            val nextPosition = (existing.items.maxOfOrNull { it.item.position } ?: -1) + 1
            entryDao.updateEntry(existing.entry.copy(updatedAt = nowMillis))
            val itemEntity = ItemEntity(
                uuid = validatedItem.uuid,
                entryId = entryId,
                position = nextPosition,
                type = validatedItem.type.name,
                origin = validatedItem.preparation?.name,
                description = validatedItem.description,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
            val itemId = entryDao.insertItem(itemEntity)
            syncRecordWriter?.captureItem(itemEntity.copy(id = itemId), entryUuid = existing.entry.uuid)
            if (validatedItem.photoFileNames.isNotEmpty()) {
                val photoEntities = validatedItem.photoFileNames.mapIndexed { photoIndex, fileName ->
                    val blobId = resolveBlobIdIfSyncEnabled(fileName)
                    ItemPhotoEntity(
                        itemId = itemId,
                        fileName = fileName,
                        blobId = blobId,
                        position = photoIndex,
                        createdAt = nowMillis
                    )
                }
                entryDao.insertPhotos(photoEntities)
                for (photoEntity in photoEntities) {
                    syncRecordWriter?.captureItemPhoto(photoEntity, itemUuid = validatedItem.uuid)
                }
            }
            itemId
        }.also {
            if (validatedItem.type == ItemType.FOOD) onFoodItemsChanged()
        }
    }

    suspend fun deleteEntry(entryId: Long, discardDraftId: String? = null): LogEntry? =
        transactionRunner.runInTransaction {
            discardDraftId?.let { entryDraftDao?.deleteDraft(it) }
            val existing = entryDao.getEntryWithItemsAndPhotos(entryId) ?: return@runInTransaction null
            entryDao.deleteEntryById(entryId)
            syncRecordWriter?.captureDeleteEntry(existing.entry)
            existing.toDomain()
        }.also { deleted ->
            if (deleted?.hasFood == true) onFoodItemsChanged()
        }

    suspend fun restoreEntry(entry: LogEntry): Long {
        require(entry.items.isNotEmpty()) { "An entry must contain at least one item" }
        val validatedEntryUuid = validateUuid(entry.uuid)
        val validatedLocation = entry.location?.let(::validateLocation)
        val sortedItems = entry.items.sortedBy { it.position }
        for (item in sortedItems) {
            validateDescription(item.description)
            validateUuid(item.uuid)
            validatePhotoFileNames(item.photos.sortedBy { it.position }.map { it.fileName })
        }

        return transactionRunner.runInTransaction {
            val entryEntity = EntryEntity(
                id = entry.id,
                uuid = validatedEntryUuid,
                slot = entry.slot?.name,
                consumedAt = entry.consumedAt.toEpochMilli(),
                localDate = entry.localDate.toString(),
                locationLabel = validatedLocation?.label,
                locationAddress = validatedLocation?.address,
                locationLatitude = validatedLocation?.latitude,
                locationLongitude = validatedLocation?.longitude,
                locationOsmType = validatedLocation?.osmType?.name,
                locationOsmId = validatedLocation?.osmId,
                locationSource = validatedLocation?.source?.name,
                createdAt = entry.createdAt.toEpochMilli(),
                updatedAt = entry.updatedAt.toEpochMilli()
            )
            val entryId = entryDao.insertEntry(entryEntity)
            syncRecordWriter?.captureEntry(entryEntity.copy(id = entryId))
            sortedItems.forEachIndexed { position, item ->
                val itemUuid = validateUuid(item.uuid)
                val itemEntity = ItemEntity(
                    id = item.id,
                    uuid = itemUuid,
                    entryId = entryId,
                    position = position,
                    type = item.type.name,
                    origin = item.preparation?.name,
                    description = validateDescription(item.description),
                    createdAt = item.createdAt.toEpochMilli(),
                    updatedAt = item.updatedAt.toEpochMilli()
                )
                val itemId = entryDao.insertItem(itemEntity)
                syncRecordWriter?.captureItem(itemEntity.copy(id = itemId), entryUuid = validatedEntryUuid)
                val sortedPhotos = item.photos.sortedBy { it.position }
                val restoredPhotoEntities = sortedPhotos.mapIndexed { photoIndex, photo ->
                    val blobId = photo.blobId ?: resolveBlobIdIfSyncEnabled(photo.fileName)
                    ItemPhotoEntity(
                        id = photo.id,
                        uuid = validateUuid(photo.uuid),
                        itemId = itemId,
                        fileName = photo.fileName,
                        blobId = blobId,
                        position = photoIndex,
                        createdAt = photo.createdAt.toEpochMilli()
                    )
                }
                val pendingPhotos = syncRecordWriter?.pendingPhotosForRestoredItem(
                    itemUuid = itemUuid,
                    itemId = itemId,
                    existingPhotoUuids = restoredPhotoEntities.mapTo(HashSet()) { it.uuid },
                    startPosition = restoredPhotoEntities.size
                ).orEmpty()
                val allPhotos = restoredPhotoEntities + pendingPhotos
                if (allPhotos.isNotEmpty()) {
                    entryDao.insertPhotos(allPhotos)
                    for (photoEntity in restoredPhotoEntities) {
                        syncRecordWriter?.captureItemPhoto(photoEntity, itemUuid = itemUuid)
                    }
                }
            }
            entryId
        }.also {
            if (entry.hasFood) onFoodItemsChanged()
        }
    }

    private suspend fun resolveBlobIdIfSyncEnabled(fileName: String): String? {
        if (syncRecordWriter?.isEnabled != true) return null
        return photoBlobIdResolver?.invoke(fileName)
    }

    suspend fun deletePendingPhoto(photoUuid: String): Boolean = transactionRunner.runInTransaction {
        val existing = entryDao.getPhotoByUuid(photoUuid) ?: return@runInTransaction false
        entryDao.deletePhotoById(existing.id)
        syncRecordWriter?.captureDeleteItemPhoto(existing.uuid)
        true
    }

    suspend fun getAllReferencedPhotoFileNames(): Set<String> = entryDao.getAllPhotoFileNames().toSet()

    private fun validateDescription(description: String): String {
        val trimmed = description.trim()
        require(trimmed.isNotEmpty()) { "Item description must not be blank" }
        return trimmed
    }

    private fun validatePhotoFileNames(photoFileNames: List<String>): List<String> {
        require(photoFileNames.size <= MAX_PHOTOS_PER_ITEM) {
            "An item can have at most $MAX_PHOTOS_PER_ITEM photos (got ${photoFileNames.size})"
        }
        val seen = HashSet<String>(photoFileNames.size)
        for (fileName in photoFileNames) {
            require(fileName.isNotBlank()) { "Photo file name must not be blank" }
            require(seen.add(fileName)) { "Duplicate photo file name: $fileName" }
        }
        return photoFileNames
    }

    private fun validateNoDuplicatePhotosAcrossItems(photoLists: List<List<String>>) {
        val seen = HashSet<String>()
        for (list in photoLists) {
            for (fileName in list) {
                require(seen.add(fileName)) { "Duplicate photo file name across entry items: $fileName" }
            }
        }
    }

    private fun EntryWithItemsAndPhotos.toDomain(): LogEntry = LogEntry(
        id = entry.id,
        uuid = entry.uuid,
        slot = entry.slot?.let(EntrySlot::valueOf),
        consumedAt = Instant.ofEpochMilli(entry.consumedAt),
        localDate = LocalDate.parse(entry.localDate),
        location = entry.toLocation(),
        createdAt = Instant.ofEpochMilli(entry.createdAt),
        updatedAt = Instant.ofEpochMilli(entry.updatedAt),
        items = items
            .sortedBy { it.item.position }
            .map { itemWithPhotos ->
                val entity = itemWithPhotos.item
                LogItem(
                    id = entity.id,
                    uuid = entity.uuid,
                    entryId = entity.entryId,
                    position = entity.position,
                    type = ItemType.valueOf(entity.type),
                    preparation = entity.origin?.let(Preparation::valueOf),
                    description = entity.description,
                    createdAt = Instant.ofEpochMilli(entity.createdAt),
                    updatedAt = Instant.ofEpochMilli(entity.updatedAt),
                    photos = itemWithPhotos.photos
                        .sortedBy { it.position }
                        .mapNotNull { photo ->
                            val fileName = photo.fileName ?: return@mapNotNull null
                            ItemPhoto(
                                id = photo.id,
                                itemId = photo.itemId,
                                fileName = fileName,
                                position = photo.position,
                                createdAt = Instant.ofEpochMilli(photo.createdAt),
                                uuid = photo.uuid,
                                blobId = photo.blobId
                            )
                        },
                    pendingPhotos = itemWithPhotos.photos
                        .sortedBy { it.position }
                        .mapNotNull { photo ->
                            if (photo.fileName != null) return@mapNotNull null
                            PendingItemPhoto(
                                id = photo.id,
                                itemId = photo.itemId,
                                uuid = photo.uuid,
                                blobId = photo.blobId,
                                position = photo.position,
                                createdAt = Instant.ofEpochMilli(photo.createdAt)
                            )
                        }
                )
            }
    )

    private fun EntryEntity.toLocation(): EntryLocation? = toEntryLocation(
        label = locationLabel,
        address = locationAddress,
        latitude = locationLatitude,
        longitude = locationLongitude,
        osmType = locationOsmType,
        osmId = locationOsmId,
        source = locationSource
    )

    private data class ValidatedNewItem(
        val uuid: String,
        val type: ItemType,
        val preparation: Preparation?,
        val description: String,
        val photoFileNames: List<String>
    )

    private data class ValidatedUpdateItem(
        val id: Long?,
        val uuid: String?,
        val type: ItemType,
        val preparation: Preparation?,
        val description: String,
        val photoFileNames: List<String>
    )

    companion object {
        const val MAX_PHOTOS_PER_ITEM = 5
    }
}
