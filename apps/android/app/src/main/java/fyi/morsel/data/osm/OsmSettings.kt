package fyi.morsel.data.osm

import java.net.URI
import java.net.URISyntaxException
import java.time.Duration
import java.util.Locale

/** Map style source for the location picker's map. */
data class OsmTileConfig(val styleUrl: String = DEFAULT_STYLE_URL) {
    init {
        requireHttpsUrl(styleUrl, allowQuery = true)
    }

    companion object {
        // OpenFreeMap serves OSM vector tiles to apps without the tile.openstreetmap.org usage limits.
        const val DEFAULT_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    }
}

/** User-controlled OSM settings. [offlineOnly] blocks every geocoding and tile request. */
data class OsmSettings(
    val offlineOnly: Boolean = false,
    val geocodingBaseUrl: String = DEFAULT_GEOCODING_BASE_URL,
    val tileConfig: OsmTileConfig = OsmTileConfig()
) {
    val geocodingEndpoint: NominatimEndpoint = NominatimEndpoint(geocodingBaseUrl)

    companion object {
        const val DEFAULT_GEOCODING_BASE_URL = "https://nominatim.openstreetmap.org"
    }
}

/** Limits every OSM client must apply, from the OSMF usage policies and Morsel's privacy spec. */
object OsmPolicy {
    const val ATTRIBUTION = "© OpenStreetMap contributors"
    const val COPYRIGHT_URL = "https://www.openstreetmap.org/copyright"

    /** Public Nominatim allows at most one request per second. */
    val MIN_REQUEST_INTERVAL: Duration = Duration.ofSeconds(1)
    val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
    val READ_TIMEOUT: Duration = Duration.ofSeconds(10)
    const val MAX_RESPONSE_BYTES = 1 shl 20

    /** Identifies the app, not the user or device, as the OSMF usage policy requires. */
    fun userAgent(versionName: String): String {
        require(versionName.isNotBlank() && versionName.none { it.isWhitespace() || it.isISOControl() }) {
            "Version name must be a single non-blank token"
        }
        return "Morsel/$versionName (https://morsel.fyi)"
    }

    fun acceptLanguage(locale: Locale): String = locale.toLanguageTag()
}

/** Returns [url] without a trailing slash, or throws if it isn't a plain HTTPS URL. */
internal fun requireHttpsUrl(url: String, allowQuery: Boolean): String {
    val uri = try {
        URI(url.trim())
    } catch (e: URISyntaxException) {
        throw IllegalArgumentException("Invalid URL", e)
    }
    require(uri.scheme.equals("https", ignoreCase = true)) { "URL must use https" }
    require(!uri.host.isNullOrBlank()) { "URL must have a host" }
    require(uri.rawUserInfo == null) { "URL must not contain credentials" }
    require(uri.rawFragment == null) { "URL must not contain a fragment" }
    require(allowQuery || uri.rawQuery == null) { "URL must not contain a query" }
    return uri.toString().trimEnd('/')
}
