package fyi.morsel.data.osm

/** A map viewport used to bias search results; it doesn't exclude results outside it. */
data class OsmBoundingBox(val west: Double, val south: Double, val east: Double, val north: Double) {
    init {
        require(OsmCoordinate.isValidLongitude(west) && OsmCoordinate.isValidLongitude(east)) {
            "Bounding box longitudes must be within -180..180"
        }
        require(OsmCoordinate.isValidLatitude(south) && OsmCoordinate.isValidLatitude(north)) {
            "Bounding box latitudes must be within -90..90"
        }
        // Viewports crossing the antimeridian aren't supported; callers search without a bias instead.
        require(west < east) { "Bounding box west ($west) must be less than east ($east)" }
        require(south < north) { "Bounding box south ($south) must be less than north ($north)" }
    }
}

data class OsmSearchRequest(val query: String, val limit: Int = DEFAULT_LIMIT, val viewbox: OsmBoundingBox? = null) {
    init {
        require(query.isNotBlank()) { "Search query must not be blank" }
        require(query.trim().length <= MAX_QUERY_LENGTH) { "Search query must be at most $MAX_QUERY_LENGTH characters" }
        require(limit in 1..MAX_LIMIT) { "Search limit must be within 1..$MAX_LIMIT (got $limit)" }
    }

    companion object {
        const val DEFAULT_LIMIT = 10
        const val MAX_LIMIT = 40
        const val MAX_QUERY_LENGTH = 200
    }
}

/** [coordinate] is rounded to [precision] when the request URL is built, before it leaves the device. */
data class OsmReverseRequest(val coordinate: OsmCoordinate, val precision: LocationPrecision) {
    val zoom: Int get() = precision.reverseZoom
}
