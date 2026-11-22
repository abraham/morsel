package fyi.morsel.data

import androidx.room.withTransaction
import fyi.morsel.data.db.ItemDao
import fyi.morsel.data.db.ItemDraftEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemWithPhotos
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.db.SavedPlaceEntity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong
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

class ItemRepository(
    private val itemDao: ItemDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val externalScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    fun observeItems(): Flow<List<LogItem>> = itemDao.observeItemsWithPhotos().map { items ->
        items.map { it.toDomain() }
    }

    fun observeItems(type: ItemType): Flow<List<LogItem>> =
        itemDao.observeItemsWithPhotosByType(type.name).map { items -> items.map { it.toDomain() } }

    fun observeItem(itemId: Long): Flow<LogItem?> = itemDao.observeItemWithPhotos(itemId).map { it?.toDomain() }

    suspend fun getItem(itemId: Long): LogItem? = itemDao.getItemWithPhotos(itemId)?.toDomain()

    /** Creates an item; [discardDraftId] is deleted in the same transaction so a saved draft can't linger. */
    suspend fun createItem(
        type: ItemType = ItemType.FOOD,
        description: String,
        consumedAt: Instant? = null,
        location: ItemLocation? = null,
        photoFileNames: List<String> = emptyList(),
        discardDraftId: String? = null,
        uuid: String = UUID.randomUUID().toString()
    ): Long {
        val trimmedDescription = validateDescription(description)
        val validatedUuid = validateUuid(uuid)
        val validatedLocation = location?.let(::validateLocation)
        val validatedPhotos = validatePhotoFileNames(photoFileNames)
        val now = clock.instant()
        val nowMillis = now.toEpochMilli()
        val consumedAtMillis = (consumedAt ?: now).toEpochMilli()

        return transactionRunner.runInTransaction {
            val itemId = itemDao.insertItem(
                ItemEntity(
                    uuid = validatedUuid,
                    type = type.name,
                    description = trimmedDescription,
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
            if (validatedPhotos.isNotEmpty()) {
                itemDao.insertPhotos(
                    validatedPhotos.mapIndexed { index, fileName ->
                        ItemPhotoEntity(
                            itemId = itemId,
                            fileName = fileName,
                            position = index,
                            createdAt = nowMillis
                        )
                    }
                )
            }
            discardDraftId?.let { itemDao.deleteDraft(it) }
            itemId
        }
    }

    suspend fun updateItem(
        itemId: Long,
        type: ItemType,
        description: String,
        consumedAt: Instant,
        location: ItemLocation? = null,
        photoFileNames: List<String>,
        discardDraftId: String? = null
    ): UpdateItemResult {
        val trimmedDescription = validateDescription(description)
        val validatedLocation = location?.let(::validateLocation)
        val validatedPhotos = validatePhotoFileNames(photoFileNames)
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = itemDao.getItemWithPhotos(itemId)
                ?: throw NoSuchElementException("Item $itemId not found")

            val existingCreatedAtByFileName = existing.photos.associate { it.fileName to it.createdAt }
            val nextFileNameSet = validatedPhotos.toSet()
            val removedFileNames = existing.photos
                .sortedBy { it.position }
                .map { it.fileName }
                .filter { it !in nextFileNameSet }

            itemDao.updateItem(
                existing.item.copy(
                    type = type.name,
                    description = trimmedDescription,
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

            // Most edits only change text, time, or metadata; leave photo rows alone unless the ordered list changed.
            val existingOrder = existing.photos.sortedBy { it.position }.map { it.fileName }
            if (existingOrder != validatedPhotos) {
                itemDao.deletePhotosForItem(itemId)
                if (validatedPhotos.isNotEmpty()) {
                    itemDao.insertPhotos(
                        validatedPhotos.mapIndexed { index, fileName ->
                            ItemPhotoEntity(
                                itemId = itemId,
                                fileName = fileName,
                                position = index,
                                createdAt = existingCreatedAtByFileName[fileName] ?: nowMillis
                            )
                        }
                    )
                }
            }

            discardDraftId?.let { itemDao.deleteDraft(it) }
            UpdateItemResult(removedPhotoFileNames = removedFileNames)
        }
    }

    suspend fun removePhoto(itemId: Long, fileName: String): Boolean {
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = itemDao.getItemWithPhotos(itemId)
                ?: throw NoSuchElementException("Item $itemId not found")
            val orderedPhotos = existing.photos.sortedBy { it.position }
            val remainingPhotos = orderedPhotos.filterNot { it.fileName == fileName }
            if (remainingPhotos.size == orderedPhotos.size) {
                return@runInTransaction false
            }

            itemDao.updateItem(existing.item.copy(updatedAt = nowMillis))
            itemDao.deletePhotosForItem(itemId)
            if (remainingPhotos.isNotEmpty()) {
                itemDao.insertPhotos(
                    remainingPhotos.mapIndexed { index, photo ->
                        ItemPhotoEntity(
                            itemId = itemId,
                            fileName = photo.fileName,
                            position = index,
                            createdAt = photo.createdAt
                        )
                    }
                )
            }
            true
        }
    }

    suspend fun deleteItem(itemId: Long, discardDraftId: String? = null): LogItem? =
        transactionRunner.runInTransaction {
            discardDraftId?.let { itemDao.deleteDraft(it) }
            val existing = itemDao.getItemWithPhotos(itemId) ?: return@runInTransaction null
            itemDao.deleteItemById(itemId)
            existing.toDomain()
        }

    suspend fun restoreItem(item: LogItem): Long {
        val trimmedDescription = validateDescription(item.description)
        val validatedUuid = validateUuid(item.uuid)
        val validatedLocation = item.location?.let(::validateLocation)
        val sortedPhotos = item.photos.sortedBy { it.position }
        validatePhotoFileNames(sortedPhotos.map { it.fileName })

        return transactionRunner.runInTransaction {
            val itemId = itemDao.insertItem(
                ItemEntity(
                    id = item.id,
                    uuid = validatedUuid,
                    type = item.type.name,
                    description = trimmedDescription,
                    consumedAt = item.consumedAt.toEpochMilli(),
                    locationLabel = validatedLocation?.label,
                    locationAddress = validatedLocation?.address,
                    locationLatitude = validatedLocation?.latitude,
                    locationLongitude = validatedLocation?.longitude,
                    locationOsmType = validatedLocation?.osmType?.name,
                    locationOsmId = validatedLocation?.osmId,
                    locationSource = validatedLocation?.source?.name,
                    createdAt = item.createdAt.toEpochMilli(),
                    updatedAt = item.updatedAt.toEpochMilli()
                )
            )
            if (sortedPhotos.isNotEmpty()) {
                itemDao.insertPhotos(
                    sortedPhotos.mapIndexed { index, photo ->
                        ItemPhotoEntity(
                            itemId = itemId,
                            fileName = photo.fileName,
                            position = index,
                            createdAt = photo.createdAt.toEpochMilli()
                        )
                    }
                )
            }
            itemId
        }
    }

    suspend fun getAllReferencedPhotoFileNames(): Set<String> = itemDao.getAllPhotoFileNames().toSet()

    suspend fun getRecentLocations(limit: Int = DEFAULT_RECENT_LOCATIONS_LIMIT): List<ItemLocation> {
        require(limit >= 0) { "Recent location limit must be non-negative (got $limit)" }
        if (limit == 0) return emptyList()

        val seenKeys = HashSet<RecentLocationKey>()
        val results = ArrayList<ItemLocation>(limit)
        for (entity in itemDao.getItemsWithLocations()) {
            val location = entity.toLocation() ?: continue
            val key = recentLocationKey(location)
            if (seenKeys.add(key)) {
                results.add(location)
                if (results.size >= limit) break
            }
        }
        return results
    }

    fun observeSavedPlaces(): Flow<List<SavedPlace>> =
        itemDao.observeSavedPlaces().map { places -> places.map { it.toDomain() } }

    suspend fun getSavedPlace(placeId: Long): SavedPlace? = itemDao.getSavedPlace(placeId)?.toDomain()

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
        return itemDao.insertSavedPlace(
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
            val existing = itemDao.getSavedPlace(placeId)
                ?: throw NoSuchElementException("Saved place $placeId not found")
            itemDao.updateSavedPlace(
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

    suspend fun deleteSavedPlace(placeId: Long): Boolean = itemDao.deleteSavedPlaceById(placeId) > 0

    suspend fun getDraft(draftId: String): ItemDraft? = itemDao.getDraft(draftId)?.let { draft ->
        ItemDraft(
            id = draft.id,
            itemId = draft.itemId,
            type = ItemType.valueOf(draft.type),
            description = draft.description,
            consumedAt = Instant.ofEpochMilli(draft.consumedAt),
            initialConsumedAt = Instant.ofEpochMilli(draft.initialConsumedAt),
            location = draft.toLocation()
        )
    }

    suspend fun saveDraft(draft: ItemDraft) {
        val validatedLocation = draft.location?.let(::validateLocation)
        itemDao.upsertDraft(
            ItemDraftEntity(
                id = draft.id,
                itemId = draft.itemId,
                type = draft.type.name,
                description = draft.description,
                consumedAt = draft.consumedAt.toEpochMilli(),
                initialConsumedAt = draft.initialConsumedAt.toEpochMilli(),
                locationLabel = validatedLocation?.label,
                locationAddress = validatedLocation?.address,
                locationLatitude = validatedLocation?.latitude,
                locationLongitude = validatedLocation?.longitude,
                locationOsmType = validatedLocation?.osmType?.name,
                locationOsmId = validatedLocation?.osmId,
                locationSource = validatedLocation?.source?.name,
                updatedAt = clock.millis()
            )
        )
    }

    /**
     * Deletes a draft on [externalScope] so it completes even when the caller's scope (e.g. a cleared
     * `viewModelScope`) is cancelled. [pendingWrites] is cancelled and joined first so an in-flight save
     * can't recreate the draft afterwards.
     */
    fun discardDraft(draftId: String, pendingWrites: Job? = null): Job = externalScope.launch {
        pendingWrites?.cancelAndJoin()
        itemDao.deleteDraft(draftId)
    }

    /** Deletes drafts untouched for [minAge]; recent ones may belong to an editor restored after process death. */
    suspend fun sweepAbandonedDrafts(minAge: Duration = ABANDONED_DRAFT_MIN_AGE): Int =
        itemDao.deleteDraftsUpdatedBefore(clock.millis() - minAge.toMillis())

    private fun validateDescription(description: String): String {
        val trimmed = description.trim()
        require(trimmed.isNotEmpty()) { "Item description must not be blank" }
        return trimmed
    }

    private fun validateUuid(uuid: String): String {
        val trimmed = uuid.trim()
        require(trimmed.isNotEmpty()) { "Item UUID must not be blank" }
        return UUID.fromString(trimmed).toString()
    }

    private fun validateLocation(location: ItemLocation): ItemLocation {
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
            require(latitude.isFinite() && latitude in MIN_LATITUDE..MAX_LATITUDE) {
                "Location latitude must be within $MIN_LATITUDE..$MAX_LATITUDE (got $latitude)"
            }
            require(longitude.isFinite() && longitude in MIN_LONGITUDE..MAX_LONGITUDE) {
                "Location longitude must be within $MIN_LONGITUDE..$MAX_LONGITUDE (got $longitude)"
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

    private fun recentLocationKey(location: ItemLocation): RecentLocationKey =
        if (location.osmType != null && location.osmId != null) {
            RecentLocationKey.Osm(location.osmType, location.osmId)
        } else {
            RecentLocationKey.LabelAndCoords(
                normalizedLabel = location.label.lowercase(Locale.ROOT),
                roundedLatitude = location.latitude?.let { (it * COORD_DEDUP_SCALE).roundToLong() },
                roundedLongitude = location.longitude?.let { (it * COORD_DEDUP_SCALE).roundToLong() }
            )
        }

    private fun ItemWithPhotos.toDomain(): LogItem = LogItem(
        id = item.id,
        uuid = item.uuid,
        type = ItemType.valueOf(item.type),
        description = item.description,
        consumedAt = Instant.ofEpochMilli(item.consumedAt),
        location = item.toLocation(),
        createdAt = Instant.ofEpochMilli(item.createdAt),
        updatedAt = Instant.ofEpochMilli(item.updatedAt),
        photos = photos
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

    private fun ItemEntity.toLocation(): ItemLocation? = toItemLocation(
        label = locationLabel,
        address = locationAddress,
        latitude = locationLatitude,
        longitude = locationLongitude,
        osmType = locationOsmType,
        osmId = locationOsmId,
        source = locationSource
    )

    private fun ItemDraftEntity.toLocation(): ItemLocation? = toItemLocation(
        label = locationLabel,
        address = locationAddress,
        latitude = locationLatitude,
        longitude = locationLongitude,
        osmType = locationOsmType,
        osmId = locationOsmId,
        source = locationSource
    )

    private fun toItemLocation(
        label: String?,
        address: String?,
        latitude: Double?,
        longitude: Double?,
        osmType: String?,
        osmId: Long?,
        source: String?
    ): ItemLocation? {
        if (label == null) return null
        return ItemLocation(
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

    private data class ValidatedPlaceFields(
        val label: String,
        val address: String?,
        val latitude: Double?,
        val longitude: Double?,
        val osmType: OsmElementType?,
        val osmId: Long?
    )

    private sealed interface RecentLocationKey {
        data class Osm(val osmType: OsmElementType, val osmId: Long) : RecentLocationKey
        data class LabelAndCoords(
            val normalizedLabel: String,
            val roundedLatitude: Long?,
            val roundedLongitude: Long?
        ) : RecentLocationKey
    }

    companion object {
        const val MAX_PHOTOS_PER_ITEM = 5
        const val DEFAULT_RECENT_LOCATIONS_LIMIT = 10
        val ABANDONED_DRAFT_MIN_AGE: Duration = Duration.ofHours(24)

        private const val MIN_LATITUDE = -90.0
        private const val MAX_LATITUDE = 90.0
        private const val MIN_LONGITUDE = -180.0
        private const val MAX_LONGITUDE = 180.0
        private const val COORD_DEDUP_SCALE = 100_000.0
    }
}
