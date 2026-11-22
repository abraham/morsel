package fyi.morsel.data.osm

import java.time.Duration

/**
 * Looks up places from OpenStreetMap. Implementations must only be called on explicit user action, honor
 * [OsmSettings.offlineOnly], and apply [OsmPolicy]'s rate limit, timeouts, size cap, and User-Agent.
 */
interface OsmGeocodingClient {
    suspend fun search(request: OsmSearchRequest): OsmGeocodingResult

    suspend fun reverse(request: OsmReverseRequest): OsmGeocodingResult
}

sealed interface OsmGeocodingResult {
    /** For reverse lookups, [places] is empty when nothing is at that point. */
    data class Success(val places: List<OsmPlace>) : OsmGeocodingResult

    /** Offline-only mode is on, so no request was made. */
    data object Disabled : OsmGeocodingResult

    data class RateLimited(val retryAfter: Duration?) : OsmGeocodingResult

    data object NetworkError : OsmGeocodingResult

    data object InvalidResponse : OsmGeocodingResult
}
