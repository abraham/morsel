package fyi.morsel.data.osm

import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [OsmGeocodingClient] for Nominatim-compatible geocoders.
 *
 * Requests run one at a time at least [OsmPolicy.MIN_REQUEST_INTERVAL] apart. After a `429`/`503`, requests
 * are refused locally until `Retry-After` passes. Cancelling the calling coroutine aborts the connection, so
 * callers should cancel a superseded search (e.g. with `collectLatest`) rather than letting it finish.
 */
class NominatimGeocodingClient(
    private val transport: OsmHttpTransport,
    private val settings: suspend () -> OsmSettings,
    private val userAgent: String,
    private val locale: () -> Locale = { Locale.getDefault() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = Clock.systemUTC(),
    // Monotonic, so changing the device clock can't skip the rate limit.
    private val elapsedMillis: () -> Long = { System.nanoTime() / NANOS_PER_MILLI }
) : OsmGeocodingClient {
    private val requestMutex = Mutex()
    private var lastRequestAtMillis: Long? = null
    private var blockedUntilMillis: Long? = null

    override suspend fun search(request: OsmSearchRequest): OsmGeocodingResult =
        execute(buildUrl = { it.searchUrl(request) }, parse = NominatimParser::parseSearch)

    override suspend fun reverse(request: OsmReverseRequest): OsmGeocodingResult =
        execute(buildUrl = { it.reverseUrl(request) }, parse = { listOfNotNull(NominatimParser.parseReverse(it)) })

    private suspend fun execute(
        buildUrl: (NominatimEndpoint) -> String,
        parse: (String) -> List<OsmPlace>
    ): OsmGeocodingResult {
        if (settings().offlineOnly) return OsmGeocodingResult.Disabled
        return requestMutex.withLock {
            remainingBackoff()?.let { return@withLock OsmGeocodingResult.RateLimited(it) }
            lastRequestAtMillis?.let { last ->
                val wait = last + OsmPolicy.MIN_REQUEST_INTERVAL.toMillis() - elapsedMillis()
                if (wait > 0) delay(wait)
            }
            // The user may have switched to offline-only while this request waited its turn.
            val current = settings()
            if (current.offlineOnly) return@withLock OsmGeocodingResult.Disabled

            lastRequestAtMillis = elapsedMillis()
            val headers = mapOf(
                "User-Agent" to userAgent,
                "Accept" to "application/json",
                "Accept-Language" to OsmPolicy.acceptLanguage(locale())
            )
            try {
                send(buildUrl(current.geocodingEndpoint), headers, parse)
            } catch (_: OsmResponseException) {
                OsmGeocodingResult.InvalidResponse
            } catch (_: IOException) {
                // An aborted connection surfaces as an IOException; report the cancellation instead.
                currentCoroutineContext().ensureActive()
                OsmGeocodingResult.NetworkError
            }
        }
    }

    private suspend fun send(
        url: String,
        headers: Map<String, String>,
        parse: (String) -> List<OsmPlace>
    ): OsmGeocodingResult = withContext(ioDispatcher) {
        val call = transport.newCall(url, headers)
        val response = coroutineScope {
            // Blocking I/O can't see coroutine cancellation, so a watcher aborts the connection instead.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute()
            } finally {
                watcher.cancel()
            }
        }

        when (response.statusCode) {
            in 200..299 -> {
                val body = response.body ?: return@withContext OsmGeocodingResult.InvalidResponse
                OsmGeocodingResult.Success(parse(body))
            }

            HTTP_TOO_MANY_REQUESTS, HTTP_SERVICE_UNAVAILABLE -> {
                val backoff = parseRetryAfter(response.retryAfter, clock.instant()) ?: DEFAULT_BACKOFF
                blockedUntilMillis = elapsedMillis() + backoff.toMillis()
                OsmGeocodingResult.RateLimited(backoff)
            }

            else -> OsmGeocodingResult.NetworkError
        }
    }

    private fun remainingBackoff(): Duration? {
        val blockedUntil = blockedUntilMillis ?: return null
        val remaining = blockedUntil - elapsedMillis()
        if (remaining > 0) return Duration.ofMillis(remaining)
        blockedUntilMillis = null
        return null
    }

    companion object {
        /** Used when a rate-limit response has no usable `Retry-After`. */
        val DEFAULT_BACKOFF: Duration = Duration.ofSeconds(30)

        /** Caps a hostile or misconfigured `Retry-After` so lookups can't be disabled indefinitely. */
        val MAX_BACKOFF: Duration = Duration.ofHours(1)

        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVICE_UNAVAILABLE = 503
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** Parses `Retry-After` as delay seconds or an HTTP date, capped to [NominatimGeocodingClient.MAX_BACKOFF]. */
internal fun parseRetryAfter(value: String?, now: Instant): Duration? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val delay = text.toLongOrNull()?.let { seconds -> if (seconds >= 0) Duration.ofSeconds(seconds) else null }
        ?: try {
            Duration.between(now, ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
        } catch (_: DateTimeParseException) {
            null
        }
        ?: return null
    return delay.coerceIn(Duration.ZERO, NominatimGeocodingClient.MAX_BACKOFF)
}
