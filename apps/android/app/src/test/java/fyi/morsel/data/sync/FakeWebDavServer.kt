package fyi.morsel.data.sync

import java.net.InetAddress
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer

/**
 * Self-contained fake RFC 4918 WebDAV server running over real TLS 1.2/1.3 via OkHttp's [MockWebServer],
 * used by [WebDavSyncStorageContractTest] and [WebDavTransportTest] (specs/device-sync.md Phase 3.7).
 */
class FakeWebDavServer(private val rootPrefix: String = "/dav/morsel") : AutoCloseable {

    data class StoredEntry(val bytes: ByteArray, val etag: String, val lastModifiedEpochMs: Long)

    data class ObservedRequest(
        val method: String,
        val path: String,
        val authorization: String?,
        val depth: String?,
        val ifNoneMatch: String?
    )

    private val lock = Any()
    private val files = LinkedHashMap<String, StoredEntry>()
    private val collections = LinkedHashSet<String>().apply { add("") }
    private var etagSeq = 1L

    val requests = CopyOnWriteArrayList<ObservedRequest>()

    @Volatile
    var serverDateEpochMs: Long = 1_750_000_000_000L

    @Volatile
    var existingCollectionMkcolStatus: Int = 405

    @Volatile
    var requiredAuthorization: String? = null

    @Volatile
    var readOnly: Boolean = false

    @Volatile
    var customHandler: ((RecordedRequest) -> MockResponse?)? = null

    private val localhostCertificate: HeldCertificate = HeldCertificate.Builder()
        .addSubjectAlternativeName(InetAddress.getByName("127.0.0.1").canonicalHostName)
        .addSubjectAlternativeName("localhost")
        .addSubjectAlternativeName("127.0.0.1")
        .build()

    private val serverCertificates: HandshakeCertificates = HandshakeCertificates.Builder()
        .heldCertificate(localhostCertificate)
        .build()

    private val clientCertificates: HandshakeCertificates = HandshakeCertificates.Builder()
        .addTrustedCertificate(localhostCertificate.certificate)
        .build()

    val server: MockWebServer = MockWebServer()

