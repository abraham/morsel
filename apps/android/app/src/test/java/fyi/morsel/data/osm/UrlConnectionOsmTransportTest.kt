package fyi.morsel.data.osm

import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlConnectionOsmTransportTest {
    // HTTPS is enforced by the default connection factory; tests swap it to reach a loopback HTTP server.
    private val transport = UrlConnectionOsmTransport { url -> url.openConnection() as HttpURLConnection }

    @Test
    fun defaultTransport_refusesPlainHttpWithoutConnecting() {
        assertThrows(IOException::class.java) {
            UrlConnectionOsmTransport().newCall("http://127.0.0.1:9/search", emptyMap()).execute()
        }
    }

    @Test
    fun execute_sendsHeadersAndDecodesUtf8Body() {
        val body = """[{"name":"Café"}]""".toByteArray(Charsets.UTF_8)
        LoopbackServer(response(200, body)).use { server ->
            val response = transport
                .newCall(server.url("/search"), mapOf("User-Agent" to "Morsel/1.0 (https://morsel.fyi)"))
                .execute()

            assertEquals(OsmHttpResponse(200, """[{"name":"Café"}]""", null), response)
            val request = server.request.get(5, TimeUnit.SECONDS)
            assertTrue(request.startsWith("GET /search "))
            assertTrue(request.contains("User-Agent: Morsel/1.0 (https://morsel.fyi)", ignoreCase = true))
            assertFalse(request.contains("Cookie:", ignoreCase = true))
        }
    }

    @Test
    fun execute_reportsRedirectsAndRateLimitsWithoutFollowingOrReadingBodies() {
        LoopbackServer(response(302, ByteArray(0), "Location: http://elsewhere.example/")).use { server ->
            assertEquals(OsmHttpResponse(302, null, null), transport.newCall(server.url("/"), emptyMap()).execute())
        }
        LoopbackServer(response(429, "slow down".toByteArray(), "Retry-After: 30")).use { server ->
            assertEquals(OsmHttpResponse(429, null, "30"), transport.newCall(server.url("/"), emptyMap()).execute())
        }
    }

    @Test
    fun execute_rejectsBodiesOverTheCapEvenWithoutContentLength() {
        val oversized = ByteArray(OsmPolicy.MAX_RESPONSE_BYTES + 1) { '['.code.toByte() }
        LoopbackServer(response(200, oversized, includeLength = false)).use { server ->
            assertThrows(OsmResponseException::class.java) {
                transport.newCall(server.url("/"), emptyMap()).execute()
            }
        }
    }

    @Test
    fun cancel_abortsARequestThatIsWaitingOnTheServer() {
        LoopbackServer(response = null).use { server ->
            val call = transport.newCall(server.url("/"), emptyMap())
            val failure = CompletableFuture<Throwable?>()
            thread { failure.complete(runCatching { call.execute() }.exceptionOrNull()) }
            server.request.get(5, TimeUnit.SECONDS)

            call.cancel()

            // Well under the 10 s read timeout, so the abort came from cancel().
            val thrown = failure.get(3, TimeUnit.SECONDS)
            assertTrue("Expected IOException, got $thrown", thrown is IOException)
        }
    }

    @Test
    fun execute_throwsIOExceptionWhenServerClosesWithoutHttpResponse() {
        LoopbackServer(response = ByteArray(0)).use { server ->
            assertThrows(IOException::class.java) {
                transport.newCall(server.url("/"), emptyMap()).execute()
            }
        }
    }

    private fun response(
        status: Int,
        body: ByteArray,
        extraHeader: String? = null,
        includeLength: Boolean = true
    ): ByteArray {
        val head = buildString {
            append("HTTP/1.1 $status Status\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            if (includeLength) append("Content-Length: ${body.size}\r\n")
            extraHeader?.let { append(it).append("\r\n") }
            append("Connection: close\r\n\r\n")
        }
        return head.toByteArray(Charsets.US_ASCII) + body
    }
}

/** Accepts one connection, records its request head, then replies with [response] or, if null, never replies. */
private class LoopbackServer(private val response: ByteArray?) : Closeable {
    private val socket = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val port = socket.localPort
    private val done = CountDownLatch(1)
    val request = CompletableFuture<String>()

    init {
        thread(isDaemon = true) {
            runCatching {
                socket.accept().use { client ->
                    // Stop listening so the JDK's silent one-time GET retry fails fast instead of queueing.
                    socket.close()
                    val input = client.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) {
                        val next = input.read()
                        if (next < 0) break
                        head.append(next.toChar())
                    }
                    request.complete(head.toString())
                    if (response != null) {
                        client.getOutputStream().apply {
                            write(response)
                            flush()
                        }
                    } else {
                        // Hold the connection open until the client gives up.
                        while (input.read() >= 0) {
                            // Drain until EOF.
                        }
                    }
                }
            }
            done.countDown()
        }
    }

    fun url(path: String) = "http://${InetAddress.getLoopbackAddress().hostAddress}:$port$path"

    override fun close() {
        socket.close()
        done.await(5, TimeUnit.SECONDS)
    }
}
