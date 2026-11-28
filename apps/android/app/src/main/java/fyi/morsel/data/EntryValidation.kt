package fyi.morsel.data

import fyi.morsel.data.osm.OsmCoordinate
import java.util.UUID

internal data class ValidatedPlaceFields(
    val label: String,
    val address: String?,
    val latitude: Double?,
    val longitude: Double?,
    val osmType: OsmElementType?,
    val osmId: Long?
)

internal fun validateUuid(uuid: String): String {
    val trimmed = uuid.trim()
    require(trimmed.isNotEmpty()) { "UUID must not be blank" }
    return UUID.fromString(trimmed).toString()
}

internal fun validateLocation(location: EntryLocation): EntryLocation {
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

internal fun validatePlaceFields(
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
        require(OsmCoordinate.isValidLatitude(latitude)) {
            "Location latitude must be within -90..90 (got $latitude)"
        }
        require(OsmCoordinate.isValidLongitude(longitude)) {
            "Location longitude must be within -180..180 (got $longitude)"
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

internal fun toEntryLocation(
    label: String?,
    address: String?,
    latitude: Double?,
    longitude: Double?,
    osmType: String?,
    osmId: Long?,
    source: String?
): EntryLocation? {
    if (label == null) return null
    return EntryLocation(
        label = label,
        address = address,
        latitude = latitude,
        longitude = longitude,
        osmType = osmType?.let(OsmElementType::valueOf),
        osmId = osmId,
        source = source?.let(LocationSource::valueOf) ?: LocationSource.MANUAL
    )
}
