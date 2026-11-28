package fyi.morsel.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncCanonicalRecordsTest {
    @Serializable
    private data class CanonicalRecordsVectorFile(
        val protocolVersion: Int,
        val bucketCases: List<BucketCase>,
        val canonicalObjectCase: CanonicalObjectCase,
        val segmentCase: SegmentCase
    )

    @Serializable
    private data class BucketCase(val entityType: String, val entityKey: String, val expectedBucket: String)

    @Serializable
    private data class CanonicalObjectCase(
        val inputJson: String,
        val expectedCanonicalJson: String,
        val expectedSha256: String
    )

    @Serializable
    private data class SegmentCase(
        val bucket: String,
        val inputRecordsUnsorted: List<JsonObject>,
        val expectedRecordOrderKeys: List<String>,
        val expectedCanonicalJson: String,
        val expectedContentHash: String
    )

    private val hlc = "000001a2191e561e.00000000.9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"

    @Test
    fun goldenVectors_matchBucketAssignmentCanonicalBytesAndContentHash() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("sync/vectors/canonical-records.json")) {
            "Missing sync/vectors/canonical-records.json test resource"
        }
        val vectors = stream.bufferedReader(Charsets.UTF_8).use {
            Json.decodeFromString<CanonicalRecordsVectorFile>(it.readText())
        }
        assertEquals(SyncKeyHierarchy.PROTOCOL_VERSION, vectors.protocolVersion)

        // Bucket assignment across all 8 entity types.
        for (case in vectors.bucketCases) {
            assertEquals(
                "${case.entityType}:${case.entityKey}",
                case.expectedBucket,
                SyncBuckets.bucketFor(case.entityType, case.entityKey)
            )
            assertTrue(SyncBuckets.isValidBucket(case.expectedBucket))
        }

        // RFC 8785 key ordering (UTF-16 code units) and string escaping.
        val parsedObj = CanonicalJson.parse(vectors.canonicalObjectCase.inputJson)
        val encodedObj = CanonicalJson.encodeToString(parsedObj)
        assertEquals(vectors.canonicalObjectCase.expectedCanonicalJson, encodedObj)
        assertEquals(
            vectors.canonicalObjectCase.expectedSha256,
            SyncBuckets.contentHash(CanonicalJson.encodeToBytes(parsedObj))
        )

        // Full multi-record bucket segment: ordering, canonical JSON, contentHash, and parse round-trip.
        val records = vectors.segmentCase.inputRecordsUnsorted.map(SyncRecord::fromJsonObject)
        val segment = SyncBucketSegment(bucket = vectors.segmentCase.bucket, records = records)
        assertEquals(
            vectors.segmentCase.expectedRecordOrderKeys,
            segment.canonicalRecords.map { "${it.entityType}\n${it.entityKey}" }
        )
        assertEquals(vectors.segmentCase.expectedCanonicalJson, segment.toCanonicalJson())
        assertEquals(vectors.segmentCase.expectedContentHash, segment.contentHash())

        val reparsed = SyncBucketSegment.fromCanonicalBytes(segment.toCanonicalBytes())
        assertEquals(segment.canonicalRecords, reparsed.canonicalRecords)
        assertEquals(segment.contentHash(), reparsed.contentHash())
    }

    @Test
    fun canonicalBytes_areStableAcrossRecordAndKeyPermutations() {
        val bucket = SyncBuckets.bucketFor("ENTRY", "550e8400-e29b-41d4-a716-446655440000")
        val r1 = SyncRecord(
            entityType = "ENTRY",
            entityKey = "550e8400-e29b-41d4-a716-446655440000",
            groups = linkedMapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("deleted" to JsonPrimitive(false)))
                ),
                SyncGroupNames.HEADER to SyncGroupRegister(
                    hlc,
                    JsonObject(
                        linkedMapOf(
                            "slot" to JsonPrimitive("DINNER"),
                            "consumedAt" to JsonPrimitive(1795717748254L),
                            "localDate" to JsonPrimitive("2026-11-27"),
                            "createdAt" to JsonPrimitive(1795717748254L)
                        )
                    )
                )
            )
        )
        val r1Reordered = SyncRecord(
            entityType = "ENTRY",
            entityKey = "550e8400-e29b-41d4-a716-446655440000",
            groups = linkedMapOf(
                SyncGroupNames.HEADER to SyncGroupRegister(
                    hlc,
                    JsonObject(
                        linkedMapOf(
                            "createdAt" to JsonPrimitive(1795717748254L),
                            "localDate" to JsonPrimitive("2026-11-27"),
                            "consumedAt" to JsonPrimitive(1795717748254L),
                            "slot" to JsonPrimitive("DINNER")
                        )
                    )
                ),
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, JsonObject(mapOf("deleted" to JsonPrimitive(false))))
            )
        )
        val r2 = SyncRecord(
            entityType = "ITEM",
            entityKey = "00000000-0000-4000-8000-000000000107",
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, JsonObject(mapOf("deleted" to JsonPrimitive(false))))
            )
        )

        val segA = SyncBucketSegment(bucket = bucket, records = listOf(r1, r2))
        val segB = SyncBucketSegment(bucket = bucket, records = listOf(r2, r1Reordered))

        assertArrayEquals(segA.toCanonicalBytes(), segB.toCanonicalBytes())
        assertEquals(segA.contentHash(), segB.contentHash())
    }

    @Test
    fun recordOrdering_usesOrdinalUtf8ByteOrderDistinctFromUtf16CodeUnits() {
        // U+E000 (UTF-8: EF 80 80, UTF-16: 0xE000) vs U+1F600 😀 (UTF-8: F0 9F 98 80, UTF-16: 0xD83D 0xDE00).
        // In UTF-16 object-key order: 😀 < U+E000.
        // In UTF-8 record-array order: U+E000 < 😀.
        val e000 = "\uE000"
        val grinning = "\uD83D\uDE00"

        val keyOrderedJson = CanonicalJson.encodeToString(
            JsonObject(mapOf(e000 to JsonPrimitive(1), grinning to JsonPrimitive(2)))
        )
        assertTrue(keyOrderedJson.indexOf(grinning) < keyOrderedJson.indexOf(e000))

        assertTrue(
            SyncBuckets.compareRecordKeys("PHRASE_PLATE_OVERRIDE", e000, "PHRASE_PLATE_OVERRIDE", grinning) < 0
        )
    }

    @Test
    fun canonicalJson_rejectsFloatingPointNumbersExponentsNegativeZeroAndUnpairedSurrogates() {
        for (invalid in listOf("1.0", "3.14", "1e5", "1E+2", "-0", "01", "{\"x\":1.5}", "[2.0]")) {
            assertThrows("Expected rejection for '$invalid'", IllegalArgumentException::class.java) {
                CanonicalJson.parse(invalid)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CanonicalJson.encodeToString(JsonPrimitive(3.14))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CanonicalJson.encodeToString(JsonPrimitive("\uD83D"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CanonicalJson.encodeToString(JsonPrimitive("\uDE00"))
        }
    }

    @Test
    fun forwardCompatibility_preservesUnknownEntityTypesGroupsAndFieldsVerbatim() {
        val futureRecord = SyncRecord(
            entityType = "FUTURE_ENTITY_V2",
            entityKey = "abc-123",
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("deleted" to JsonPrimitive(false), "futureReason" to JsonPrimitive("ARCHIVED")))
                ),
                "futureGroup" to SyncGroupRegister(
                    hlc,
                    JsonObject(mapOf("nested" to JsonArray(listOf(JsonPrimitive(1), JsonPrimitive("x")))))
                )
            )
        )
        assertNull(futureRecord.knownEntityType)

        val roundTripped = SyncRecord.fromCanonicalJson(futureRecord.toCanonicalJson())
        assertEquals(futureRecord, roundTripped)

        // Rewriting known fields preserves unknown fields inside the group's value.
        val existing = JsonObject(
            mapOf(
                "label" to JsonPrimitive("Old"),
                "address" to JsonPrimitive("123 St"),
                "futureTag" to JsonPrimitive("vip")
            )
        )
        val merged = CanonicalJson.mergePreservingUnknownFields(
            existing = existing,
            knownFields = mapOf("label" to JsonPrimitive("New"), "address" to null),
            knownKeys = setOf("label", "address")
        )
        assertEquals("{\"futureTag\":\"vip\",\"label\":\"New\"}", CanonicalJson.encodeToString(merged))
    }

    @Test
    fun segmentValidation_rejectsWrongBucketDuplicateKeysAndInvalidBucketFormat() {
        val entryRecord = SyncRecord(
            entityType = "ENTRY",
            entityKey = "550e8400-e29b-41d4-a716-446655440000",
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, JsonObject(mapOf("deleted" to JsonPrimitive(false))))
            )
        )
        val rightBucket = entryRecord.bucket
        val wrongBucket = if (rightBucket == "00") "01" else "00"

        assertThrows(IllegalArgumentException::class.java) {
            SyncBucketSegment(bucket = wrongBucket, records = listOf(entryRecord))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncBucketSegment(bucket = rightBucket, records = listOf(entryRecord, entryRecord))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncBucketSegment(bucket = "AF", records = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncBucketSegment(bucket = "0", records = emptyList())
        }
    }

    @Test
    fun coordinatesE7_roundsHalfAwayFromZeroForPositiveAndNegativeDegrees() {
        assertEquals(377_564_500L, SyncCoordinates.toE7(37.75645))
        assertEquals(-1_224_214_200L, SyncCoordinates.toE7(-122.42142))
        assertEquals(1L, SyncCoordinates.toE7(0.00000005))
        assertEquals(-1L, SyncCoordinates.toE7(-0.00000005))
        assertEquals(37.75645, SyncCoordinates.fromE7(377_564_500L), 0.0)
        assertThrows(IllegalArgumentException::class.java) { SyncCoordinates.toE7(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { SyncCoordinates.toE7(Double.POSITIVE_INFINITY) }
    }
}
