package fyi.morsel.data

import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.EntryDraftEntity
import fyi.morsel.data.db.EntryDraftItemEntity
import fyi.morsel.data.db.EntryDraftWithItems
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.EntryWithItemsAndPhotos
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

class FakeEntryDao : EntryDao {
    private var nextEntryId = 1L
    private var nextItemId = 1L
    private var nextPhotoId = 1L
    private var nextDraftItemId = 1L
    private var nextSavedPlaceId = 1L
    private val entries = LinkedHashMap<Long, EntryEntity>()
    private val items = LinkedHashMap<Long, ItemEntity>()
    private val photos = ArrayList<ItemPhotoEntity>()
    private val savedPlaces = LinkedHashMap<Long, SavedPlaceEntity>()
    val drafts = LinkedHashMap<String, EntryDraftEntity>()
    val draftItems = ArrayList<EntryDraftItemEntity>()
    private val state = MutableStateFlow(0)

    override fun observeEntriesWithItemsAndPhotos(): Flow<List<EntryWithItemsAndPhotos>> = state.map { snapshotAll() }

    override fun observeEntryWithItemsAndPhotos(entryId: Long): Flow<EntryWithItemsAndPhotos?> =
        state.map { snapshotOne(entryId) }

    override suspend fun getEntryWithItemsAndPhotos(entryId: Long): EntryWithItemsAndPhotos? = snapshotOne(entryId)

    override suspend fun getEntriesWithLocations(): List<EntryEntity> = entries.values
        .filter { it.locationLabel != null }
        .sortedWith(
            compareByDescending<EntryEntity> { it.consumedAt }
                .thenByDescending { it.createdAt }
                .thenByDescending { it.id }
        )

    override suspend fun hasFoodConsumedBetween(startMillis: Long, endMillis: Long): Boolean =
        items.values.any { item ->
            val entry = entries[item.entryId] ?: return@any false
            item.type == ItemType.FOOD.name && entry.consumedAt in startMillis..endMillis
        }

    override suspend fun insertEntry(entry: EntryEntity): Long {
        val assignedId = if (entry.id > 0) entry.id else nextEntryId++
        if (assignedId >= nextEntryId) nextEntryId = assignedId + 1
        check(!entries.containsKey(assignedId)) { "Duplicate entry id: $assignedId" }
        check(entries.values.none { it.uuid == entry.uuid }) { "UNIQUE constraint failed: entries.uuid" }
        entries[assignedId] = entry.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun updateEntry(entry: EntryEntity): Int {
        if (!entries.containsKey(entry.id)) return 0
        check(entries.values.none { it.id != entry.id && it.uuid == entry.uuid }) {
            "UNIQUE constraint failed: entries.uuid"
        }
        entries[entry.id] = entry
        notifyChanged()
        return 1
    }

    override suspend fun deleteEntryById(entryId: Long): Int {
        val removed = entries.remove(entryId) ?: return 0
        val removedItemIds = items.values.filter { it.entryId == removed.id }.map { it.id }.toSet()
        removedItemIds.forEach(items::remove)
        photos.removeAll { it.itemId in removedItemIds }
        notifyChanged()
        return 1
    }

    override suspend fun insertItem(item: ItemEntity): Long {
        check(entries.containsKey(item.entryId)) { "Missing parent entry: ${item.entryId}" }
        val assignedId = if (item.id > 0) item.id else nextItemId++
        if (assignedId >= nextItemId) nextItemId = assignedId + 1
        check(!items.containsKey(assignedId)) { "Duplicate item id: $assignedId" }
        check(items.values.none { it.uuid == item.uuid }) { "UNIQUE constraint failed: items.uuid" }
        check(items.values.none { it.entryId == item.entryId && it.position == item.position }) {
            "UNIQUE constraint failed: items.entry_id, items.position"
        }
        items[assignedId] = item.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun updateItem(item: ItemEntity): Int {
        if (!items.containsKey(item.id)) return 0
        check(items.values.none { it.id != item.id && it.uuid == item.uuid }) {
            "UNIQUE constraint failed: items.uuid"
        }
        check(items.values.none { it.id != item.id && it.entryId == item.entryId && it.position == item.position }) {
            "UNIQUE constraint failed: items.entry_id, items.position"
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

    override suspend fun deleteItemsForEntry(entryId: Long) {
        val removedIds = items.values.filter { it.entryId == entryId }.map { it.id }.toSet()
        removedIds.forEach(items::remove)
        photos.removeAll { it.itemId in removedIds }
        notifyChanged()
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

    override suspend fun upsertDraft(draft: EntryDraftEntity) {
        drafts[draft.id] = draft
    }

    override suspend fun insertDraftItems(items: List<EntryDraftItemEntity>) {
        for (item in items) {
            check(drafts.containsKey(item.draftId)) { "Missing parent draft: ${item.draftId}" }
            val assignedId = if (item.id > 0) item.id else nextDraftItemId++
            if (assignedId >= nextDraftItemId) nextDraftItemId = assignedId + 1
            draftItems.add(item.copy(id = assignedId))
        }
    }

    override suspend fun deleteDraftItemsForDraft(draftId: String) {
        draftItems.removeAll { it.draftId == draftId }
    }

    override suspend fun getDraftWithItems(draftId: String): EntryDraftWithItems? {
        val draft = drafts[draftId] ?: return null
        return EntryDraftWithItems(
            draft = draft,
            items = draftItems.filter { it.draftId == draftId }
        )
    }

    override suspend fun deleteDraft(draftId: String) {
        drafts.remove(draftId)
        draftItems.removeAll { it.draftId == draftId }
    }

    override suspend fun deleteDraftsUpdatedBefore(cutoffMillis: Long): Int {
        val stale = drafts.values.filter { it.updatedAt <= cutoffMillis }.map { it.id }
        stale.forEach { id ->
            drafts.remove(id)
            draftItems.removeAll { it.draftId == id }
        }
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

    private fun snapshotAll(): List<EntryWithItemsAndPhotos> = entries.values
        .sortedWith(
            compareByDescending<EntryEntity> { it.consumedAt }
                .thenByDescending { it.createdAt }
                .thenByDescending { it.id }
        )
        .map { entry ->
            EntryWithItemsAndPhotos(
                entry = entry,
                items = items.values
                    .filter { it.entryId == entry.id }
                    .sortedBy { it.position }
                    .map { item ->
                        ItemWithPhotos(
                            item = item,
                            photos = photos.filter { it.itemId == item.id }
                        )
                    }
            )
        }

    private fun snapshotOne(entryId: Long): EntryWithItemsAndPhotos? {
        val entry = entries[entryId] ?: return null
        return EntryWithItemsAndPhotos(
            entry = entry,
            items = items.values
                .filter { it.entryId == entryId }
                .sortedBy { it.position }
                .map { item ->
                    ItemWithPhotos(
                        item = item,
                        photos = photos.filter { it.itemId == item.id }
                    )
                }
        )
    }

    private fun notifyChanged() {
        state.value += 1
    }
}
