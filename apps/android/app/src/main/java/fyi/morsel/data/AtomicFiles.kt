package fyi.morsel.data

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Replaces [target] with the bytes produced by [write] so that a crash or power loss leaves either the
 * old file or the complete new one, never a truncated file.
 *
 * Data is written to an owner-only (0600) temp file and fsynced before being renamed over [target]; the
 * parent directory is then fsynced (best effort) so the rename itself is durable. [write] may close the
 * stream it is given; the underlying file stays open until it has been synced.
 */
internal fun writeFileAtomically(target: File, write: (OutputStream) -> Unit) {
    val directory = target.absoluteFile.parentFile ?: throw IOException("No parent directory for $target")
    val tempFile = File(directory, "${target.name}.tmp")
    var moved = false
    try {
        // A leftover from an interrupted write would make the exclusive create below fail.
        tempFile.delete()
        Files.createFile(tempFile.toPath(), PosixFilePermissions.asFileAttribute(OWNER_READ_WRITE))
        FileOutputStream(tempFile).use { fileOut ->
            write(UncloseableOutputStream(fileOut))
            fileOut.flush()
            fileOut.fd.sync()
        }
        if (!tempFile.renameTo(target)) {
            throw IOException("Failed to move ${tempFile.name} into place")
        }
        moved = true
    } finally {
        if (!moved) tempFile.delete()
    }
    syncDirectory(directory)
}

/** Renames [source] over [target] (same directory) and makes the rename durable. */
internal fun moveFileAtomically(source: File, target: File) {
    if (!source.renameTo(target)) {
        throw IOException("Failed to move ${source.name} into place")
    }
    target.absoluteFile.parentFile?.let(::syncDirectory)
}

private val OWNER_READ_WRITE = PosixFilePermissions.fromString("rw-------")

private fun syncDirectory(directory: File) {
    try {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    } catch (_: IOException) {
        // Not every filesystem allows opening a directory; the file contents are already synced.
    }
}

private class UncloseableOutputStream(out: OutputStream) : FilterOutputStream(out) {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

    override fun close() = flush()
}
