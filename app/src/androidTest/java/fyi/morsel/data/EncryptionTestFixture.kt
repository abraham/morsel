package fyi.morsel.data

import android.content.Context
import fyi.morsel.data.crypto.AndroidKeystoreKeyEncryptionKeys
import fyi.morsel.data.crypto.KeyEncryptionKeys
import fyi.morsel.data.db.DatabaseKeyProvider
import fyi.morsel.data.photo.WrappedPhotoKeysetSource
import java.io.File
import java.util.UUID

/** Uniquely named databases, key files, photo directories, and Keystore KEKs so tests never touch app data. */
class EncryptionTestFixture(private val context: Context) {
    private val suffix = UUID.randomUUID().toString()
    val databaseName = "test_morsel_$suffix.db"
    val databaseFile: File get() = context.getDatabasePath(databaseName)
    val databaseKekPrefix = "fyi.morsel.test.db.$suffix"
    val databaseKeks = AndroidKeystoreKeyEncryptionKeys(databaseKekPrefix)
    val databaseKeyFile = File(context.noBackupFilesDir, "test_db_$suffix.key")
    val pendingDatabaseKeyFile = File(context.noBackupFilesDir, "test_db_$suffix.key.pending")
    val photoKeks = AndroidKeystoreKeyEncryptionKeys("fyi.morsel.test.photo.$suffix")
    val photoKeysetFile = File(context.noBackupFilesDir, "test_photo_$suffix.keyset")
    val photosDir = File(context.cacheDir, "test_photos_$suffix")

    fun databaseKeyProvider(keks: KeyEncryptionKeys = databaseKeks) =
        DatabaseKeyProvider.create(context, databaseName, keks, databaseKeyFile.name)

    fun photoKeysetSource() =
        WrappedPhotoKeysetSource.create(context, lazyOf(photosDir), photoKeks, photoKeysetFile.name)

    fun cleanUp() {
        context.deleteDatabase(databaseName)
        databaseKeyFile.delete()
        pendingDatabaseKeyFile.delete()
        photoKeysetFile.delete()
        photosDir.deleteRecursively()
        databaseKeks.deleteAll()
        photoKeks.deleteAll()
    }
}
