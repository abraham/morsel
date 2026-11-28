package fyi.morsel.data.sync

import kotlin.random.Random
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncRecordMergerTest {
    @Serializable
    private data class MergeVectorFile(val protocolVersion: Int, val cases: List<MergeVectorCase>)

    @Serializable
    private data class MergeVectorCase(
        val name: String,
        val a: JsonObject,
        val b: JsonObject,
        val expectedCanonicalJson: String,
        val expectedSha256: String
    )

    private val devices = listOf(
        "123e4567-e89b-42d3-a456-426614174000",
        "550e8400-e29b-41d4-a716-446655440000",
        "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f",
        "f47ac10b-58cc-4372-a567-0e02b2c3d479"
    )

    @Test
    fun goldenVectors_matchCanonicalMergedJsonAndCommute() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("sync/vectors/merge.json")) {
            "Missing sync/vectors/merge.json test resource"
        }
        val vectors = stream.bufferedReader(Charsets.UTF_8).use {
            Json.decodeFromString<MergeVectorFile>(it.readText())
        }
        assertEquals(SyncKeyHierarchy.PROTOCOL_VERSION, vectors.protocolVersion)

        for (case in vectors.cases) {
            val a = SyncRecord.fromJsonObject(case.a)
            val b = SyncRecord.fromJsonObject(case.b)

            val ab = SyncRecordMerger.mergeRecord(a, b)
            val ba = SyncRecordMerger.mergeRecord(b, a)

            assertEquals("${case.name}: canonical", case.expectedCanonicalJson, ab.toCanonicalJson())
            assertEquals("${case.name}: sha256", case.expectedSha256, SyncBuckets.contentHash(ab.toCanonicalBytes()))
            assertArrayEquals("${case.name}: commutative", ab.toCanonicalBytes(), ba.toCanonicalBytes())
        }
    }

    @Test
    fun property_recordMergeIsCommutativeAssociativeAndIdempotent() {
        val rng = Random(20261127L)
        val groupPool = listOf("lifecycle", "header", "fields", "content", "status", "futureGroupX", "futureGroupY")

        repeat(200) {
            val entityType = if (rng.nextInt(5) == 0) "FUTURE_TYPE_V2" else "ENTRY"
            val entityKey = "550e8400-e29b-41d4-a716-446655440000"
            val a = randomRecord(rng, entityType, entityKey, groupPool)
            val b = randomRecord(rng, entityType, entityKey, groupPool)
            val c = randomRecord(rng, entityType, entityKey, groupPool)

            // Commutative: merge(a, b) == merge(b, a)
            val ab = SyncRecordMerger.mergeRecord(a, b)
            val ba = SyncRecordMerger.mergeRecord(b, a)
            assertArrayEquals(ab.toCanonicalBytes(), ba.toCanonicalBytes())

            // Associative: merge(merge(a, b), c) == merge(a, merge(b, c))
            val abC = SyncRecordMerger.mergeRecord(ab, c)
            val aBc = SyncRecordMerger.mergeRecord(a, SyncRecordMerger.mergeRecord(b, c))
            assertArrayEquals(abC.toCanonicalBytes(), aBc.toCanonicalBytes())

            // Idempotent: merge(a, a) == a and merge(abC, abC) == abC
            assertArrayEquals(a.toCanonicalBytes(), SyncRecordMerger.mergeRecord(a, a).toCanonicalBytes())
            assertArrayEquals(abC.toCanonicalBytes(), SyncRecordMerger.mergeRecord(abC, abC).toCanonicalBytes())
        }
    }

    @Test
    fun property_bucketMergeConvergesAcrossFourReplicasUnderRandomSchedulesAndDuplication() {
        val rng = Random(42_000L)
        val targetBucket = SyncBuckets.bucketFor("ENTRY", "550e8400-e29b-41d4-a716-446655440000")
        // Collect 6 distinct keys that all hash to targetBucket (including an unknown future entity type).
        val keys = ArrayList<Pair<String, String>>()
        keys += "ENTRY" to "550e8400-e29b-41d4-a716-446655440000"
        var n = 0
        while (keys.size < 6) {
            val type = when (keys.size) {
                1 -> "ITEM"
                2 -> "PLANNED_ENTRY"
                3 -> "GOAL"
                4 -> "PHRASE_PLATE_OVERRIDE"
                else -> "FUTURE_ENTITY"
            }
            val candidate = if (type == "PHRASE_PLATE_OVERRIDE" || type == "FUTURE_ENTITY") {
                "key_$n"
            } else {
                "00000000-0000-4000-8000-%012d".format(n)
            }
            if (SyncBuckets.bucketFor(type, candidate) == targetBucket) {
                keys += type to candidate
            }
            n += 1
        }

        val groupPool = listOf("lifecycle", "header", "fields", "status", "futureExtra")
        val initialReplicas = List(4) {
            val subset = keys.filter { rng.nextBoolean() }.ifEmpty { listOf(keys.first()) }
            SyncBucketSegment(
                bucket = targetBucket,
                records = subset.map { (type, key) -> randomRecord(rng, type, key, groupPool) }
            )
        }

        // Reference convergence: fold left in canonical order.
        val expected = initialReplicas.reduce(SyncRecordMerger::mergeBucket)
        val expectedHash = expected.contentHash()

        // 20 randomized gossip schedules with out-of-order delivery and duplicate exchanges.
        repeat(20) {
            val state = initialReplicas.toMutableList()
            // Perform random pairwise merges + explicit full-ring sync so every replica sees every update.
            repeat(24) {
                val src = rng.nextInt(state.size)
                val dst = rng.nextInt(state.size)
                state[dst] = SyncRecordMerger.mergeBucket(state[dst], state[src])
            }
            val order = (0 until state.size).shuffled(rng)
            for (pass in 0 until 2) {
                for (i in 0 until order.size - 1) {
                    val u = order[i]
                    val v = order[i + 1]
                    val merged = SyncRecordMerger.mergeBucket(state[u], state[v])
                    state[u] = merged
                    state[v] = merged
                }
            }

            for (replica in state) {
                assertEquals(expectedHash, replica.contentHash())
                assertArrayEquals(expected.toCanonicalBytes(), replica.toCanonicalBytes())
            }
        }
    }

    @Test
    fun mergeInto_reportsChangedAccuratelyAndRejectsMismatchedKeysOrBuckets() {
        val hlcOld = Hlc(1000L, 0L, devices[0]).encode()
        val hlcNew = Hlc(2000L, 0L, devices[1]).encode()
        val oldRec = SyncRecord(
            entityType = "SAVED_PLACE",
            entityKey = devices[0],
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    hlcOld,
                    JsonObject(mapOf("deleted" to JsonPrimitive(false)))
                )
            )
        )
        val newerRec = SyncRecord(
            entityType = "SAVED_PLACE",
            entityKey = devices[0],
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    hlcNew,
                    JsonObject(mapOf("deleted" to JsonPrimitive(true)))
                )
            )
        )

        val (inserted, insertedChanged) = SyncRecordMerger.mergeInto(null, oldRec)
        assertTrue(insertedChanged)
        assertEquals(oldRec, inserted)

        val (same, sameChanged) = SyncRecordMerger.mergeInto(oldRec, oldRec)
        assertFalse(sameChanged)
        assertEquals(oldRec, same)

        val (updated, updatedChanged) = SyncRecordMerger.mergeInto(oldRec, newerRec)
        assertTrue(updatedChanged)
        assertEquals(newerRec, updated)

        val (dominated, dominatedChanged) = SyncRecordMerger.mergeInto(newerRec, oldRec)
        assertFalse(dominatedChanged)
        assertEquals(newerRec, dominated)

        val differentKey = oldRec.copy(entityKey = devices[1])
        assertThrows(IllegalArgumentException::class.java) {
            SyncRecordMerger.mergeRecord(oldRec, differentKey)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncRecordMerger.mergeBucket(
                SyncBucketSegment(bucket = "00", records = emptyList()),
                SyncBucketSegment(bucket = "01", records = emptyList())
            )
        }
    }

    private fun randomRecord(rng: Random, entityType: String, entityKey: String, groupPool: List<String>): SyncRecord {
        val selected = groupPool.filter { rng.nextInt(100) < 60 }.ifEmpty { listOf("lifecycle") }
        val groups = LinkedHashMap<String, SyncGroupRegister>()
        for (name in selected) {
            // Deliberately small wallMs/counter domain so equal-HLC tie-breaking is exercised frequently!
            val wallMs = 1_795_717_748_000L + rng.nextInt(5)
            val counter = rng.nextInt(3).toLong()
            val deviceId = devices[rng.nextInt(devices.size)]
            val hlc = Hlc(wallMs, counter, deviceId).encode()
            val fields = LinkedHashMap<String, JsonPrimitive>()
            if (name == "lifecycle") {
                fields["deleted"] = JsonPrimitive(rng.nextBoolean())
            } else {
                fields["val"] = JsonPrimitive(rng.nextInt(-10, 10))
                fields["label"] = JsonPrimitive("v${rng.nextInt(6)}")
                if (rng.nextBoolean()) {
                    fields["unknownFutureField"] = JsonPrimitive("ext-${rng.nextInt(4)}")
                }
            }
            groups[name] = SyncGroupRegister(hlc = hlc, value = JsonObject(fields))
        }
        return SyncRecord(entityType = entityType, entityKey = entityKey, groups = groups)
    }
}
