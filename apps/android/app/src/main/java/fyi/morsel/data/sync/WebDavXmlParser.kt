package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import okhttp3.HttpUrl
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException

/**
 * Hardened WebDAV RFC 4918 `207 Multi-Status` XML parser with strict `<= 8 MiB` response size bound
 * and DOCTYPE/XXE rejection (specs/device-sync.md Section 6.2).
 */
object WebDavXmlParser {
    const val MAX_PROPFIND_RESPONSE_BYTES: Long = 8L * 1024L * 1024L

    val PROPFIND_REQUEST_BODY: String =
        """<?xml version="1.0" encoding="utf-8"?>""" +
            """<D:propfind xmlns:D="DAV:">""" +
            """<D:prop>""" +
            """<D:resourcetype/>""" +
            """<D:getcontentlength/>""" +
            """<D:getetag/>""" +
            """<D:getlastmodified/>""" +
            """</D:prop>""" +
            """</D:propfind>"""

    private val FORBIDDEN_DECLARATION_REGEX = Regex("<!\\s*(DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)

    /** Reads at most [MAX_PROPFIND_RESPONSE_BYTES] bytes from [stream], throwing `RESPONSE_TOO_LARGE` if exceeded. */
    fun readBoundedXmlBytes(stream: InputStream, advertisedContentLength: Long? = null): ByteArray {
        if (advertisedContentLength != null && advertisedContentLength > MAX_PROPFIND_RESPONSE_BYTES) {
            throw SyncStorageException(
                SyncStorageErrorKind.RESPONSE_TOO_LARGE,
                "PROPFIND response exceeds $MAX_PROPFIND_RESPONSE_BYTES bytes (Content-Length=$advertisedContentLength)"
            )
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = stream.read(buf)
            if (read == -1) break
            total += read
            if (total > MAX_PROPFIND_RESPONSE_BYTES) {
                throw SyncStorageException(
                    SyncStorageErrorKind.RESPONSE_TOO_LARGE,
                    "PROPFIND response stream exceeded $MAX_PROPFIND_RESPONSE_BYTES bytes"
                )
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Parses a WebDAV `207 Multi-Status` XML response body into direct children of [collectionUrl],
     * excluding the collection itself and sorting results deterministically by [RemoteObjectMeta.name].
     */
    fun parseMultiStatus(xmlBytes: ByteArray, collectionUrl: HttpUrl): List<RemoteObjectMeta> {
        if (xmlBytes.size.toLong() > MAX_PROPFIND_RESPONSE_BYTES) {
            throw SyncStorageException(
                SyncStorageErrorKind.RESPONSE_TOO_LARGE,
                "PROPFIND XML exceeds $MAX_PROPFIND_RESPONSE_BYTES bytes"
            )
        }
        val xmlText = xmlBytes.toString(Charsets.UTF_8)
        if (FORBIDDEN_DECLARATION_REGEX.containsMatchIn(xmlText)) {
            throw SyncStorageException(
                SyncStorageErrorKind.MALFORMED_RESPONSE,
                "Forbidden DOCTYPE or ENTITY declaration in PROPFIND XML"
            )
        }

        val document = try {
            newHardenedDocumentBuilderFactory().newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        } catch (e: SAXException) {
            throw SyncStorageException(SyncStorageErrorKind.MALFORMED_RESPONSE, "Malformed PROPFIND XML", e)
        } catch (e: ParserConfigurationException) {
            throw SyncStorageException(SyncStorageErrorKind.MALFORMED_RESPONSE, "XML parser configuration failed", e)
        } catch (e: IllegalArgumentException) {
            throw SyncStorageException(SyncStorageErrorKind.MALFORMED_RESPONSE, "Invalid PROPFIND XML", e)
        }

        val normalizedCollectionPath = normalizeDecodedPath(collectionUrl.encodedPath)
        val expectedPrefix = if (normalizedCollectionPath == "/") "/" else "$normalizedCollectionPath/"

        val results = LinkedHashMap<String, RemoteObjectMeta>()
        val responses = document.getElementsByTagNameNS("*", "response")
        for (i in 0 until responses.length) {
            val responseElement = responses.item(i) as? Element ?: continue
            val hrefText = firstDirectChildText(responseElement, "href")?.trim() ?: continue
            val resolved = collectionUrl.resolve(hrefText) ?: continue
            val entryPath = normalizeDecodedPath(resolved.encodedPath)

            // Skip the collection itself and anything outside direct children (Depth: 1).
            if (entryPath == normalizedCollectionPath) continue
            if (!entryPath.startsWith(expectedPrefix)) continue
            val remainder = entryPath.removePrefix(expectedPrefix)
            if (remainder.isEmpty() || '/' in remainder) continue

            val propElement = selectOkPropElement(responseElement) ?: continue
            val isCollection = hasCollectionResourceType(propElement)
            val length = firstDirectChildText(propElement, "getcontentlength")?.trim()?.toLongOrNull() ?: 0L
            val etag = firstDirectChildText(propElement, "getetag")?.trim()?.takeIf { it.isNotEmpty() }
            val lastModified = firstDirectChildText(propElement, "getlastmodified")?.trim()?.let(::parseHttpDateEpochMs)

            results[remainder] = RemoteObjectMeta(
                name = remainder,
                length = if (isCollection) 0L else length,
                etag = etag,
                lastModifiedEpochMs = lastModified,
                isCollection = isCollection
            )
        }

        return results.values.sortedBy { it.name }
    }

    fun parseHttpDateEpochMs(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            try {
                ZonedDateTime.parse(trimmed, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }

    internal fun configureHardenedDocumentBuilderFactory(factory: DocumentBuilderFactory): DocumentBuilderFactory =
        factory.apply {
            isNamespaceAware = true
            disableXIncludeIfSupported()
            isExpandEntityReferences = false
            setFeatureIfSupported(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeatureIfSupported("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeatureIfSupported("http://xml.org/sax/features/external-general-entities", false)
            setFeatureIfSupported("http://xml.org/sax/features/external-parameter-entities", false)
            setFeatureIfSupported("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }

    private fun newHardenedDocumentBuilderFactory(): DocumentBuilderFactory =
        configureHardenedDocumentBuilderFactory(DocumentBuilderFactory.newInstance())

    private fun DocumentBuilderFactory.disableXIncludeIfSupported() {
        try {
            isXIncludeAware = false
        } catch (_: UnsupportedOperationException) {
            // Android's Harmony DocumentBuilderFactoryImpl does not implement XInclude and inherits
            // DocumentBuilderFactory.setXIncludeAware, which unconditionally throws UnsupportedOperationException.
        }
    }

    private fun DocumentBuilderFactory.setFeatureIfSupported(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: ParserConfigurationException) {
            // Android's Expat/Harmony DOM builder may not recognize Xerces-specific feature URIs;
            // DOCTYPE/ENTITY declarations are also rejected up front before parsing.
        } catch (_: UnsupportedOperationException) {
            // Guard against platform DOM builders that reject feature configuration via UOE.
        }
    }

    private fun selectOkPropElement(responseElement: Element): Element? {
        var fallbackProp: Element? = null
        val children = responseElement.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val elem = child as Element
            if (localNameOf(elem) != "propstat") continue
            val prop = firstDirectChildElement(elem, "prop") ?: continue
            val status = firstDirectChildText(elem, "status")?.trim().orEmpty()
            if (status.contains(" 200 ") || status.endsWith(" 200")) {
                return prop
            }
            if (fallbackProp == null) {
                fallbackProp = prop
            }
        }
        return fallbackProp
    }

    private fun hasCollectionResourceType(propElement: Element): Boolean {
        val resourceType = firstDirectChildElement(propElement, "resourcetype") ?: return false
        return firstDirectChildElement(resourceType, "collection") != null
    }

    private fun firstDirectChildElement(parent: Element, localName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE && localNameOf(child as Element) == localName) {
                return child
            }
        }
        return null
    }

    private fun firstDirectChildText(parent: Element, localName: String): String? =
        firstDirectChildElement(parent, localName)?.textContent

    private fun localNameOf(element: Element): String = element.localName ?: element.tagName.substringAfter(':')

    private fun normalizeDecodedPath(encodedPath: String): String {
        val decoded = try {
            URLDecoder.decode(encodedPath, Charsets.UTF_8.name())
        } catch (_: IllegalArgumentException) {
            encodedPath
        }
        val trimmed = decoded.trimEnd('/')
        return if (trimmed.isEmpty()) "/" else trimmed
    }
}
