package fyi.morsel.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AtomicFilesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writeFileAtomically_replacesContentEvenWhenWriterClosesTheStream() {
        val target = File(tempFolder.root, "key").apply { writeText("old") }

        // Encrypting streams (e.g. Tink) close the stream they wrap; the file must still be synced and moved.
        writeFileAtomically(target) { out -> out.use { it.write("new".toByteArray()) } }

        assertEquals("new", target.readText())
        assertFalse(File(tempFolder.root, "key.tmp").exists())
    }

    @Test
    fun writeFileAtomically_keepsOldContentWhenWriteFails() {
        val target = File(tempFolder.root, "key").apply { writeText("old") }

        assertThrows(IOException::class.java) {
            writeFileAtomically(target) { out ->
                out.write("partial".toByteArray())
                throw IOException("disk full")
            }
        }

        assertEquals("old", target.readText())
        assertFalse(File(tempFolder.root, "key.tmp").exists())
    }

    @Test
    fun writeFileAtomically_createsOwnerOnlyFileEvenWithStaleTempFile() {
        val target = File(tempFolder.root, "key")
        // Left behind by a write interrupted by process death.
        File(tempFolder.root, "key.tmp").writeText("stale")

        writeFileAtomically(target) { it.write("new".toByteArray()) }

        assertEquals("new", target.readText())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(target.toPath())))
    }
}
