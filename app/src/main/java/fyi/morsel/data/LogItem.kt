package fyi.morsel.data

import androidx.annotation.Keep
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID

@Keep
enum class EntrySlot(val defaultHour: Int, val defaultMinute: Int) {
    BREAKFAST(defaultHour = 8, defaultMinute = 0),
    MORNING_SNACK(defaultHour = 10, defaultMinute = 30),
    LUNCH(defaultHour = 12, defaultMinute = 0),
    AFTERNOON_SNACK(defaultHour = 15, defaultMinute = 30),
    DINNER(defaultHour = 18, defaultMinute = 0);

    val defaultTime: LocalTime
        get() = LocalTime.of(defaultHour, defaultMinute)
}

@Keep
enum class ItemType {
    FOOD,
    DRINK
}

@Keep
enum class Preparation {
    HOMEMADE,
    PRE_MADE,
    TAKEOUT,
    DINING_OUT
}

@Keep
enum class OsmElementType {
    NODE,
    WAY,
    RELATION
}

@Keep
enum class LocationSource {
    OSM_SEARCH,
    OSM_MAP_PIN,
    SAVED_PLACE,
    MANUAL,

    /** From a one-shot device location fix, reverse geocoded to a nearby place when possible. */
    CURRENT_LOCATION
}

data class EntryLocation(
    val label: String,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val osmType: OsmElementType? = null,
    val osmId: Long? = null,
    val source: LocationSource
)

data class LogEntry(
    val id: Long,
    val uuid: String,
    val slot: EntrySlot? = null,
    val consumedAt: Instant,
    val localDate: LocalDate = consumedAt.atZone(ZoneOffset.UTC).toLocalDate(),
    val location: EntryLocation? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
    val items: List<LogItem>
) {
    val allPhotoFileNames: List<String>
        get() = items.flatMap { item -> item.photos.map { it.fileName } }

    val hasFood: Boolean
        get() = items.any { it.type == ItemType.FOOD }

    val hasDrink: Boolean
        get() = items.any { it.type == ItemType.DRINK }
}

data class LogItem(
    val id: Long,
    val uuid: String,
    val entryId: Long,
    val position: Int,
    val type: ItemType,
    val preparation: Preparation? = null,
    val description: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val photos: List<ItemPhoto>,
    val pendingPhotos: List<PendingItemPhoto> = emptyList()
)

data class PendingItemPhoto(
    val id: Long,
    val itemId: Long,
    val uuid: String,
    val blobId: String?,
    val position: Int,
    val createdAt: Instant
)

data class ItemPhoto(
    val id: Long,
    val itemId: Long,
    val fileName: String,
    val position: Int,
    val createdAt: Instant,
    val uuid: String = UUID.randomUUID().toString(),
    val blobId: String? = null
)

data class SavedPlace(
    val id: Long,
    val label: String,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val osmType: OsmElementType? = null,
    val osmId: Long? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
    val uuid: String = UUID.randomUUID().toString()
)

data class NewItemInput(
    val type: ItemType = ItemType.FOOD,
    val preparation: Preparation? = null,
    val description: String,
    val photoFileNames: List<String> = emptyList(),
    val uuid: String? = null
)

data class UpdateItemInput(
    val id: Long? = null,
    val type: ItemType = ItemType.FOOD,
    val preparation: Preparation? = null,
    val description: String,
    val photoFileNames: List<String> = emptyList(),
    val uuid: String? = null
)

data class UpdateEntryResult(val removedPhotoFileNames: List<String>)

/** An unsaved editor session for a [LogEntry]; [entryId] is null when creating a new entry. */
data class EntryDraft(
    val id: String,
    val entryId: Long?,
    val slot: EntrySlot? = null,
    val consumedAt: Instant,
    val initialConsumedAt: Instant,
    val location: EntryLocation? = null,
    val items: List<EntryDraftItem>
)

data class EntryDraftItem(
    val itemId: Long? = null,
    val type: ItemType = ItemType.FOOD,
    val preparation: Preparation? = null,
    val description: String = "",
    val photoFileNames: List<String> = emptyList()
)
