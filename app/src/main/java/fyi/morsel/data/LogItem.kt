package fyi.morsel.data

import androidx.annotation.Keep
import java.time.Instant

@Keep
enum class ItemType {
    FOOD,
    DRINK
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

data class ItemLocation(
    val label: String,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val osmType: OsmElementType? = null,
    val osmId: Long? = null,
    val source: LocationSource
)

data class LogItem(
    val id: Long,
    val uuid: String,
    val type: ItemType,
    val description: String,
    val consumedAt: Instant,
    val location: ItemLocation? = null,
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

data class UpdateItemResult(val removedPhotoFileNames: List<String>)

/** An unsaved editor session; [itemId] is null when creating a new item. */
data class ItemDraft(
    val id: String,
    val itemId: Long?,
    val type: ItemType = ItemType.FOOD,
    val description: String,
    val consumedAt: Instant,
    val initialConsumedAt: Instant,
    val location: ItemLocation? = null
)
