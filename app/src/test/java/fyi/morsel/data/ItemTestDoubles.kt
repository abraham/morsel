package fyi.morsel.data

import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.EntryDraftDao
import fyi.morsel.data.db.EntryDraftEntity
import fyi.morsel.data.db.EntryDraftItemEntity
import fyi.morsel.data.db.EntryDraftWithItems
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.EntryWithItemsAndPhotos
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemWithPhotos
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.PlannedEntryWithItems
import fyi.morsel.data.db.RecentItemCandidateRow
import fyi.morsel.data.db.SavedPlaceDao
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

class FakeEntryDao(private val onEntryDeleted: (Long) -> Unit = {}) : EntryDao {
    private var nextEntryId = 1L
    private var nextItemId = 1L
    private var nextPhotoId = 1L
    internal val entries = LinkedHashMap<Long, EntryEntity>()
    internal val items = LinkedHashMap<Long, ItemEntity>()
    private val photos = ArrayList<ItemPhotoEntity>()
    private val state = MutableStateFlow(0)

    override fun observeEntriesWithItemsAndPhotos(): Flow<List<EntryWithItemsAndPhotos>> = state.map { snapshotAll() }

    override suspend fun getAllEntriesWithItemsAndPhotos(): List<EntryWithItemsAndPhotos> = snapshotAll()

    override fun observeEntriesInDateRange(
        startDateIso: String,
        endDateIso: String
    ): Flow<List<EntryWithItemsAndPhotos>> =
        state.map { snapshotAll().filter { it.entry.localDate >= startDateIso && it.entry.localDate <= endDateIso } }

    override fun observeEntryWithItemsAndPhotos(entryId: Long): Flow<EntryWithItemsAndPhotos?> =
        state.map { snapshotOne(entryId) }

    override suspend fun getEntryWithItemsAndPhotos(entryId: Long): EntryWithItemsAndPhotos? = snapshotOne(entryId)

    override suspend fun getEntryWithItemsAndPhotosByUuid(uuid: String): EntryWithItemsAndPhotos? =
        entries.values.firstOrNull { it.uuid == uuid }?.let { snapshotOne(it.id) }

    override suspend fun getItemById(itemId: Long): ItemEntity? = items[itemId]

    override suspend fun getItemByUuid(uuid: String): ItemEntity? = items.values.firstOrNull { it.uuid == uuid }

    override suspend fun getPhotoByUuid(uuid: String): ItemPhotoEntity? = photos.firstOrNull { it.uuid == uuid }

    override suspend fun getAllPhotos(): List<ItemPhotoEntity> = photos.toList()

    override suspend fun getEntriesForSlotOnDate(localDateIso: String, slot: String): List<EntryWithItemsAndPhotos> =
        entries.values
            .filter { it.localDate == localDateIso && it.slot == slot }
            .sortedWith(compareBy<EntryEntity> { it.consumedAt }.thenBy { it.id })
            .mapNotNull { snapshotOne(it.id) }

    override fun observeHasAnyEntries(): Flow<Boolean> = state.map { entries.isNotEmpty() }

