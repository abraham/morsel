package fyi.morsel.data

import androidx.annotation.Keep
import java.time.Instant

@Keep
enum class EntrySlot {
    BREAKFAST,
    MORNING_SNACK,
    LUNCH,
    AFTERNOON_SNACK,
    DINNER
}

@Keep
enum class ItemType {
    FOOD,
    DRINK
}

@Keep
enum class Origin {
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
    val origin: Origin? = null,
    val description: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val photos: List<ItemPhoto>
)

data class ItemPhoto(val id: Long, val itemId: Long, val fileName: String, val position: Int, val createdAt: Instant)

data class SavedPlace(
    val id: Long,
    val label: String,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val osmType: OsmElementType? = null,
    val osmId: Long? = null,
    val createdAt: Instant,
    val updatedAt: Instant
)

data class NewItemInput(
    val type: ItemType = ItemType.FOOD,
    val origin: Origin? = null,
    val description: String,
    val photoFileNames: List<String> = emptyList(),
    val uuid: String? = null
)

data class UpdateItemInput(
    val id: Long? = null,
    val type: ItemType = ItemType.FOOD,
    val origin: Origin? = null,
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
    val origin: Origin? = null,
    val description: String = "",
    val photoFileNames: List<String> = emptyList()
)
