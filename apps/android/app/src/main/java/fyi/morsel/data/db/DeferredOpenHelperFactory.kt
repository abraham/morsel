package fyi.morsel.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper

/**
 * Defers creating the real [SupportSQLiteOpenHelper] until the database is first opened.
 *
 * Room builds its open helper synchronously in `build()` (often on the main thread) but only opens the
 * database on its background query executor. Deferring lets expensive setup, such as loading native
 * libraries or unwrapping a Keystore-protected passphrase, run off the main thread.
 */
class DeferredOpenHelperFactory(private val createDelegateFactory: () -> SupportSQLiteOpenHelper.Factory) :
    SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        DeferredOpenHelper(configuration.name) { createDelegateFactory().create(configuration) }
}

private class DeferredOpenHelper(
    override val databaseName: String?,
    private val createDelegate: () -> SupportSQLiteOpenHelper
) : SupportSQLiteOpenHelper {
    private val lock = Any()
    private var delegate: SupportSQLiteOpenHelper? = null
    private var writeAheadLoggingEnabled: Boolean? = null

    override val writableDatabase: SupportSQLiteDatabase
        get() = getOrCreateDelegate().writableDatabase

    override val readableDatabase: SupportSQLiteDatabase
        get() = getOrCreateDelegate().readableDatabase

    override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
        synchronized(lock) {
            writeAheadLoggingEnabled = enabled
            delegate?.setWriteAheadLoggingEnabled(enabled)
        }
    }

    override fun close() {
        synchronized(lock) { delegate?.close() }
    }

    private fun getOrCreateDelegate(): SupportSQLiteOpenHelper = synchronized(lock) {
        delegate ?: createDelegate().also { created ->
            writeAheadLoggingEnabled?.let(created::setWriteAheadLoggingEnabled)
            delegate = created
        }
    }
}
