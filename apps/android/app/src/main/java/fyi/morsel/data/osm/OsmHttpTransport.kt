package fyi.morsel.data.osm

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class OsmHttpResponse(val statusCode: Int, val body: String?, val retryAfter: String?)

/** One blocking GET. [cancel] may be called from another thread to abort [execute] with an [IOException]. */
interface OsmHttpCall {
    /** Throws [OsmResponseException] if the body exceeds [OsmPolicy.MAX_RESPONSE_BYTES]. */
    fun execute(): OsmHttpResponse

    fun cancel()
}

fun interface OsmHttpTransport {
    fun newCall(url: String, headers: Map<String, String>): OsmHttpCall
}

/**
 * HTTPS transport on [HttpURLConnection]: no response cache, no cookies (Morsel never installs a
 * `CookieHandler` or `HttpResponseCache`), no redirects, bounded timeouts, and a capped body.
 */
class UrlConnectionOsmTransport internal constructor(private val openConnection: (URL) -> HttpURLConnection) :
    OsmHttpTransport {
    constructor() : this(::openHttpsConnection)

    override fun newCall(url: String, headers: Map<String, String>): OsmHttpCall =
        UrlConnectionCall(URI(url).toURL(), headers, openConnection)
}

private fun openHttpsConnection(url: URL): HttpURLConnection {
    if (!url.protocol.equals("https", ignoreCase = true)) throw IOException("Only HTTPS is allowed")
    return url.openConnection() as? HttpsURLConnection ?: throw IOException("Only HTTPS is allowed")
}

private class UrlConnectionCall(
    private val url: URL,
    private val headers: Map<String, String>,
    private val openConnection: (URL) -> HttpURLConnection
) : OsmHttpCall {
    @Volatile private var cancelled = false

    @Volatile private var connection: HttpURLConnection? = null

    override fun execute(): OsmHttpResponse {
        val conn = openConnection(url)
        connection = conn
        try {
            // Checked after publishing the connection so a concurrent cancel() either sees it or sets the flag first.
            if (cancelled) throw IOException("Canceled")
            conn.requestMethod = "GET"
            conn.connectTimeout = OsmPolicy.CONNECT_TIMEOUT.toMillis().toInt()
            conn.readTimeout = OsmPolicy.READ_TIMEOUT.toMillis().toInt()
            conn.useCaches = false
            // A redirect could leave the configured HTTPS host, so it's reported as a failure instead.
            conn.instanceFollowRedirects = false
            headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }

            val status = conn.responseCode
            if (cancelled) throw IOException("Canceled")
            // HttpURLConnection returns -1 when the server closes without a valid status line (including
            // when a concurrent disconnect() tears down the socket mid-read on JDK 21).
            if (status < 0) throw IOException("Invalid HTTP response")
            val retryAfter = conn.getHeaderField("Retry-After")
            if (status !in 200..299) return OsmHttpResponse(status, body = null, retryAfter = retryAfter)
            if (conn.contentLengthLong > OsmPolicy.MAX_RESPONSE_BYTES) {
                throw OsmResponseException("Response is too large")
            }
            val body = conn.inputStream.use { it.readCapped(OsmPolicy.MAX_RESPONSE_BYTES) }
            if (cancelled) throw IOException("Canceled")
            return OsmHttpResponse(status, body, retryAfter)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            // Concurrent disconnect() on HttpURLConnection can race with internal client state.
            if (cancelled) throw IOException("Canceled", e)
            throw e
        } finally {
            conn.disconnect()
        }
    }

    override fun cancel() {
        cancelled = true
        try {
            connection?.disconnect()
        } catch (_: Exception) {
            // Best-effort abort; execute() checks the cancelled flag as well.
        }
    }
}

private fun InputStream.readCapped(maxBytes: Int): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(BUFFER_BYTES)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        if (out.size() + read > maxBytes) throw OsmResponseException("Response is too large")
        out.write(buffer, 0, read)
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

private const val BUFFER_BYTES = 8 * 1024
