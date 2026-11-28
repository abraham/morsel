package fyi.morsel.data.location

import fyi.morsel.data.osm.NominatimGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingResult
import fyi.morsel.data.osm.OsmHttpCall
import fyi.morsel.data.osm.OsmHttpResponse
import fyi.morsel.data.osm.OsmHttpTransport
import fyi.morsel.data.osm.OsmSearchRequest
import fyi.morsel.data.osm.OsmSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationPreferencesStoreTest {
    @Test
    fun inMemoryStore_validatesHttpsUrlsTogglesOfflineAndResetsCleanly() = runTest {
        val store = InMemoryLocationPreferencesStore()
        assertEquals(OsmSettings(), store.getSettings())
        assertFalse(store.settings.value.offlineOnly)
        assertEquals(OsmSettings.DEFAULT_GEOCODING_BASE_URL, store.settings.value.geocodingBaseUrl)

        val offline = store.setOfflineOnly(true)
        assertTrue(offline.offlineOnly)
        assertTrue(store.settings.value.offlineOnly)

        val custom = store.setGeocodingBaseUrl("https://maps.example.org/nominatim/")
        assertEquals("https://maps.example.org/nominatim", custom.geocodingBaseUrl)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                store.setGeocodingBaseUrl("http://insecure.example.org")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                store.setGeocodingBaseUrl("https://user:pass@maps.example.org")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                store.setGeocodingBaseUrl("https://maps.example.org/search?q=1")
            }
        }

        val resetUrl = store.resetGeocodingBaseUrl()
        assertEquals(OsmSettings.DEFAULT_GEOCODING_BASE_URL, resetUrl.geocodingBaseUrl)
        assertTrue(resetUrl.offlineOnly)

        val cleared = store.clear()
        assertEquals(OsmSettings(), cleared)
    }

    @Test
    fun nominatimClient_blocksRequestsWhenLocationPreferencesSetOfflineOnly() = runTest {
        val store = InMemoryLocationPreferencesStore()
        var networkCalls = 0
        val transport = OsmHttpTransport { _, _ ->
            networkCalls += 1
            object : OsmHttpCall {
                override fun execute(): OsmHttpResponse = OsmHttpResponse(200, "[]", null)
                override fun cancel() = Unit
            }
        }
        val client = NominatimGeocodingClient(
            transport = transport,
            settings = { store.getSettings() },
            userAgent = "Morsel/0.1.0 (https://morsel.fyi)"
        )

        store.setOfflineOnly(true)
        assertEquals(OsmGeocodingResult.Disabled, client.search(OsmSearchRequest("coffee")))
        assertEquals(0, networkCalls)

        store.setOfflineOnly(false)
        assertEquals(OsmGeocodingResult.Success(emptyList()), client.search(OsmSearchRequest("coffee")))
        assertEquals(1, networkCalls)
    }
}
