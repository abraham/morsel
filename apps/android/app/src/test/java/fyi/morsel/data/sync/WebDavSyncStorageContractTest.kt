package fyi.morsel.data.sync

/**
 * Runs the shared Phase 3.1 [SyncStorageContractTest] suite against [WebDavSyncStorage] over real
 * TLS 1.2/1.3 using [FakeWebDavServer] (specs/device-sync.md Phase 3.7).
 */
class WebDavSyncStorageContractTest : SyncStorageContractTest() {

    private var server: FakeWebDavServer? = null

    override fun createStorage(): SyncStorage {
        val dav = FakeWebDavServer().also { it.start() }
        server = dav
        return dav.createStorage()
    }

    override fun tearDownStorage() {
        server?.close()
        server = null
    }
}