    override suspend fun hasAnyEntries(): Boolean = entries.isNotEmpty()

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
        onEntryDeleted(entryId)
        notifyChanged()
        return 1
    }

    override suspend fun deleteAllEntries() {
        val ids = entries.keys.toList()
        entries.clear()
        items.clear()
        photos.clear()
        ids.forEach(onEntryDeleted)
        notifyChanged()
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
            check(this.photos.none { it.uuid == photo.uuid }) {
                "UNIQUE constraint failed: item_photos.uuid"
            }
            check(photo.fileName == null || this.photos.none { it.fileName == photo.fileName }) {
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

    override suspend fun updatePhoto(photo: ItemPhotoEntity): Int {
        val index = photos.indexOfFirst { it.id == photo.id }
        if (index < 0) return 0
        check(items.containsKey(photo.itemId)) { "Missing parent item: ${photo.itemId}" }
        check(photos.none { it.id != photo.id && it.uuid == photo.uuid }) {
            "UNIQUE constraint failed: item_photos.uuid"
        }
        check(photo.fileName == null || photos.none { it.id != photo.id && it.fileName == photo.fileName }) {
            "UNIQUE constraint failed: item_photos.file_name"
        }
        check(photos.none { it.id != photo.id && it.itemId == photo.itemId && it.position == photo.position }) {
            "UNIQUE constraint failed: item_photos.item_id, item_photos.position"
        }
        photos[index] = photo
        notifyChanged()
        return 1
    }

    override suspend fun deletePhotoById(photoId: Long): Int {
        val removed = photos.removeAll { it.id == photoId }
        if (removed) notifyChanged()
        return if (removed) 1 else 0
    }

    override suspend fun deletePhotosForItem(itemId: Long) {
        photos.removeAll { it.itemId == itemId }
        notifyChanged()
    }

    override suspend fun getAllPhotoFileNames(): List<String> = photos.mapNotNull { it.fileName }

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

class FakeEntryDraftDao : EntryDraftDao {
    private var nextDraftItemId = 1L
    val drafts = LinkedHashMap<String, EntryDraftEntity>()
    val draftItems = ArrayList<EntryDraftItemEntity>()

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
}

class FakeSavedPlaceDao(private val entryDao: FakeEntryDao? = null) : SavedPlaceDao {
    private var nextSavedPlaceId = 1L
    private val savedPlaces = LinkedHashMap<Long, SavedPlaceEntity>()
    private val state = MutableStateFlow(0)

    override suspend fun getEntriesWithLocations(): List<EntryEntity> = entryDao?.entries?.values
        ?.filter { it.locationLabel != null }
        ?.sortedWith(
            compareByDescending<EntryEntity> { it.consumedAt }
                .thenByDescending { it.createdAt }
                .thenByDescending { it.id }
        )
        .orEmpty()

    override fun observeSavedPlaces(): Flow<List<SavedPlaceEntity>> = state.map {
        savedPlaces.values.sortedWith(
            compareByDescending<SavedPlaceEntity> { it.updatedAt }.thenByDescending { it.id }
        )
    }

    override suspend fun getAllSavedPlaces(): List<SavedPlaceEntity> = savedPlaces.values.sortedWith(
        compareByDescending<SavedPlaceEntity> { it.updatedAt }.thenByDescending { it.id }
    )

    override suspend fun getSavedPlace(placeId: Long): SavedPlaceEntity? = savedPlaces[placeId]

    override suspend fun getSavedPlaceByUuid(uuid: String): SavedPlaceEntity? =
        savedPlaces.values.firstOrNull { it.uuid == uuid }

    override suspend fun insertSavedPlace(place: SavedPlaceEntity): Long {
        val assignedId = if (place.id > 0) place.id else nextSavedPlaceId++
        if (assignedId >= nextSavedPlaceId) nextSavedPlaceId = assignedId + 1
        check(!savedPlaces.containsKey(assignedId)) { "Duplicate saved place id: $assignedId" }
        check(savedPlaces.values.none { it.uuid == place.uuid }) { "UNIQUE constraint failed: saved_places.uuid" }
        savedPlaces[assignedId] = place.copy(id = assignedId)
        state.value += 1
        return assignedId
    }

    override suspend fun updateSavedPlace(place: SavedPlaceEntity): Int {
        if (!savedPlaces.containsKey(place.id)) return 0
        check(savedPlaces.values.none { it.id != place.id && it.uuid == place.uuid }) {
            "UNIQUE constraint failed: saved_places.uuid"
        }
        savedPlaces[place.id] = place
        state.value += 1
        return 1
    }

    override suspend fun deleteSavedPlaceById(placeId: Long): Int {
        savedPlaces.remove(placeId) ?: return 0
        state.value += 1
        return 1
    }

    override suspend fun deleteSavedPlaceByUuid(uuid: String): Int {
        val existing = savedPlaces.values.firstOrNull { it.uuid == uuid } ?: return 0
        savedPlaces.remove(existing.id)
        state.value += 1
        return 1
    }

    override suspend fun deleteAllSavedPlaces() {
        savedPlaces.clear()
        state.value += 1
    }
}

class FakePlannedEntryDao(private val entryDao: FakeEntryDao? = null) : PlannedEntryDao {
    private var nextPlannedEntryId = 1L
    private var nextPlannedItemId = 1L
    private val plannedEntries = LinkedHashMap<Long, PlannedEntryEntity>()
    private val plannedItems = ArrayList<PlannedEntryItemEntity>()
    private val state = MutableStateFlow(0)

    /** Mirrors SQLite's `FOREIGN KEY(logged_entry_id) REFERENCES entries(id) ON DELETE SET NULL`. */
    fun onLoggedEntryDeleted(entryId: Long) {
        var changed = false
        for ((id, entry) in plannedEntries) {
            if (entry.loggedEntryId == entryId) {
                plannedEntries[id] = entry.copy(loggedEntryId = null)
                changed = true
            }
        }
        if (changed) notifyChanged()
    }

    override fun observeAllPlannedEntries(): Flow<List<PlannedEntryWithItems>> = state.map {
        plannedEntries.values
            .sortedWith(
                compareByDescending<PlannedEntryEntity> { it.plannedDate }
                    .thenBy { it.createdAt }
                    .thenBy { it.id }
            )
            .map(::snapshot)
    }

    override suspend fun getAllPlannedEntries(): List<PlannedEntryWithItems> = plannedEntries.values
        .sortedWith(
            compareByDescending<PlannedEntryEntity> { it.plannedDate }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        )
        .map(::snapshot)

    override fun observeVisiblePlannedEntries(minDateIso: String): Flow<List<PlannedEntryWithItems>> = state.map {
        plannedEntries.values
            .filter { it.status == PlannedEntryStatus.PLANNED.name && it.plannedDate >= minDateIso }
            .sortedWith(
                compareByDescending<PlannedEntryEntity> { it.plannedDate }
                    .thenBy { it.createdAt }
                    .thenBy { it.id }
            )
            .map(::snapshot)
    }

    override fun observePlannedEntriesInDateRange(
        startDateIso: String,
        endDateIso: String
    ): Flow<List<PlannedEntryWithItems>> = state.map {
        plannedEntries.values
            .filter { it.plannedDate >= startDateIso && it.plannedDate <= endDateIso }
            .sortedWith(
                compareBy<PlannedEntryEntity> { it.plannedDate }
                    .thenBy { it.createdAt }
                    .thenBy { it.id }
            )
            .map(::snapshot)
    }

    override suspend fun getPlannedEntriesInDateRange(
        startDateIso: String,
        endDateIso: String
    ): List<PlannedEntryWithItems> = plannedEntries.values
        .filter { it.plannedDate >= startDateIso && it.plannedDate <= endDateIso }
        .sortedWith(
            compareBy<PlannedEntryEntity> { it.plannedDate }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        )
        .map(::snapshot)

    override fun observePlannedEntry(plannedEntryId: Long): Flow<PlannedEntryWithItems?> = state.map {
        plannedEntries[plannedEntryId]?.let(::snapshot)
    }

    override suspend fun getPlannedEntry(plannedEntryId: Long): PlannedEntryWithItems? =
        plannedEntries[plannedEntryId]?.let(::snapshot)

    override suspend fun getPlannedEntryByUuid(uuid: String): PlannedEntryWithItems? =
        plannedEntries.values.firstOrNull { it.uuid == uuid }?.let(::snapshot)

    override suspend fun getPlannedEntryItemById(itemId: Long): PlannedEntryItemEntity? =
        plannedItems.firstOrNull { it.id == itemId }

    override suspend fun getPlannedEntryItemByUuid(uuid: String): PlannedEntryItemEntity? =
        plannedItems.firstOrNull { it.uuid == uuid }

    override suspend fun getPlannedEntriesByBatchId(batchId: String): List<PlannedEntryWithItems> =
        plannedEntries.values
            .filter { it.batchId == batchId }
            .sortedWith(compareBy<PlannedEntryEntity> { it.plannedDate }.thenBy { it.id })
            .map(::snapshot)

    override suspend fun getPlannedForDateAndSlot(plannedDateIso: String, slot: String): List<PlannedEntryWithItems> =
        plannedEntries.values
            .filter {
                it.plannedDate == plannedDateIso &&
                    it.slot == slot &&
                    it.status == PlannedEntryStatus.PLANNED.name
            }
            .sortedWith(compareBy<PlannedEntryEntity> { it.createdAt }.thenBy { it.id })
            .map(::snapshot)

    override suspend fun getPlannedEntryByLoggedEntryId(loggedEntryId: Long): PlannedEntryWithItems? =
        plannedEntries.values.firstOrNull { it.loggedEntryId == loggedEntryId }?.let(::snapshot)

    override suspend fun hasAnyPlannedEntries(): Boolean = plannedEntries.isNotEmpty()

    override suspend fun insertPlannedEntry(entry: PlannedEntryEntity): Long {
        val assignedId = if (entry.id > 0) entry.id else nextPlannedEntryId++
        if (assignedId >= nextPlannedEntryId) nextPlannedEntryId = assignedId + 1
        check(!plannedEntries.containsKey(assignedId)) { "Duplicate planned entry id: $assignedId" }
        check(plannedEntries.values.none { it.uuid == entry.uuid }) {
            "UNIQUE constraint failed: planned_entries.uuid"
        }
        if (entry.loggedEntryId != null && entryDao != null) {
            check(entryDao.entries.containsKey(entry.loggedEntryId)) {
                "FOREIGN KEY constraint failed: planned_entries.logged_entry_id"
            }
        }
        plannedEntries[assignedId] = entry.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun updatePlannedEntry(entry: PlannedEntryEntity): Int {
        if (!plannedEntries.containsKey(entry.id)) return 0
        check(plannedEntries.values.none { it.id != entry.id && it.uuid == entry.uuid }) {
            "UNIQUE constraint failed: planned_entries.uuid"
        }
        if (entry.loggedEntryId != null && entryDao != null) {
            check(entryDao.entries.containsKey(entry.loggedEntryId)) {
                "FOREIGN KEY constraint failed: planned_entries.logged_entry_id"
            }
        }
        plannedEntries[entry.id] = entry
        notifyChanged()
        return 1
    }

    override suspend fun deletePlannedEntryById(plannedEntryId: Long): Int {
        plannedEntries.remove(plannedEntryId) ?: return 0
        plannedItems.removeAll { it.plannedEntryId == plannedEntryId }
        notifyChanged()
        return 1
    }

    override suspend fun deletePlannedForDateAndSlot(plannedDateIso: String, slot: String): Int {
        val idsToRemove = plannedEntries.values
            .filter {
                it.plannedDate == plannedDateIso &&
                    it.slot == slot &&
                    it.status == PlannedEntryStatus.PLANNED.name
            }
            .map { it.id }
        idsToRemove.forEach { id ->
            plannedEntries.remove(id)
            plannedItems.removeAll { it.plannedEntryId == id }
        }
        if (idsToRemove.isNotEmpty()) notifyChanged()
        return idsToRemove.size
    }

    override suspend fun deleteAllForDateAndSlot(plannedDateIso: String, slot: String): Int {
        val idsToRemove = plannedEntries.values
            .filter { it.plannedDate == plannedDateIso && it.slot == slot }
            .map { it.id }
        idsToRemove.forEach { id ->
            plannedEntries.remove(id)
            plannedItems.removeAll { it.plannedEntryId == id }
        }
        if (idsToRemove.isNotEmpty()) notifyChanged()
        return idsToRemove.size
    }

    override suspend fun deleteOtherPlannedForDateAndSlot(plannedDateIso: String, slot: String, excludeId: Long): Int {
        val idsToRemove = plannedEntries.values
            .filter {
                it.plannedDate == plannedDateIso &&
                    it.slot == slot &&
                    it.status == PlannedEntryStatus.PLANNED.name &&
                    it.id != excludeId
            }
            .map { it.id }
        idsToRemove.forEach { id ->
            plannedEntries.remove(id)
            plannedItems.removeAll { it.plannedEntryId == id }
        }
        if (idsToRemove.isNotEmpty()) notifyChanged()
        return idsToRemove.size
    }

    override suspend fun deleteOtherForDateAndSlot(plannedDateIso: String, slot: String, excludeId: Long): Int {
        val idsToRemove = plannedEntries.values
            .filter { it.plannedDate == plannedDateIso && it.slot == slot && it.id != excludeId }
            .map { it.id }
        idsToRemove.forEach { id ->
            plannedEntries.remove(id)
            plannedItems.removeAll { it.plannedEntryId == id }
        }
        if (idsToRemove.isNotEmpty()) notifyChanged()
        return idsToRemove.size
    }

    override suspend fun deletePlannedEntriesByBatchId(batchId: String): Int {
        val ids = plannedEntries.values.filter { it.batchId == batchId }.map { it.id }.toSet()
        if (ids.isEmpty()) return 0
        ids.forEach(plannedEntries::remove)
        plannedItems.removeAll { it.plannedEntryId in ids }
        notifyChanged()
        return ids.size
    }

    override suspend fun deletePlannedInDateRange(startDateIso: String, endDateIso: String): Int {
        val idsToRemove = plannedEntries.values
            .filter {
                it.plannedDate >= startDateIso &&
                    it.plannedDate <= endDateIso &&
                    it.status == PlannedEntryStatus.PLANNED.name
            }
            .map { it.id }
        idsToRemove.forEach { id ->
            plannedEntries.remove(id)
            plannedItems.removeAll { it.plannedEntryId == id }
        }
        if (idsToRemove.isNotEmpty()) notifyChanged()
        return idsToRemove.size
    }

    override suspend fun insertPlannedEntryItems(items: List<PlannedEntryItemEntity>) {
        for (item in items) {
            check(plannedEntries.containsKey(item.plannedEntryId)) {
                "Missing parent planned entry: ${item.plannedEntryId}"
            }
            check(plannedItems.none { it.uuid == item.uuid }) {
                "UNIQUE constraint failed: planned_entry_items.uuid"
            }
            check(plannedItems.none { it.plannedEntryId == item.plannedEntryId && it.position == item.position }) {
                "UNIQUE constraint failed: planned_entry_items.planned_entry_id, position"
            }
            val assignedId = if (item.id > 0) item.id else nextPlannedItemId++
            if (assignedId >= nextPlannedItemId) nextPlannedItemId = assignedId + 1
            plannedItems.add(item.copy(id = assignedId))
        }
        notifyChanged()
    }

    override suspend fun deleteItemsForPlannedEntry(plannedEntryId: Long) {
        plannedItems.removeAll { it.plannedEntryId == plannedEntryId }
        notifyChanged()
    }

    override suspend fun updatePlannedEntryItem(item: PlannedEntryItemEntity): Int {
        val idx = plannedItems.indexOfFirst { it.id == item.id }
        if (idx < 0) return 0
        check(plannedEntries.containsKey(item.plannedEntryId)) {
            "Missing parent planned entry: ${item.plannedEntryId}"
        }
        check(plannedItems.none { it.id != item.id && it.uuid == item.uuid }) {
            "UNIQUE constraint failed: planned_entry_items.uuid"
        }
        check(
            plannedItems.none {
                it.id != item.id && it.plannedEntryId == item.plannedEntryId && it.position == item.position
            }
        ) {
            "UNIQUE constraint failed: planned_entry_items.planned_entry_id, position"
        }
        plannedItems[idx] = item
        notifyChanged()
        return 1
    }

    override suspend fun deletePlannedEntryItemById(itemId: Long): Int {
        val removed = plannedItems.removeAll { it.id == itemId }
        if (removed) notifyChanged()
        return if (removed) 1 else 0
    }

    override suspend fun deleteAllPlannedEntries() {
        plannedEntries.clear()
        plannedItems.clear()
        notifyChanged()
    }

    override suspend fun getRecentItemCandidates(): List<RecentItemCandidateRow> {
        val fromLogged = entryDao?.items?.values?.mapNotNull { item ->
            val parent = entryDao.entries[item.entryId] ?: return@mapNotNull null
            RecentItemCandidateRow(
                description = item.description,
                type = item.type,
                slot = parent.slot,
                timestampMillis = parent.consumedAt,
                rowId = item.id
            )
        }.orEmpty()
        val fromPlanned = plannedItems.mapNotNull { item ->
            val parent = plannedEntries[item.plannedEntryId] ?: return@mapNotNull null
            RecentItemCandidateRow(
                description = item.description,
                type = item.type,
                slot = parent.slot,
                timestampMillis = parent.updatedAt,
                rowId = item.id
            )
        }
        return (fromLogged + fromPlanned).sortedWith(
            compareByDescending<RecentItemCandidateRow> { it.timestampMillis }
                .thenByDescending { it.rowId }
        )
    }

    private fun snapshot(entity: PlannedEntryEntity): PlannedEntryWithItems = PlannedEntryWithItems(
        plannedEntry = entity,
        items = plannedItems.filter { it.plannedEntryId == entity.id }.sortedBy { it.position }
    )

    private fun notifyChanged() {
        state.value += 1
    }
}
