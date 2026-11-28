package fyi.morsel.data.osm

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NominatimGeocodingClientTest {
    private val placeJson = """[{"osm_type":"node","osm_id":1,"lat":"45.5","lon":"-122.6","name":"Stumptown"}]"""
    private val responses = ArrayDeque<() -> OsmHttpResponse>()
    private val requests = ArrayList<Pair<String, Map<String, String>>>()
    private val requestTimes = ArrayList<Long>()
    private var settings = OsmSettings()

    @Test
    fun offlineOnly_returnsDisabledWithoutAnyRequest() = runTest {
        settings = OsmSettings(offlineOnly = true)
        val client = client()

        assertEquals(OsmGeocodingResult.Disabled, client.search(OsmSearchRequest("coffee")))
        assertEquals(
            OsmGeocodingResult.Disabled,
            client.reverse(OsmReverseRequest(OsmCoordinate(45.5, -122.6), LocationPrecision.FINE))
        )
        assertTrue(requests.isEmpty())
    }

    @Test
    fun search_usesConfiguredEndpointSendsPolicyHeadersAndParsesPlaces() = runTest {
        settings = OsmSettings(geocodingBaseUrl = "https://geo.example.org")
        responses += { OsmHttpResponse(200, placeJson, null) }

        val result = client(locale = Locale.CANADA_FRENCH).search(OsmSearchRequest("coffee"))

        assertEquals("Stumptown", (result as OsmGeocodingResult.Success).places.single().label)
        val (url, headers) = requests.single()
        assertTrue(url.startsWith("https://geo.example.org/search?q=coffee&"))
        assertEquals("Morsel/1.0 (https://morsel.fyi)", headers["User-Agent"])
        assertEquals("fr-CA", headers["Accept-Language"])
    }

    @Test
    fun requests_areSpacedAtLeastOneSecondApart() = runTest {
        repeat(3) { responses += { OsmHttpResponse(200, "[]", null) } }
        val client = client()

        repeat(3) { client.search(OsmSearchRequest("coffee")) }

        assertEquals(listOf(0L, 1_000L, 2_000L), requestTimes)
    }

    @Test
    fun rateLimit_refusesLocallyUntilRetryAfterPasses() = runTest {
        responses += { OsmHttpResponse(429, null, "30") }
        responses += { OsmHttpResponse(200, "[]", null) }
        val client = client()

        assertEquals(OsmGeocodingResult.RateLimited(Duration.ofSeconds(30)), client.search(OsmSearchRequest("a")))
        assertEquals(OsmGeocodingResult.RateLimited(Duration.ofSeconds(30)), client.search(OsmSearchRequest("b")))
        assertEquals(1, requests.size)

        advanceTimeBy(30_000)
        assertEquals(OsmGeocodingResult.Success(emptyList()), client.search(OsmSearchRequest("c")))
        assertEquals(2, requests.size)
    }

    @Test
    fun failures_mapToResultsInsteadOfThrowing() = runTest {
        responses += { throw IOException("offline") }
        responses += { OsmHttpResponse(500, null, null) }
        responses += { OsmHttpResponse(302, null, null) }
        responses += { OsmHttpResponse(200, "not json", null) }
        responses += { throw OsmResponseException("Response is too large") }
        val client = client()

        val results = List(5) { client.search(OsmSearchRequest("coffee")) }

        assertEquals(
            listOf(
                OsmGeocodingResult.NetworkError,
                OsmGeocodingResult.NetworkError,
                OsmGeocodingResult.NetworkError,
                OsmGeocodingResult.InvalidResponse,
                OsmGeocodingResult.InvalidResponse
            ),
            results
        )
    }

    @Test
    fun reverse_withNothingAtPointIsEmptySuccess() = runTest {
        responses += { OsmHttpResponse(200, """{"error":"Unable to geocode"}""", null) }

        val result = client().reverse(OsmReverseRequest(OsmCoordinate(0.0, 0.0), LocationPrecision.COARSE))

        assertEquals(OsmGeocodingResult.Success(emptyList()), result)
        assertTrue(requests.single().first.contains("zoom=14"))
    }

    @Test
    fun cancellingTheCaller_abortsTheBlockingRequest() = runBlocking {
        val started = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val transport = OsmHttpTransport { _, _ ->
            object : OsmHttpCall {
                override fun execute(): OsmHttpResponse {
                    started.countDown()
                    aborted.await(5, TimeUnit.SECONDS)
                    throw IOException("Canceled")
                }

                override fun cancel() = aborted.countDown()
            }
        }
        val client = NominatimGeocodingClient(transport, { OsmSettings() }, "Morsel/1.0 (https://morsel.fyi)")

        val job = launch(Dispatchers.Default) { client.search(OsmSearchRequest("coffee")) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(0L, aborted.count)
    }

    @Test
    fun parseRetryAfter_acceptsSecondsAndHttpDatesAndCapsHostileValues() {
        val now = Instant.parse("2026-11-21T12:00:00Z")

        assertEquals(Duration.ofSeconds(120), parseRetryAfter(" 120 ", now))
        assertEquals(Duration.ofSeconds(30), parseRetryAfter("Sat, 21 Nov 2026 12:00:30 GMT", now))
        assertEquals(Duration.ZERO, parseRetryAfter("Sat, 21 Nov 2026 11:00:00 GMT", now))
        assertEquals(NominatimGeocodingClient.MAX_BACKOFF, parseRetryAfter("99999999", now))
        assertNull(parseRetryAfter("-5", now))
        assertNull(parseRetryAfter("soon", now))
        assertNull(parseRetryAfter(null, now))
    }

    private fun TestScope.client(locale: Locale = Locale.US) = NominatimGeocodingClient(
        transport = { url, headers ->
            object : OsmHttpCall {
                override fun execute(): OsmHttpResponse {
                    requests += url to headers
                    requestTimes += testScheduler.currentTime
                    return responses.removeFirst()()
                }

                override fun cancel() = Unit
            }
        },
        settings = { settings },
        userAgent = OsmPolicy.userAgent("1.0"),
        locale = { locale },
        ioDispatcher = StandardTestDispatcher(testScheduler),
        elapsedMillis = { testScheduler.currentTime }
    )
}
