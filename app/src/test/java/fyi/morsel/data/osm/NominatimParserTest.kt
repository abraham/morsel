package fyi.morsel.data.osm

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.LocationSource
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.RecordingTransactionRunner
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NominatimParserTest {
    @Test
    fun parseSearch_distillsLabelsAndCompactAddressesAndDropsDuplicates() {
        val body = """
            [
              {
                "place_id": 1, "osm_type": "node", "osm_id": 123, "lat": "37.7564500", "lon": "-122.4214200",
                "name": "Ritual Coffee Roasters",
                "display_name": "Ritual Coffee Roasters, 1026, Valencia Street, Mission District, San Francisco, California, United States",
                "address": {
                  "amenity": "Ritual Coffee Roasters", "house_number": "1026", "road": "Valencia Street",
                  "neighbourhood": "Mission District", "city": "San Francisco", "state": "California",
                  "country": "United States"
                }
              },
              {
                "osm_type": "way", "osm_id": "456", "lat": "39.1", "lon": "-96.5", "name": "",
                "address": { "house_number": "10", "road": "Main St", "town": "Smallville", "state": "Kansas" }
              },
              { "osm_type": "node", "osm_id": 123, "lat": "37.75645", "lon": "-122.42142", "name": "Ritual again" }
            ]
        """.trimIndent()

        val places = NominatimParser.parseSearch(body)

        assertEquals(
            listOf(
                OsmPlace(
                    label = "Ritual Coffee Roasters",
                    address = "1026 Valencia Street, Mission District, San Francisco",
                    coordinate = OsmCoordinate(37.75645, -122.42142),
                    osmType = OsmElementType.NODE,
                    osmId = 123L
                ),
                OsmPlace(
                    label = "10 Main St",
                    address = "Smallville",
                    coordinate = OsmCoordinate(39.1, -96.5),
                    osmType = OsmElementType.WAY,
                    osmId = 456L
                )
            ),
            places
        )
    }

    @Test
    fun parseSearch_skipsMalformedResultsInsteadOfFailingTheResponse() {
        val body = """
            [
              "not an object",
              { "osm_type": "area", "osm_id": 1, "lat": "1", "lon": "1", "name": "Bad type" },
              { "osm_type": "node", "osm_id": -5, "lat": "1", "lon": "1", "name": "Bad id" },
              { "osm_type": "node", "osm_id": 2, "lat": "91", "lon": "1", "name": "Bad latitude" },
              { "osm_type": "node", "osm_id": 3, "lat": "NaN", "lon": "1", "name": "NaN latitude" },
              { "osm_type": "node", "osm_id": 4, "lat": "1", "name": "Missing longitude" },
              { "osm_type": "node", "osm_id": 5, "lat": "1", "lon": "1", "name": {"nested": true} },
              { "osm_type": "R", "osm_id": 6, "lat": 48.8566, "lon": 2.3522, "display_name": "Paris, Île-de-France, France" }
            ]
        """.trimIndent()

        val places = NominatimParser.parseSearch(body)

        // Only the Photon-style relation survives; its label is the first display_name segment, not all of it.
        val place = places.single()
        assertEquals(OsmElementType.RELATION, place.osmType)
        assertEquals("Paris", place.label)
        assertNull(place.address)
    }

    @Test
    fun parse_rejectsWrongShapesInvalidJsonAndOversizedBodies() {
        listOf("{}", "not json", "[" + " ".repeat(OsmPolicy.MAX_RESPONSE_BYTES) + "]").forEach { body ->
            assertThrows(OsmResponseException::class.java) { NominatimParser.parseSearch(body) }
        }
        assertThrows(OsmResponseException::class.java) { NominatimParser.parseReverse("[]") }
    }

    @Test
    fun parseReverse_returnsNullWhenNothingIsThereAndTruncatesHostileLabels() {
        assertNull(NominatimParser.parseReverse("""{"error":"Unable to geocode"}"""))

        val longName = "A".repeat(OsmPlace.MAX_LABEL_LENGTH - 1) + "\uD83C\uDF75" + "tail"
        val place = NominatimParser.parseReverse(
            """{"osm_type":"way","osm_id":9,"lat":"40.7","lon":"-74.0","name":"$longName"}"""
        )!!

        // The emoji straddles the limit, so it's dropped whole rather than split into a lone surrogate.
        assertEquals("A".repeat(OsmPlace.MAX_LABEL_LENGTH - 1), place.label)
    }

    @Test
    fun parsedPlace_isAcceptedByRepositoryAsEntryLocation() = runTest {
        val repository = EntryRepository(
            FakeEntryDao(),
            RecordingTransactionRunner(),
            MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        )
        val place = NominatimParser.parseSearch(
            """[{"osm_type":"node","osm_id":7,"lat":"51.5","lon":"-0.12","name":"Monmouth Coffee"}]"""
        ).single()

        val entryId = repository.createEntry(
            location = place.toEntryLocation(LocationSource.OSM_MAP_PIN),
            items = listOf(NewItemInput(description = "Flat white"))
        )

        val saved = repository.getEntry(entryId)!!.location!!
        assertEquals("Monmouth Coffee", saved.label)
        assertEquals(LocationSource.OSM_MAP_PIN, saved.source)
        assertEquals(OsmElementType.NODE to 7L, saved.osmType to saved.osmId)
        assertTrue(saved.latitude == 51.5 && saved.longitude == -0.12)
    }
}
