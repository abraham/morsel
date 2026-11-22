package fyi.morsel.data.osm

import fyi.morsel.data.ItemLocation
import fyi.morsel.data.LocationSource
import fyi.morsel.data.OsmElementType
import java.util.Locale

/** A geocoder result distilled to what Morsel shows and stores: a short label and a compact address. */
data class OsmPlace(
    val label: String,
    val address: String?,
    val coordinate: OsmCoordinate,
    val osmType: OsmElementType,
    val osmId: Long
) {
    init {
        require(label.isNotBlank()) { "Place label must not be blank" }
        require(osmId > 0L) { "OSM id must be positive (got $osmId)" }
    }

    /** Snapshot for an item; [source] is [LocationSource.OSM_MAP_PIN] when this came from reverse geocoding a pin. */
    fun toItemLocation(source: LocationSource = LocationSource.OSM_SEARCH): ItemLocation = ItemLocation(
        label = label,
        address = address,
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        osmType = osmType,
        osmId = osmId,
        source = source
    )

    companion object {
        const val MAX_LABEL_LENGTH = 120
        const val MAX_ADDRESS_LENGTH = 200
    }
}

/** Accepts Nominatim (`node`/`way`/`relation`) and Photon (`N`/`W`/`R`) spellings. */
fun parseOsmElementType(raw: String): OsmElementType? = when (raw.trim().lowercase(Locale.ROOT)) {
    "node", "n" -> OsmElementType.NODE
    "way", "w" -> OsmElementType.WAY
    "relation", "r" -> OsmElementType.RELATION
    else -> null
}
