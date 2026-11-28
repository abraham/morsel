package fyi.morsel.data.osm

import fyi.morsel.data.LocationSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NominatimEndpointTest {
    @Test
    fun endpoint_rejectsAnythingButPlainHttpsUrls() {
        listOf(
            "http://nominatim.example.org",
            "ftp://nominatim.example.org",
            "https://",
            "https://user:secret@nominatim.example.org",
            "https://nominatim.example.org/path?key=1",
            "https://nominatim.example.org/#frag",
            "not a url"
        ).forEach { url ->
            assertThrows("Expected rejection for $url", IllegalArgumentException::class.java) {
                NominatimEndpoint(url)
            }
        }
    }

    @Test
    fun searchUrl_encodesQueryAndBiasesTowardViewbox() {
        val endpoint = NominatimEndpoint("https://nominatim.example.org/")

        val url = endpoint.searchUrl(
            OsmSearchRequest(
                query = "  Café & Bar ",
                limit = 5,
                viewbox = OsmBoundingBox(west = -122.5, south = 37.7, east = -122.3, north = 37.8)
            )
        )

        assertEquals(
            "https://nominatim.example.org/search?q=Caf%C3%A9+%26+Bar&format=jsonv2&addressdetails=1&limit=5" +
                "&viewbox=-122.5,37.8,-122.3,37.7",
            url
        )
    }

    @Test
    fun reverseUrl_roundsCoordinatesAndZoomToLocationPrecision() {
        val endpoint = NominatimEndpoint(OsmSettings.DEFAULT_GEOCODING_BASE_URL)
        val coordinate = OsmCoordinate(37.7564512, -122.4214289)

        assertEquals(
            "https://nominatim.openstreetmap.org/reverse?lat=37.75645&lon=-122.42143&format=jsonv2" +
                "&addressdetails=1&zoom=18",
            endpoint.reverseUrl(OsmReverseRequest(coordinate, LocationPrecision.FINE))
        )
        assertEquals(
            "https://nominatim.openstreetmap.org/reverse?lat=37.7565&lon=-122.4214&format=jsonv2" +
                "&addressdetails=1&zoom=14",
            endpoint.reverseUrl(OsmReverseRequest(coordinate, LocationPrecision.COARSE))
        )
        assertEquals(OsmCoordinate(37.7565, -122.4214), coordinate.rounded(LocationPrecision.COARSE))
    }

    @Test
    fun requests_rejectInvalidInput() {
        listOf(
            { OsmSearchRequest(query = "   ") },
            { OsmSearchRequest(query = "x".repeat(OsmSearchRequest.MAX_QUERY_LENGTH + 1)) },
            { OsmSearchRequest(query = "cafe", limit = 0) },
            { OsmSearchRequest(query = "cafe", limit = OsmSearchRequest.MAX_LIMIT + 1) },
            { OsmBoundingBox(west = 10.0, south = 0.0, east = -10.0, north = 1.0) },
            { OsmBoundingBox(west = 0.0, south = 5.0, east = 1.0, north = 5.0) },
            { OsmCoordinate(90.5, 0.0) },
            { OsmCoordinate(0.0, Double.POSITIVE_INFINITY) }
        ).forEach { build -> assertThrows(IllegalArgumentException::class.java) { build() } }
    }

    @Test
    fun droppedPin_withoutLabelUsesFormattedCoordinates() {
        val location = OsmCoordinate(37.7749, -122.4194).toPinLocation(label = "  ")

        assertEquals("37.7749, -122.4194", location.label)
        assertEquals(LocationSource.OSM_MAP_PIN, location.source)
    }

    @Test
    fun userAgent_identifiesAppVersionOnly() {
        assertEquals("Morsel/0.1.0 (https://morsel.fyi)", OsmPolicy.userAgent("0.1.0"))
        assertThrows(IllegalArgumentException::class.java) { OsmPolicy.userAgent("0.1 beta") }
    }
}
