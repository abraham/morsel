package fyi.morsel.data.osm

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Builds request URLs for a Nominatim-compatible geocoder at [baseUrl]. */
class NominatimEndpoint(baseUrl: String) {
    val baseUrl: String = requireHttpsUrl(baseUrl, allowQuery = false)

    fun searchUrl(request: OsmSearchRequest): String = buildString {
        append(baseUrl)
        append("/search?q=")
        append(URLEncoder.encode(request.query.trim(), StandardCharsets.UTF_8))
        append("&format=jsonv2&addressdetails=1&limit=")
        append(request.limit)
        request.viewbox?.let { box ->
            // Nominatim takes two opposite corners as lon,lat pairs; without bounded=1 it only biases results.
            append("&viewbox=")
            append(
                listOf(box.west, box.north, box.east, box.south)
                    .joinToString(",") { OsmCoordinate.formatDegrees(it, VIEWBOX_DECIMALS) }
            )
        }
    }

    fun reverseUrl(request: OsmReverseRequest): String {
        val decimals = request.precision.decimalPlaces
        val latitude = OsmCoordinate.formatDegrees(request.coordinate.latitude, decimals)
        val longitude = OsmCoordinate.formatDegrees(request.coordinate.longitude, decimals)
        return "$baseUrl/reverse?lat=$latitude&lon=$longitude&format=jsonv2&addressdetails=1&zoom=${request.zoom}"
    }

    private companion object {
        const val VIEWBOX_DECIMALS = 5
    }
}
