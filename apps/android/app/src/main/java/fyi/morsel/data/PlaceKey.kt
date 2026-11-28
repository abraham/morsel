package fyi.morsel.data

import java.util.Locale
import kotlin.math.roundToLong

/**
 * Identifies the same real-world place across item locations and saved places: by OSM element when known,
 * otherwise by case-insensitive label and coordinates rounded to ~1 m.
 */
sealed interface PlaceKey {
    data class Osm(val osmType: OsmElementType, val osmId: Long) : PlaceKey

    data class Labeled(val normalizedLabel: String, val roundedLatitude: Long?, val roundedLongitude: Long?) :
        PlaceKey

    companion object {
        private const val COORDINATE_SCALE = 100_000.0

        fun of(label: String, latitude: Double?, longitude: Double?, osmType: OsmElementType?, osmId: Long?): PlaceKey =
            if (osmType != null && osmId != null) {
                Osm(osmType, osmId)
            } else {
                Labeled(
                    normalizedLabel = label.trim().lowercase(Locale.ROOT),
                    roundedLatitude = latitude?.let { (it * COORDINATE_SCALE).roundToLong() },
                    roundedLongitude = longitude?.let { (it * COORDINATE_SCALE).roundToLong() }
                )
            }
    }
}

fun EntryLocation.placeKey(): PlaceKey = PlaceKey.of(label, latitude, longitude, osmType, osmId)

fun SavedPlace.placeKey(): PlaceKey = PlaceKey.of(label, latitude, longitude, osmType, osmId)

fun SavedPlace.toEntryLocation(): EntryLocation = EntryLocation(
    label = label,
    address = address,
    latitude = latitude,
    longitude = longitude,
    osmType = osmType,
    osmId = osmId,
    source = LocationSource.SAVED_PLACE
)
