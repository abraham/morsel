package fyi.morsel.data

import fyi.morsel.data.db.ItemDao
import fyi.morsel.data.db.ItemDraftEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemWithPhotos
import fyi.morsel.data.db.SavedPlaceEntity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class MutableClock(private var current: Instant, private val zone: ZoneId = ZoneOffset.UTC) : Clock() {
    fun advance(duration: Duration) {
        current = current.plus(duration)
    }

    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MutableClock(current, zone)
    override fun instant(): Instant = current
}

class RecordingTransactionRunner : TransactionRunner {
    var transactionCount: Int = 0
        private set

    override suspend fun <T> runInTransaction(block: suspend () -> T): T {
        transactionCount += 1
        return block()
    }
}

class FakeItemDao : ItemDao {
    private var nextItemId = 1L
    private var nextPhotoId = 1L
    private var nextSavedPlaceId = 1L
    private val items = LinkedHashMap<Long, ItemEntity>()
    private val photos = ArrayList<ItemPhotoEntity>()
    private val savedPlaces = LinkedHashMap<Long, SavedPlaceEntity>()
    val drafts = LinkedHashMap<String, ItemDraftEntity>()
    private val state = MutableStateFlow(0)

    override fun observeItemsWithPhotos(): Flow<List<ItemWithPhotos>> = state.map { snapshotAll() }

    override fun observeItemsWithPhotosByType(type: String): Flow<List<ItemWithPhotos>> =
        state.map { snapshotAll().filter { it.item.type == type } }

    override fun observeItemWithPhotos(itemId: Long): Flow<ItemWithPhotos?> = state.map { snapshotOne(itemId) }

    override suspend fun getItemWithPhotos(itemId: Long): ItemWithPhotos? = snapshotOne(itemId)

    override suspend fun getItemsWithLocations(): List<ItemEntity> = items.values
        .filter { it.locationLabel != null }
        .sortedWith(
            compareByDescending<ItemEntity> { it.consumedAt }
                .thenByDescending { it.createdAt }
                .thenByDescending { it.id }
        )

    override suspend fun hasFoodConsumedBetween(startMillis: Long, endMillis: Long): Boolean = items.values.any {
        it.type == ItemType.FOOD.name && it.consumedAt in startMillis..endMillis
    }

    override suspend fun insertItem(item: ItemEntity): Long {
        val assignedId = if (item.id > 0) item.id else nextItemId++
        if (assignedId >= nextItemId) nextItemId = assignedId + 1
        check(!items.containsKey(assignedId)) { "Duplicate item id: $assignedId" }
        check(items.values.none { it.uuid == item.uuid }) { "UNIQUE constraint failed: items.uuid" }
        items[assignedId] = item.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun updateItem(item: ItemEntity): Int {
        if (!items.containsKey(item.id)) return 0
        check(items.values.none { it.id != item.id && it.uuid == item.uuid }) {
            "UNIQUE constraint failed: items.uuid"
        }
        items[item.id] = item
        notifyChanged()
        return 1
    }

    override suspend fun deleteItemById(itemId: Long): Int {
        val removed = items.remove(itemId) ?: return 0
        photos.removeAll { it.itemId == removed.id }
        notifyChanged()
        return 1
    }

    override suspend fun insertPhotos(photos: List<ItemPhotoEntity>) {
        for (photo in photos) {
            check(items.containsKey(photo.itemId)) { "Missing parent item: ${photo.itemId}" }
            check(this.photos.none { it.fileName == photo.fileName }) {
                "UNIQUE constraint failed: item_photos.file_name"
            }
            check(this.photos.none { it.itemId == photo.itemId && it.position == photo.position }) {
                "UNIQUE constraint failed: item_photos.item_id, item_photos.position"
            }
            val assignedId = if (photo.id > 0) photo.id else nextPhotoId++
            if (assignedId >= nextPhotoId) nextPhotoId = assignedId + 1
            this.photos.add(photo.copy(id = assignedId))
        }
        notifyChanged()
    }

    override suspend fun deletePhotosForItem(itemId: Long) {
        photos.removeAll { it.itemId == itemId }
        notifyChanged()
    }

    override suspend fun getAllPhotoFileNames(): List<String> = photos.map { it.fileName }

    override suspend fun upsertDraft(draft: ItemDraftEntity) {
        drafts[draft.id] = draft
    }

    override suspend fun getDraft(draftId: String): ItemDraftEntity? = drafts[draftId]

    override suspend fun deleteDraft(draftId: String) {
        drafts.remove(draftId)
    }

    override suspend fun deleteDraftsUpdatedBefore(cutoffMillis: Long): Int {
        val stale = drafts.values.filter { it.updatedAt <= cutoffMillis }.map { it.id }
        stale.forEach(drafts::remove)
        return stale.size
    }

    override fun observeSavedPlaces(): Flow<List<SavedPlaceEntity>> = state.map {
        savedPlaces.values.sortedWith(
            compareByDescending<SavedPlaceEntity> { it.updatedAt }.thenByDescending { it.id }
        )
    }

    override suspend fun getSavedPlace(placeId: Long): SavedPlaceEntity? = savedPlaces[placeId]

    override suspend fun insertSavedPlace(place: SavedPlaceEntity): Long {
        val assignedId = if (place.id > 0) place.id else nextSavedPlaceId++
        if (assignedId >= nextSavedPlaceId) nextSavedPlaceId = assignedId + 1
        check(!savedPlaces.containsKey(assignedId)) { "Duplicate saved place id: $assignedId" }
        savedPlaces[assignedId] = place.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun updateSavedPlace(place: SavedPlaceEntity): Int {
        if (!savedPlaces.containsKey(place.id)) return 0
        savedPlaces[place.id] = place
        notifyChanged()
        return 1
    }

    override suspend fun deleteSavedPlaceById(placeId: Long): Int {
        savedPlaces.remove(placeId) ?: return 0
        notifyChanged()
        return 1
    }

    private fun snapshotAll(): List<ItemWithPhotos> = items.values
        .sortedWith(
            compareByDescending<ItemEntity> { it.consumedAt }
                .thenByDescending { it.createdAt }
                .thenByDescending { it.id }
        )
        .map { item ->
            ItemWithPhotos(
                item = item,
                photos = photos.filter { it.itemId == item.id }
            )
        }

    private fun snapshotOne(itemId: Long): ItemWithPhotos? {
        val item = items[itemId] ?: return null
        return ItemWithPhotos(
            item = item,
            photos = photos.filter { it.itemId == itemId }
        )
    }

    private fun notifyChanged() {
        state.value += 1
    }
}
