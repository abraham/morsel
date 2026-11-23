package fyi.morsel.data

import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.SavedPlaceDao
import fyi.morsel.data.db.SavedPlaceEntity
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class SavedPlaceRepository(
    private val savedPlaceDao: SavedPlaceDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun getRecentLocations(limit: Int = DEFAULT_RECENT_LOCATIONS_LIMIT): List<EntryLocation> {
        require(limit >= 0) { "Recent location limit must be non-negative (got $limit)" }
        if (limit == 0) return emptyList()

        val seenKeys = HashSet<PlaceKey>()
        val results = ArrayList<EntryLocation>(limit)
        for (entity in savedPlaceDao.getEntriesWithLocations()) {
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
        savedPlaceDao.observeSavedPlaces().map { places -> places.map { it.toDomain() } }

    suspend fun getSavedPlace(placeId: Long): SavedPlace? = savedPlaceDao.getSavedPlace(placeId)?.toDomain()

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
        return savedPlaceDao.insertSavedPlace(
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
            val existing = savedPlaceDao.getSavedPlace(placeId)
                ?: throw NoSuchElementException("Saved place $placeId not found")
            savedPlaceDao.updateSavedPlace(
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

    suspend fun deleteSavedPlace(placeId: Long): Boolean = savedPlaceDao.deleteSavedPlaceById(placeId) > 0

    /** Deletes [placeId] and returns its domain snapshot for Undo restoration, or null if absent. */
    suspend fun deleteSavedPlaceReturning(placeId: Long): SavedPlace? = transactionRunner.runInTransaction {
        val existing = savedPlaceDao.getSavedPlace(placeId)?.toDomain() ?: return@runInTransaction null
        savedPlaceDao.deleteSavedPlaceById(placeId)
        existing
    }

    /** Re-inserts a previously deleted [SavedPlace] (preserving timestamps and coordinates) for Undo. */
    suspend fun restoreSavedPlace(place: SavedPlace): Long {
        val validated = validatePlaceFields(
            label = place.label,
            address = place.address,
            latitude = place.latitude,
            longitude = place.longitude,
            osmType = place.osmType,
            osmId = place.osmId
        )
        return savedPlaceDao.insertSavedPlace(
            SavedPlaceEntity(
                label = validated.label,
                address = validated.address,
                latitude = validated.latitude,
                longitude = validated.longitude,
                osmType = validated.osmType?.name,
                osmId = validated.osmId,
                createdAt = place.createdAt.toEpochMilli(),
                updatedAt = place.updatedAt.toEpochMilli()
            )
        )
    }

    /** Returns an existing saved place matching [placeKey] (excluding [excludePlaceId] when editing), if any. */
    suspend fun findDuplicate(placeKey: PlaceKey, excludePlaceId: Long? = null): SavedPlace? =
        observeSavedPlaces().first().firstOrNull { existing ->
            existing.id != excludePlaceId && existing.placeKey() == placeKey
        }

    private fun EntryEntity.toLocation(): EntryLocation? = toEntryLocation(
        label = locationLabel,
        address = locationAddress,
        latitude = locationLatitude,
        longitude = locationLongitude,
        osmType = locationOsmType,
        osmId = locationOsmId,
        source = locationSource
    )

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

    companion object {
        const val DEFAULT_RECENT_LOCATIONS_LIMIT = 10
    }
}
