package fyi.morsel.data.sync

import fyi.morsel.data.MutableClock
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncLocalStateEntity
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncHlcTest {
    @Serializable
    private data class HlcVectorFile(
        val protocolVersion: Int,
        val encodingCases: List<EncodingCase>,
        val orderedHlcs: List<String>,
        val tickCases: List<TickCase>,
        val observeCases: List<ObserveCase>,
        val malformedSamples: List<String>
    )

    @Serializable
    private data class EncodingCase(
        val name: String,
        val wallMs: Long,
        val counter: Long,
        val deviceId: String,
        val expectedEncoded: String
    )

    @Serializable
    private data class TickCase(
        val name: String,
        val l: Long,
        val c: Long,
        val pt: Long,
        val deviceId: String,
        val expectedWallMs: Long,
        val expectedCounter: Long,
        val expectedHlc: String
    )

    @Serializable
    private data class ObserveCase(
        val name: String,
        val l: Long,
        val c: Long,
        val lm: Long,
        val cm: Long,
        val pt: Long,
        val expectedWallMs: Long,
        val expectedCounter: Long
    )

    private class FakeSyncLocalStateDao : SyncLocalStateDao {
        var row: SyncLocalStateEntity? = null

        override suspend fun getState(): SyncLocalStateEntity? = row

        override fun observeState(): Flow<SyncLocalStateEntity?> = flowOf(row)

        override suspend fun upsertState(state: SyncLocalStateEntity) {
            row = state
        }

        override suspend fun clear() {
            row = null
        }
    }

    private val deviceA = "123e4567-e89b-42d3-a456-426614174000"
    private val deviceB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"

    @Test
    fun goldenVectors_matchEncodingOrderingTransitionsAndMalformedRejection() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("sync/vectors/hlc.json")) {
            "Missing sync/vectors/hlc.json test resource"
        }
        val vectors = stream.bufferedReader(Charsets.UTF_8).use {
            Json.decodeFromString<HlcVectorFile>(it.readText())
        }
        assertEquals(SyncKeyHierarchy.PROTOCOL_VERSION, vectors.protocolVersion)

        for (case in vectors.encodingCases) {
            val hlc = Hlc(wallMs = case.wallMs, counter = case.counter, deviceId = case.deviceId)
            assertEquals(case.name, case.expectedEncoded, hlc.encode())
            assertEquals(case.name, hlc, Hlc.parse(case.expectedEncoded))
        }

        // Ordinal string comparison equals tuple comparison across all pairs.
        val parsedOrdered = vectors.orderedHlcs.map(Hlc::parse)
        for (i in parsedOrdered.indices) {
            for (j in i + 1 until parsedOrdered.size) {
                assertTrue(parsedOrdered[i] < parsedOrdered[j])
                assertTrue(vectors.orderedHlcs[i] < vectors.orderedHlcs[j])
            }
        }

        for (tc in vectors.tickCases) {
            val (nextState, emitted) = HlcClockState(tc.l, tc.c).tick(tc.pt, tc.deviceId)
            assertEquals("${tc.name}: wallMs", tc.expectedWallMs, nextState.wallMs)
            assertEquals("${tc.name}: counter", tc.expectedCounter, nextState.counter)
            assertEquals("${tc.name}: hlc", tc.expectedHlc, emitted.encode())
        }

        for (oc in vectors.observeCases) {
            val nextState = HlcClockState(oc.l, oc.c).observe(oc.lm, oc.cm, oc.pt)
            assertEquals("${oc.name}: wallMs", oc.expectedWallMs, nextState.wallMs)
            assertEquals("${oc.name}: counter", oc.expectedCounter, nextState.counter)
        }

        for (malformed in vectors.malformedSamples) {
            assertNull("Expected parseOrNull == null for '$malformed'", Hlc.parseOrNull(malformed))
            assertThrows("Expected parse to reject '$malformed'", IllegalArgumentException::class.java) {
                Hlc.parse(malformed)
            }
        }
    }

    @Test
    fun skewResistance_localEditAlwaysBeatsPreviouslyObservedFutureRemoteVersion() {
        // Remote device B has a clock 2 hours ahead AND a lexicographically larger deviceId.
        val localPt = 1_795_717_748_254L
        val remoteFuture = Hlc(wallMs = localPt + 7_200_000L, counter = 12L, deviceId = deviceB)

        val afterObserve = HlcClockState(localPt, 0L).observe(remoteFuture, physicalTimeMs = localPt)
        val (afterLocal, localEdit) = afterObserve.tick(physicalTimeMs = localPt, selfDeviceId = deviceA)

        // Even though deviceA < deviceB and localPt is 2 hours behind remoteFuture, localEdit strictly wins.
        assertTrue(localEdit > remoteFuture)
        assertTrue(localEdit.encode() > remoteFuture.encode())
        assertEquals(remoteFuture.wallMs, afterLocal.wallMs)
        assertEquals(remoteFuture.counter + 2L, afterLocal.counter)
    }

    @Test
    fun malformedHlc_rejectsRecordAndSegmentParsingAndGuardsCounterOverflow() {
        val bucket = SyncBuckets.bucketFor("ENTRY", "550e8400-e29b-41d4-a716-446655440000")
        val badWallSegmentJson =
            """{"bucket":"$bucket","records":[{"entityKey":"550e8400-e29b-41d4-a716-446655440000",""" +
                """"entityType":"ENTRY","groups":{"lifecycle":{"hlc":"0020000000000000.00000000.$deviceA",""" +
                """"value":{"deleted":false}}}}],"schemaVersion":1}"""
        val badCounterSegmentJson =
            """{"bucket":"$bucket","records":[{"entityKey":"550e8400-e29b-41d4-a716-446655440000",""" +
                """"entityType":"ENTRY","groups":{"lifecycle":{"hlc":"000001a2191e561e.ffffffff.$deviceA",""" +
                """"value":{"deleted":false}}}}],"schemaVersion":1}"""

        assertThrows(IllegalArgumentException::class.java) {
            SyncBucketSegment.fromCanonicalBytes(badWallSegmentJson.toByteArray(Charsets.UTF_8))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncBucketSegment.fromCanonicalBytes(badCounterSegmentJson.toByteArray(Charsets.UTF_8))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncGroupRegister(
                hlc = "000001a2191e561e.ffffffff.$deviceA",
                value = JsonObject(mapOf("deleted" to JsonPrimitive(false)))
            )
        }

        // Counter at 0xfffffffe cannot tick or observe at the same wallMs without overflowing to forbidden 0xffffffff.
        val saturated = HlcClockState(wallMs = 1000L, counter = Hlc.MAX_COUNTER - 1L)
        assertThrows(IllegalStateException::class.java) {
            saturated.tick(physicalTimeMs = 1000L, selfDeviceId = deviceA)
        }
        assertThrows(IllegalStateException::class.java) {
            saturated.observe(remoteWallMs = 1000L, remoteCounter = 0L, physicalTimeMs = 1000L)
        }
        // Advancing physical time resets counter cleanly to 0.
        val (recovered, recoveredHlc) = saturated.tick(physicalTimeMs = 1001L, selfDeviceId = deviceA)
        assertEquals(HlcClockState(1001L, 0L), recovered)
        assertEquals(0L, recoveredHlc.counter)
    }

    @Test
    fun clockWarnings_flagDeviceClockSkewAndPeerClockAheadAtFiveMinuteThreshold() {
        val now = 1_795_717_748_254L
        val fiveMin = HlcClockWarnings.SKEW_WARNING_THRESHOLD_MS

        // Exactly at 5 minutes -> no warning.
        val boundary = HlcClockWarnings.evaluate(
            localNowMs = now,
            serverNowMs = now + fiveMin,
            maxObservedRemoteWallMs = now + 2 * fiveMin
        )
        assertFalse(boundary.checkDeviceClock)
        assertFalse(boundary.peerClockAhead)

        // > 5 minutes local skew -> checkDeviceClock = true.
        val localAhead = HlcClockWarnings.evaluate(
            localNowMs = now + fiveMin + 1L,
            serverNowMs = now,
            maxObservedRemoteWallMs = now
        )
        assertTrue(localAhead.checkDeviceClock)
        assertFalse(localAhead.peerClockAhead)

        // Remote > 5 minutes ahead of server-adjusted now -> peerClockAhead = true.
        val peerAhead = HlcClockWarnings.evaluate(
            localNowMs = now,
            serverNowMs = now,
            maxObservedRemoteWallMs = now + fiveMin + 1L
        )
        assertFalse(peerAhead.checkDeviceClock)
        assertTrue(peerAhead.peerClockAhead)

        // Missing server Date falls back to localNowMs for peerClockAhead.
        val noServer = HlcClockWarnings.evaluate(
            localNowMs = now,
            serverNowMs = null,
            maxObservedRemoteWallMs = now + fiveMin + 1L
        )
        assertFalse(noServer.checkDeviceClock)
        assertTrue(noServer.peerClockAhead)
    }

    @Test
    fun persistentHlcClock_persistsStateAndPreservesManifestSeqAndLastSyncedAt() = runTest {
        val dao = FakeSyncLocalStateDao()
        dao.upsertState(
            SyncLocalStateEntity(
                hlcWallMs = 0L,
                hlcCounter = 0L,
                nextManifestSeq = 7L,
                lastSyncedAt = 1_795_000_000_000L
            )
        )
        val clock = MutableClock(Instant.ofEpochMilli(1_795_717_748_254L))
        val hlcClock = PersistentHlcClock(dao, clock)

        val first = hlcClock.nextLocal(deviceA)
        val second = hlcClock.nextLocal(deviceA)
        assertEquals(1_795_717_748_254L, first.wallMs)
        assertEquals(0L, first.counter)
        assertEquals(1_795_717_748_254L, second.wallMs)
        assertEquals(1L, second.counter)
        assertTrue(second > first)

        // Manifest sequence and last_synced_at remain untouched.
        assertEquals(7L, dao.row!!.nextManifestSeq)
        assertEquals(1_795_000_000_000L, dao.row!!.lastSyncedAt)

        // Re-instantiating PersistentHlcClock resumes from persisted state (surviving process restart).
        val restarted = PersistentHlcClock(dao, clock)
        val futureRemote = Hlc(wallMs = 1_795_717_748_254L + 600_000L, counter = 3L, deviceId = deviceB)
        val observedState = restarted.observeRemote(listOf(first, futureRemote))
        assertEquals(futureRemote.wallMs, observedState.wallMs)
        assertEquals(4L, observedState.counter)

        // Next local write strictly beats observed remote despite local clock being behind.
        clock.advance(Duration.ofSeconds(1))
        val afterObserveWrite = restarted.nextLocal(deviceA)
        assertTrue(afterObserveWrite > futureRemote)
        assertEquals(futureRemote.wallMs, afterObserveWrite.wallMs)
        assertEquals(5L, afterObserveWrite.counter)
        assertEquals(7L, dao.row!!.nextManifestSeq)
        assertEquals(1_795_000_000_000L, dao.row!!.lastSyncedAt)
    }
}
