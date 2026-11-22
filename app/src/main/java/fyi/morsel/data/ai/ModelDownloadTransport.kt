package fyi.morsel.data.ai

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

class ModelDownloadResponse(
    val statusCode: Int,
    val contentLength: Long?,
    val body: InputStream?,
    private val closeable: AutoCloseable
) : AutoCloseable {
    override fun close() {
        body?.close()
        closeable.close()
    }
}

interface ModelDownloadTransport {
    suspend fun openStream(url: String, rangeStartByte: Long = 0L): ModelDownloadResponse
}

/**
 * HTTPS-only streaming transport for downloading pinned Gemma artifacts. Manually follows HTTPS
 * redirects (required for Hugging Face LFS CDN redirects), rejects any non-HTTPS redirect target,
 * disables caches/cookies, and disconnects promptly on coroutine cancellation.
 */
class UrlConnectionModelDownloadTransport(
    private val userAgent: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    private val requireHttps: Boolean = true
) : ModelDownloadTransport {
    override suspend fun openStream(url: String, rangeStartByte: Long): ModelDownloadResponse =
        withContext(ioDispatcher) {
            var currentUrl = validateUrl(url)
            var redirectCount = 0

            while (true) {
                currentCoroutineContext().ensureActive()
                val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    useCaches = false
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept-Encoding", "identity")
                    if (rangeStartByte > 0L) {
                        setRequestProperty("Range", "bytes=$rangeStartByte-")
                    }
                }

                val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        connection.disconnect()
                    }
                }

                try {
                    val statusCode = connection.responseCode
                    if (statusCode in REDIRECT_STATUS_CODES) {
                        val location = connection.getHeaderField("Location")
                            ?: throw IOException("Redirect response $statusCode missing Location header")
                        if (redirectCount >= maxRedirects) {
                            throw IOException("Too many redirects ($maxRedirects) while downloading model")
                        }
                        val resolved = URI(currentUrl).resolve(location).toString()
                        currentUrl = validateUrl(resolved)
                        redirectCount += 1
                        connection.disconnect()
                        cancelHandle.dispose()
                        continue
                    }

                    val contentLength = connection.contentLengthLong.takeIf { it >= 0L }
                    val stream = if (statusCode in SUCCESS_STATUS_CODES) connection.inputStream else null
                    return@withContext ModelDownloadResponse(
                        statusCode = statusCode,
                        contentLength = contentLength,
                        body = stream,
                        closeable = AutoCloseable {
                            cancelHandle.dispose()
                            connection.disconnect()
                        }
                    )
                } catch (e: CancellationException) {
                    cancelHandle.dispose()
                    connection.disconnect()
                    throw e
                } catch (e: Exception) {
                    cancelHandle.dispose()
                    connection.disconnect()
                    throw e
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }

    private fun validateUrl(rawUrl: String): String {
        val uri = try {
            URI(rawUrl)
        } catch (e: Exception) {
            throw IOException("Invalid model download URL", e)
        }
        val scheme = uri.scheme?.lowercase()
        if (requireHttps && scheme != "https") {
            throw IOException("Model downloads must use HTTPS (rejected scheme: $scheme)")
        }
        if (scheme != "https" && scheme != "http") {
            throw IOException("Unsupported URL scheme: $scheme")
        }
        if (uri.host.isNullOrBlank()) {
            throw IOException("Model download URL must include a host")
        }
        return uri.toString()
    }

    private companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val DEFAULT_MAX_REDIRECTS = 5
        val REDIRECT_STATUS_CODES = setOf(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307,
            308
        )
        val SUCCESS_STATUS_CODES = setOf(HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL)
    }
}
