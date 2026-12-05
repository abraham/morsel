package fyi.morsel.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises [WebDavXmlParser] against Android's real Harmony `DocumentBuilderFactoryImpl`, which
 * differs from the JVM Xerces implementation (notably throwing [UnsupportedOperationException] on
 * `setXIncludeAware`).
 */
@RunWith(AndroidJUnit4::class)
class WebDavXmlParserAndroidTest {

    @Test
    fun parseMultiStatus_parsesPropfindXmlOnAndroidHarmonyParser() {
        val xml = """<?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/morsel/vaults/v1/devices/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/morsel/vaults/v1/devices/0123456789abcdef0123456789abcdef.mdev</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>512</D:getcontentlength>
                    <D:getetag>"etag-1"</D:getetag>
                    <D:getlastmodified>Thu, 15 May 2025 12:00:00 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/morsel/vaults/v1/devices/subdir/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val entries = WebDavXmlParser.parseMultiStatus(
            xmlBytes = xml.toByteArray(Charsets.UTF_8),
            collectionUrl = "https://dav.example.com/dav/morsel/vaults/v1/devices/".toHttpUrl()
        )

        assertEquals(2, entries.size)
        val manifest = entries[0]
        assertEquals("0123456789abcdef0123456789abcdef.mdev", manifest.name)
        assertEquals(512L, manifest.length)
        assertEquals("\"etag-1\"", manifest.etag)
        assertFalse(manifest.isCollection)
        assertTrue((manifest.lastModifiedEpochMs ?: 0L) > 0L)

        val subdir = entries[1]
        assertEquals("subdir", subdir.name)
        assertTrue(subdir.isCollection)
    }

    @Test
    fun parseMultiStatus_rejectsDoctypeAndEntityOnAndroid() {
        val xxeXml = """<?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/dav/morsel/&xxe;</D:href></D:response>
            </D:multistatus>
        """.trimIndent()

        val error = try {
            WebDavXmlParser.parseMultiStatus(
                xmlBytes = xxeXml.toByteArray(Charsets.UTF_8),
                collectionUrl = "https://dav.example.com/dav/morsel/".toHttpUrl()
            )
            null
        } catch (e: SyncStorageException) {
            e
        }

        assertEquals(SyncStorageErrorKind.MALFORMED_RESPONSE, error?.kind)
    }
}