    fun start() {
        server.useHttps(serverCertificates.sslSocketFactory())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handle(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val baseUrl: String
        get() = "https://127.0.0.1:${server.port}$rootPrefix/"

    fun trustedHttpClient(): OkHttpClient = WebDavSyncStorage.createDefaultHttpClient()
        .newBuilder()
        .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
        .build()

    fun createStorage(username: String = "abraham", passwordOrToken: String = "secret"): WebDavSyncStorage {
        val creds = SyncWebDavCredentials.fromStrings(baseUrl, username, passwordOrToken)
        return creds.use { WebDavSyncStorage.create(it, client = trustedHttpClient()) }
    }

    fun clearRequests() {
        requests.clear()
    }

    fun requestCount(method: String, pathSuffix: String? = null): Int = requests.count {
        it.method == method && (pathSuffix == null || it.path.endsWith(pathSuffix))
    }

    override fun close() {
        server.close()
    }

    private fun handle(request: RecordedRequest): MockResponse {
        val method = request.method
        val path = request.target
        requests += ObservedRequest(
            method = method,
            path = path,
            authorization = request.headers["Authorization"],
            depth = request.headers["Depth"],
            ifNoneMatch = request.headers["If-None-Match"]
        )

        customHandler?.invoke(request)?.let { return it }

        val dateHeader = formatHttpDate(serverDateEpochMs)
        val expectedAuth = requiredAuthorization
        if (expectedAuth != null && request.headers["Authorization"] != expectedAuth) {
            return MockResponse.Builder()
                .code(401)
                .addHeader("Date", dateHeader)
                .addHeader("WWW-Authenticate", "Basic realm=\"morsel\"")
                .build()
        }

        val normalizedRoot = rootPrefix.trimEnd('/')
        val cleanPath = path.substringBefore('?')
        if (cleanPath != normalizedRoot && !cleanPath.startsWith("$normalizedRoot/")) {
            return MockResponse.Builder().code(404).addHeader("Date", dateHeader).build()
        }
        val relPath = cleanPath.removePrefix(normalizedRoot).trim('/')

        return when (method) {
            "OPTIONS" -> MockResponse.Builder()
                .code(200)
                .addHeader("Date", dateHeader)
                .addHeader("DAV", "1, 2")
                .addHeader("Allow", "OPTIONS, PROPFIND, MKCOL, GET, HEAD, PUT, DELETE")
                .build()

            "MKCOL" -> handleMkcol(relPath, dateHeader)

            "GET" -> handleGet(relPath, dateHeader, includeBody = true)

            "HEAD" -> handleGet(relPath, dateHeader, includeBody = false)

            "PUT" -> handlePut(relPath, request, dateHeader)

            "DELETE" -> handleDelete(relPath, dateHeader)

            "PROPFIND" -> handlePropfind(relPath, dateHeader)

            else -> MockResponse.Builder().code(405).addHeader("Date", dateHeader).build()
        }
    }

    private fun handleMkcol(relPath: String, dateHeader: String): MockResponse {
        if (readOnly) {
            return MockResponse.Builder().code(403).addHeader("Date", dateHeader).build()
        }
        synchronized(lock) {
            if (relPath in collections) {
                return MockResponse.Builder().code(existingCollectionMkcolStatus).addHeader("Date", dateHeader).build()
            }
            val parent = relPath.substringBeforeLast('/', missingDelimiterValue = "")
            if (parent.isNotEmpty() && parent !in collections) {
                return MockResponse.Builder().code(409).addHeader("Date", dateHeader).build()
            }
            collections += relPath
            return MockResponse.Builder().code(201).addHeader("Date", dateHeader).build()
        }
    }

    private fun handleGet(relPath: String, dateHeader: String, includeBody: Boolean): MockResponse {
        val entry = synchronized(lock) { files[relPath] }
            ?: return MockResponse.Builder().code(404).addHeader("Date", dateHeader).build()
        val builder = MockResponse.Builder()
            .code(200)
            .addHeader("Date", dateHeader)
            .addHeader("ETag", entry.etag)
            .addHeader("Last-Modified", formatHttpDate(entry.lastModifiedEpochMs))
            .addHeader("Content-Length", entry.bytes.size.toString())
        if (includeBody) {
            builder.body(Buffer().write(entry.bytes))
        }
        return builder.build()
    }

    private fun handlePut(relPath: String, request: RecordedRequest, dateHeader: String): MockResponse {
        if (readOnly) {
            return MockResponse.Builder().code(403).addHeader("Date", dateHeader).build()
        }
        val bodyBytes = request.body?.toByteArray() ?: ByteArray(0)
        synchronized(lock) {
            val parent = relPath.substringBeforeLast('/', missingDelimiterValue = "")
            if (parent.isNotEmpty() && parent !in collections) {
                return MockResponse.Builder().code(409).addHeader("Date", dateHeader).build()
            }
            if (request.headers["If-None-Match"] == "*" && relPath in files) {
                return MockResponse.Builder().code(412).addHeader("Date", dateHeader).build()
            }
            val etag = "\"dav-etag-${etagSeq++}\""
            val existed = relPath in files
            files[relPath] = StoredEntry(bytes = bodyBytes, etag = etag, lastModifiedEpochMs = serverDateEpochMs)
            return MockResponse.Builder()
                .code(if (existed) 204 else 201)
                .addHeader("Date", dateHeader)
                .addHeader("ETag", etag)
                .build()
        }
    }

    private fun handleDelete(relPath: String, dateHeader: String): MockResponse {
        if (readOnly) {
            return MockResponse.Builder().code(403).addHeader("Date", dateHeader).build()
        }
        synchronized(lock) {
            val removedFile = files.remove(relPath) != null
            val removedCol = collections.remove(relPath)
            val prefix = "$relPath/"
            val removedChildFiles = files.keys.removeAll { it.startsWith(prefix) }
            val removedChildCols = collections.removeAll { it.startsWith(prefix) }
            val code = if (removedFile || removedCol || removedChildFiles || removedChildCols) 204 else 404
            return MockResponse.Builder().code(code).addHeader("Date", dateHeader).build()
        }
    }

    private fun handlePropfind(relPath: String, dateHeader: String): MockResponse {
        val xml = synchronized(lock) {
            if (relPath !in collections) {
                return MockResponse.Builder().code(404).addHeader("Date", dateHeader).build()
            }
            val normalizedRoot = rootPrefix.trimEnd('/')
            val collectionHref = if (relPath.isEmpty()) "$normalizedRoot/" else "$normalizedRoot/$relPath/"
            val prefix = if (relPath.isEmpty()) "" else "$relPath/"

            val sb = StringBuilder()
            sb.append("""<?xml version="1.0" encoding="utf-8"?>""")
            sb.append("""<D:multistatus xmlns:D="DAV:">""")
            // Self entry (RFC 4918 Depth: 1 always includes the target collection itself).
            sb.append(
                """<D:response><D:href>$collectionHref</D:href><D:propstat>""" +
                    """<D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>""" +
                    """<D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"""
            )
            for (col in collections) {
                if (col.isEmpty() || col == relPath) continue
                if (prefix.isNotEmpty() && !col.startsWith(prefix)) continue
                val remainder = col.removePrefix(prefix)
                if (remainder.isEmpty() || '/' in remainder) continue
                sb.append(
                    """<D:response><D:href>$normalizedRoot/$col/</D:href><D:propstat>""" +
                        """<D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>""" +
                        """<D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"""
                )
            }
            for ((path, entry) in files) {
                if (prefix.isNotEmpty() && !path.startsWith(prefix)) continue
                val remainder = path.removePrefix(prefix)
                if (remainder.isEmpty() || '/' in remainder) continue
                val lastMod = formatHttpDate(entry.lastModifiedEpochMs)
                sb.append(
                    """<D:response><D:href>$normalizedRoot/$path</D:href><D:propstat>""" +
                        """<D:prop><D:resourcetype/>""" +
                        """<D:getcontentlength>${entry.bytes.size}</D:getcontentlength>""" +
                        """<D:getetag>${escapeXml(entry.etag)}</D:getetag>""" +
                        """<D:getlastmodified>$lastMod</D:getlastmodified>""" +
                        """</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"""
                )
            }
            sb.append("</D:multistatus>")
            sb.toString()
        }
        return MockResponse.Builder()
            .code(207)
            .addHeader("Date", dateHeader)
            .addHeader("Content-Type", "application/xml; charset=utf-8")
            .body(xml)
            .build()
    }

    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    companion object {
        fun formatHttpDate(epochMs: Long): String =
            DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC))
    }
}
