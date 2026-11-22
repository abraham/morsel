package fyi.morsel.data

import androidx.room.withTransaction
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.EntryDraftEntity
import fyi.morsel.data.db.EntryDraftItemEntity
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.EntryWithItemsAndPhotos
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.osm.OsmCoordinate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
    private val externalScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onFoodItemsChanged: () -> Unit = {}
) {
    fun observeEntries(): Flow<List<LogEntry>> = entryDao.observeEntriesWithItemsAndPhotos().map { entries ->
        entries.map { it.toDomain() }
    }

    fun observeEntry(entryId: Long): Flow<LogEntry?> =
        entryDao.observeEntryWithItemsAndPhotos(entryId).map { it?.toDomain() }

    suspend fun getEntry(entryId: Long): LogEntry? = entryDao.getEntryWithItemsAndPhotos(entryId)?.toDomain()

    suspend fun hasFoodConsumedBetween(startInclusive: Instant, endInclusive: Instant): Boolean =
        entryDao.hasFoodConsumedBetween(startInclusive.toEpochMilli(), endInclusive.toEpochMilli())

    /** Creates an entry with 1..N child items; [discardDraftId] is deleted in the same transaction. */
    suspend fun createEntry(
        slot: EntrySlot? = null,
        consumedAt: Instant? = null,
        location: EntryLocation? = null,
        items: List<NewItemInput>,
        discardDraftId: String? = null,
        uuid: String = UUID.randomUUID().toString()
    ): Long {
        require(items.isNotEmpty()) { "An entry must contain at least one item" }
        val validatedEntryUuid = validateUuid(uuid)
        val validatedLocation = location?.let(::validateLocation)
        val validatedItems = items.map { input ->
            ValidatedNewItem(
                uuid = validateUuid(input.uuid ?: UUID.randomUUID().toString()),
                type = input.type,
                origin = input.origin,
                description = validateDescription(input.description),
                photoFileNames = validatePhotoFileNames(input.photoFileNames)
            )
        }
        validateNoDuplicatePhotosAcrossItems(validatedItems.map { it.photoFileNames })

        val now = clock.instant()
        val nowMillis = now.toEpochMilli()
        val consumedAtMillis = (consumedAt ?: now).toEpochMilli()
        val hasFood = validatedItems.any { it.type == ItemType.FOOD }

        return transactionRunner.runInTransaction {
            val entryId = entryDao.insertEntry(
                EntryEntity(
                    uuid = validatedEntryUuid,
                    slot = slot?.name,
                    consumedAt = consumedAtMillis,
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
            )
            validatedItems.forEachIndexed { position, item ->
                val itemId = entryDao.insertItem(
                    ItemEntity(
                        uuid = item.uuid,
                        entryId = entryId,
                        position = position,
                        type = item.type.name,
                        origin = item.origin?.name,
                        description = item.description,
                        createdAt = nowMillis,
                        updatedAt = nowMillis
                    )
                )
                if (item.photoFileNames.isNotEmpty()) {
                    entryDao.insertPhotos(
                        item.photoFileNames.mapIndexed { photoIndex, fileName ->
                            ItemPhotoEntity(
                                itemId = itemId,
                                fileName = fileName,
                                position = photoIndex,
                                createdAt = nowMillis
                            )
                        }
                    )
                }
            }
            discardDraftId?.let { entryDao.deleteDraft(it) }
            entryId
        }.also {
            if (hasFood) onFoodItemsChanged()
        }
    }

    suspend fun updateEntry(
        entryId: Long,
        slot: EntrySlot?,
        consumedAt: Instant,
        location: EntryLocation?,
        items: List<UpdateItemInput>,
        discardDraftId: String? = null
    ): UpdateEntryResult {
        require(items.isNotEmpty()) { "An entry must contain at least one item" }
        val validatedLocation = location?.let(::validateLocation)
        val validatedItems = items.map { input ->
            ValidatedUpdateItem(
                id = input.id,
                uuid = input.uuid?.let(::validateUuid),
                type = input.type,
                origin = input.origin,
                description = validateDescription(input.description),
                photoFileNames = validatePhotoFileNames(input.photoFileNames)
            )
        }
        validateNoDuplicatePhotosAcrossItems(validatedItems.map { it.photoFileNames })

        val nowMillis = clock.instant().toEpochMilli()
        var foodAffected = validatedItems.any { it.type == ItemType.FOOD }

        return transactionRunner.runInTransaction {
            val existing = entryDao.getEntryWithItemsAndPhotos(entryId)
                ?: throw NoSuchElementException("Entry $entryId not found")
            if (existing.items.any { it.item.type == ItemType.FOOD.name }) {
                foodAffected = true
            }

            val existingItemsById = existing.items.associateBy { it.item.id }
            val retainedIds = validatedItems.mapNotNull { it.id }.toSet()
            val allExistingPhotos = existing.items
                .sortedBy { it.item.position }
                .flatMap { itemWithPhotos ->
                    itemWithPhotos.photos.sortedBy { it.position }.map { it.fileName }
                }
            val nextPhotoSet = validatedItems.flatMap { it.photoFileNames }.toSet()
            val removedPhotoFileNames = allExistingPhotos.filter { it !in nextPhotoSet }

            entryDao.updateEntry(
                existing.entry.copy(
                    slot = slot?.name,
                    consumedAt = consumedAt.toEpochMilli(),
                    locationLabel = validatedLocation?.label,
                    locationAddress = validatedLocation?.address,
                    locationLatitude = validatedLocation?.latitude,
                    locationLongitude = validatedLocation?.longitude,
                    locationOsmType = validatedLocation?.osmType?.name,
                    locationOsmId = validatedLocation?.osmId,
                    locationSource = validatedLocation?.source?.name,
                    updatedAt = nowMillis
                )
            )

            // Delete removed child items first (cascades their item_photos).
            for (existingItem in existing.items) {
                if (existingItem.item.id !in retainedIds) {
                    entryDao.deleteItemById(existingItem.item.id)
                }
            }

            // Shift retained items to negative temporary positions so reordering never violates UNIQUE(entry_id, position).
            existing.items.forEachIndexed { idx, existingItem ->
                if (existingItem.item.id in retainedIds) {
                    entryDao.updateItem(existingItem.item.copy(position = -(idx + 1)))
                }
            }

            validatedItems.forEachIndexed { position, itemInput ->
                val existingItemWithPhotos = itemInput.id?.let { existingItemsById[it] }
                if (existingItemWithPhotos != null) {
                    val existingEntity = existingItemWithPhotos.item
                    val existingCreatedAtByFileName =
                        existingItemWithPhotos.photos.associate { it.fileName to it.createdAt }
                    val existingOrder = existingItemWithPhotos.photos.sortedBy { it.position }.map { it.fileName }
                    val contentChanged = existingEntity.type != itemInput.type.name ||
                        existingEntity.origin != itemInput.origin?.name ||
                        existingEntity.description != itemInput.description ||
                        existingOrder != itemInput.photoFileNames
                    entryDao.updateItem(
                        existingEntity.copy(
                            position = position,
                            type = itemInput.type.name,
                            origin = itemInput.origin?.name,
                            description = itemInput.description,
                            updatedAt = if (contentChanged) nowMillis else existingEntity.updatedAt
                        )
                    )
                    if (existingOrder != itemInput.photoFileNames) {
                        entryDao.deletePhotosForItem(existingEntity.id)
                        if (itemInput.photoFileNames.isNotEmpty()) {
                            entryDao.insertPhotos(
                                itemInput.photoFileNames.mapIndexed { photoIndex, fileName ->
                                    ItemPhotoEntity(
                                        itemId = existingEntity.id,
                                        fileName = fileName,
                                        position = photoIndex,
                                        createdAt = existingCreatedAtByFileName[fileName] ?: nowMillis
                                    )
                                }
                            )
                        }
                    }
                } else {
                    val newItemId = entryDao.insertItem(
                        ItemEntity(
                            uuid = itemInput.uuid ?: UUID.randomUUID().toString(),
                            entryId = entryId,
                            position = position,
                            type = itemInput.type.name,
                            origin = itemInput.origin?.name,
                            description = itemInput.description,
                            createdAt = nowMillis,
                            updatedAt = nowMillis
                        )
                    )
                    if (itemInput.photoFileNames.isNotEmpty()) {
                        entryDao.insertPhotos(
                            itemInput.photoFileNames.mapIndexed { photoIndex, fileName ->
                                ItemPhotoEntity(
                                    itemId = newItemId,
                                    fileName = fileName,
                                    position = photoIndex,
                                    createdAt = nowMillis
                                )
                            }
                        )
                    }
                }
            }

            discardDraftId?.let { entryDao.deleteDraft(it) }
            UpdateEntryResult(removedPhotoFileNames = removedPhotoFileNames)
        }.also {
            if (foodAffected) onFoodItemsChanged()
        }
    }

    suspend fun appendItemToEntry(entryId: Long, item: NewItemInput): Long {
        val validatedItem = ValidatedNewItem(
            uuid = validateUuid(item.uuid ?: UUID.randomUUID().toString()),
            type = item.type,
            origin = item.origin,
            description = validateDescription(item.description),
            photoFileNames = validatePhotoFileNames(item.photoFileNames)
        )
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = entryDao.getEntryWithItemsAndPhotos(entryId)
                ?: throw NoSuchElementException("Entry $entryId not found")
            val nextPosition = (existing.items.maxOfOrNull { it.item.position } ?: -1) + 1
            entryDao.updateEntry(existing.entry.copy(updatedAt = nowMillis))
            val itemId = entryDao.insertItem(
                ItemEntity(
                    uuid = validatedItem.uuid,
                    entryId = entryId,
                    position = nextPosition,
                    type = validatedItem.type.name,
                    origin = validatedItem.origin?.name,
                    description = validatedItem.description,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
            )
            if (validatedItem.photoFileNames.isNotEmpty()) {
                entryDao.insertPhotos(
                    validatedItem.photoFileNames.mapIndexed { photoIndex, fileName ->
                        ItemPhotoEntity(
                            itemId = itemId,
                            fileName = fileName,
                            position = photoIndex,
                            createdAt = nowMillis
                        )
                    }
                )
            }
            itemId
        }.also {
            if (validatedItem.type == ItemType.FOOD) onFoodItemsChanged()
        }
    }

    suspend fun deleteEntry(entryId: Long, discardDraftId: String? = null): LogEntry? =
        transactionRunner.runInTransaction {
            discardDraftId?.let { entryDao.deleteDraft(it) }
            val existing = entryDao.getEntryWithItemsAndPhotos(entryId) ?: return@runInTransaction null
            entryDao.deleteEntryById(entryId)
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
            val entryId = entryDao.insertEntry(
                EntryEntity(
                    id = entry.id,
                    uuid = validatedEntryUuid,
                    slot = entry.slot?.name,
                    consumedAt = entry.consumedAt.toEpochMilli(),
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
            )
            sortedItems.forEachIndexed { position, item ->
                val itemId = entryDao.insertItem(
                    ItemEntity(
                        id = item.id,
                        uuid = validateUuid(item.uuid),
                        entryId = entryId,
                        position = position,
                        type = item.type.name,
                        origin = item.origin?.name,
                        description = validateDescription(item.description),
                        createdAt = item.createdAt.toEpochMilli(),
                        updatedAt = item.updatedAt.toEpochMilli()
                    )
                )
                val sortedPhotos = item.photos.sortedBy { it.position }
                if (sortedPhotos.isNotEmpty()) {
                    entryDao.insertPhotos(
                        sortedPhotos.mapIndexed { photoIndex, photo ->
                            ItemPhotoEntity(
                                id = photo.id,
                                itemId = itemId,
                                fileName = photo.fileName,
                                position = photoIndex,
                                createdAt = photo.createdAt.toEpochMilli()
                            )
                        }
                    )
                }
            }
            entryId
        }.also {
            if (entry.hasFood) onFoodItemsChanged()
        }
    }

    suspend fun getAllReferencedPhotoFileNames(): Set<String> = entryDao.getAllPhotoFileNames().toSet()

    suspend fun getRecentLocations(limit: Int = DEFAULT_RECENT_LOCATIONS_LIMIT): List<EntryLocation> {
        require(limit >= 0) { "Recent location limit must be non-negative (got $limit)" }
        if (limit == 0) return emptyList()

        val seenKeys = HashSet<PlaceKey>()
        val results = ArrayList<EntryLocation>(limit)
        for (entity in entryDao.getEntriesWithLocations()) {
            val location = entity.toLocation() ?: continue
            val key = location.placeKey()
            if (seenKeys.add(key)) {
                results.add(location)
                if (results.size >= limit) break
            }
        }
        return results
    }

    fun observeSavedPlaces(): Flow<List<SavedPlace>> =
        entryDao.observeSavedPlaces().map { places -> places.map { it.toDomain() } }

    suspend fun getSavedPlace(placeId: Long): SavedPlace? = entryDao.getSavedPlace(placeId)?.toDomain()

    suspend fun savePlace(
        label: String,
        address: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        osmType: OsmElementType? = null,
        osmId: Long? = null
    ): Long {
        val validated = validatePlaceFields(label, address, latitude, longitude, osmType, osmId)
        val nowMillis = clock.instant().toEpochMilli()
        return entryDao.insertSavedPlace(
            SavedPlaceEntity(
                label = validated.label,
                address = validated.address,
                latitude = validated.latitude,
                longitude = validated.longitude,
                osmType = validated.osmType?.name,
                osmId = validated.osmId,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
        )
    }

    suspend fun updateSavedPlace(
        placeId: Long,
        label: String,
        address: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        osmType: OsmElementType? = null,
        osmId: Long? = null
    ) {
        val validated = validatePlaceFields(label, address, latitude, longitude, osmType, osmId)
        val nowMillis = clock.instant().toEpochMilli()
        transactionRunner.runInTransaction {
            val existing = entryDao.getSavedPlace(placeId)
                ?: throw NoSuchElementException("Saved place $placeId not found")
            entryDao.updateSavedPlace(
                existing.copy(
                    label = validated.label,
                    address = validated.address,
                    latitude = validated.latitude,
                    longitude = validated.longitude,
                    osmType = validated.osmType?.name,
                    osmId = validated.osmId,
                    updatedAt = nowMillis
                )
            )
        }
    }

    suspend fun deleteSavedPlace(placeId: Long): Boolean = entryDao.deleteSavedPlaceById(placeId) > 0

    suspend fun getDraft(draftId: String): EntryDraft? = entryDao.getDraftWithItems(draftId)?.let { draftWithItems ->
        val draft = draftWithItems.draft
        EntryDraft(
            id = draft.id,
            entryId = draft.entryId,
            slot = draft.slot?.let(EntrySlot::valueOf),
            consumedAt = Instant.ofEpochMilli(draft.consumedAt),
            initialConsumedAt = Instant.ofEpochMilli(draft.initialConsumedAt),
            location = draft.toLocation(),
            items = draftWithItems.items
                .sortedBy { it.position }
                .map { item ->
                    EntryDraftItem(
                        itemId = item.itemId,
                        type = ItemType.valueOf(item.type),
                        origin = item.origin?.let(Origin::valueOf),
                        description = item.description,
                        photoFileNames = decodePhotoFileNames(item.photoFileNames)
                    )
                }
        )
    }

    suspend fun saveDraft(draft: EntryDraft) {
        val validatedLocation = draft.location?.let(::validateLocation)
        val nowMillis = clock.millis()
        transactionRunner.runInTransaction {
            entryDao.upsertDraft(
                EntryDraftEntity(
                    id = draft.id,
                    entryId = draft.entryId,
                    slot = draft.slot?.name,
                    consumedAt = draft.consumedAt.toEpochMilli(),
                    initialConsumedAt = draft.initialConsumedAt.toEpochMilli(),
                    locationLabel = validatedLocation?.label,
                    locationAddress = validatedLocation?.address,
                    locationLatitude = validatedLocation?.latitude,
                    locationLongitude = validatedLocation?.longitude,
                    locationOsmType = validatedLocation?.osmType?.name,
                    locationOsmId = validatedLocation?.osmId,
                    locationSource = validatedLocation?.source?.name,
                    updatedAt = nowMillis
                )
            )
            entryDao.deleteDraftItemsForDraft(draft.id)
            if (draft.items.isNotEmpty()) {
                entryDao.insertDraftItems(
                    draft.items.mapIndexed { position, item ->
                        EntryDraftItemEntity(
                            draftId = draft.id,
                            itemId = item.itemId,
                            position = position,
                            type = item.type.name,
                            origin = item.origin?.name,
                            description = item.description,
                            photoFileNames = encodePhotoFileNames(item.photoFileNames)
                        )
                    }
                )
            }
        }
    }

    /**
     * Deletes a draft on [externalScope] so it completes even when the caller's scope (e.g. a cleared
     * `viewModelScope`) is cancelled. [pendingWrites] is cancelled and joined first so an in-flight save
     * can't recreate the draft afterwards.
     */
    fun discardDraft(draftId: String, pendingWrites: Job? = null): Job = externalScope.launch {
        pendingWrites?.cancelAndJoin()
        entryDao.deleteDraft(draftId)
    }

    /** Deletes drafts untouched for [minAge]; recent ones may belong to an editor restored after process death. */
    suspend fun sweepAbandonedDrafts(minAge: Duration = ABANDONED_DRAFT_MIN_AGE): Int =
        entryDao.deleteDraftsUpdatedBefore(clock.millis() - minAge.toMillis())

    private fun validateDescription(description: String): String {
        val trimmed = description.trim()
        require(trimmed.isNotEmpty()) { "Item description must not be blank" }
        return trimmed
    }

    private fun validateUuid(uuid: String): String {
        val trimmed = uuid.trim()
        require(trimmed.isNotEmpty()) { "UUID must not be blank" }
        return UUID.fromString(trimmed).toString()
    }

    private fun validateLocation(location: EntryLocation): EntryLocation {
        val validated = validatePlaceFields(
            label = location.label,
            address = location.address,
            latitude = location.latitude,
            longitude = location.longitude,
            osmType = location.osmType,
            osmId = location.osmId
        )
        return location.copy(
            label = validated.label,
            address = validated.address
        )
    }

    private fun validatePlaceFields(
        label: String,
        address: String?,
        latitude: Double?,
        longitude: Double?,
        osmType: OsmElementType?,
        osmId: Long?
    ): ValidatedPlaceFields {
        val trimmedLabel = label.trim()
        require(trimmedLabel.isNotEmpty()) { "Location label must not be blank" }
        val normalizedAddress = address?.trim()?.takeIf { it.isNotEmpty() }

        require((latitude == null) == (longitude == null)) {
            "Location latitude and longitude must either both be present or both be null"
        }
        if (latitude != null && longitude != null) {
            require(OsmCoordinate.isValidLatitude(latitude)) {
                "Location latitude must be within -90..90 (got $latitude)"
            }
            require(OsmCoordinate.isValidLongitude(longitude)) {
                "Location longitude must be within -180..180 (got $longitude)"
            }
        }

        require((osmType == null) == (osmId == null)) {
            "Location OSM type and OSM id must either both be present or both be null"
        }
        if (osmId != null) {
            require(osmId > 0L) { "Location OSM id must be positive (got $osmId)" }
            require(latitude != null && longitude != null) {
                "Locations with an OSM element must include coordinates"
            }
        }

        return ValidatedPlaceFields(
            label = trimmedLabel,
            address = normalizedAddress,
            latitude = latitude,
            longitude = longitude,
            osmType = osmType,
            osmId = osmId
        )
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
                    origin = entity.origin?.let(Origin::valueOf),
                    description = entity.description,
                    createdAt = Instant.ofEpochMilli(entity.createdAt),
                    updatedAt = Instant.ofEpochMilli(entity.updatedAt),
                    photos = itemWithPhotos.photos
                        .sortedBy { it.position }
                        .map { photo ->
                            ItemPhoto(
                                id = photo.id,
                                itemId = photo.itemId,
                                fileName = photo.fileName,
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

    private fun EntryDraftEntity.toLocation(): EntryLocation? = toEntryLocation(
        label = locationLabel,
        address = locationAddress,
        latitude = locationLatitude,
        longitude = locationLongitude,
        osmType = locationOsmType,
        osmId = locationOsmId,
        source = locationSource
    )

    private fun toEntryLocation(
        label: String?,
        address: String?,
        latitude: Double?,
        longitude: Double?,
        osmType: String?,
        osmId: Long?,
        source: String?
    ): EntryLocation? {
        if (label == null) return null
        return EntryLocation(
            label = label,
            address = address,
            latitude = latitude,
            longitude = longitude,
            osmType = osmType?.let(OsmElementType::valueOf),
            osmId = osmId,
            source = source?.let(LocationSource::valueOf) ?: LocationSource.MANUAL
        )
    }

    private fun SavedPlaceEntity.toDomain(): SavedPlace = SavedPlace(
        id = id,
        label = label,
        address = address,
        latitude = latitude,
        longitude = longitude,
        osmType = osmType?.let(OsmElementType::valueOf),
        osmId = osmId,
        createdAt = Instant.ofEpochMilli(createdAt),
        updatedAt = Instant.ofEpochMilli(updatedAt)
    )

    private data class ValidatedNewItem(
        val uuid: String,
        val type: ItemType,
        val origin: Origin?,
        val description: String,
        val photoFileNames: List<String>
    )

    private data class ValidatedUpdateItem(
        val id: Long?,
        val uuid: String?,
        val type: ItemType,
        val origin: Origin?,
        val description: String,
        val photoFileNames: List<String>
    )

    private data class ValidatedPlaceFields(
        val label: String,
        val address: String?,
        val latitude: Double?,
        val longitude: Double?,
        val osmType: OsmElementType?,
        val osmId: Long?
    )

    companion object {
        const val MAX_PHOTOS_PER_ITEM = 5
        const val DEFAULT_RECENT_LOCATIONS_LIMIT = 10
        val ABANDONED_DRAFT_MIN_AGE: Duration = Duration.ofHours(24)

        private const val PHOTO_NAME_SEPARATOR = ","

        internal fun encodePhotoFileNames(fileNames: List<String>): String =
            fileNames.filter { it.isNotBlank() }.joinToString(PHOTO_NAME_SEPARATOR)

        internal fun decodePhotoFileNames(raw: String): List<String> =
            if (raw.isBlank()) emptyList() else raw.split(PHOTO_NAME_SEPARATOR).filter { it.isNotBlank() }
    }
}
