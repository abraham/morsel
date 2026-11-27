package fyi.morsel.data.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Known v1 synced entity types (specs/device-sync.md Section 5.2).
 * Records with unrecognized future entity types are retained verbatim in `sync_records` (Section 5.6).
 */
enum class SyncEntityType {
    ENTRY,
    ITEM,
    ITEM_PHOTO,
    SAVED_PLACE,
    PLANNED_ENTRY,
    GOAL,
    ITEM_PLATE_OVERRIDE,
    PHRASE_PLATE_OVERRIDE;

    companion object {
        private val byName = entries.associateBy { it.name }

        fun fromWireName(name: String): SyncEntityType? = byName[name]
    }
}

/** Standard field-group names across v1 entity types (Section 5.2). */
object SyncGroupNames {
    const val LIFECYCLE = "lifecycle"
    const val HEADER = "header"
    const val FIELDS = "fields"
    const val CONTENT = "content"
    const val STATUS = "status"
    const val DEFINITION = "definition"
    const val STATE = "state"
}

/**
 * Bucket assignment, ordinal UTF-8 record ordering, and canonical `contentHash` helpers (Section 4.5).
 */
object SyncBuckets {
    const val BUCKET_COUNT = 256
    private val BUCKET_REGEX = Regex("^[0-9a-f]{2}$")

    /** `hex(SHA-256(utf8(entityType + "\n" + entityKey))[0])` (2 lowercase hex chars). */
    fun bucketFor(entityType: String, entityKey: String): String {
        require(entityType.isNotEmpty()) { "entityType must not be empty" }
        require(entityKey.isNotEmpty()) { "entityKey must not be empty" }
        val hash = SyncCrypto.sha256("$entityType\n$entityKey".toByteArray(Charsets.UTF_8))
        return SyncCrypto.encodeHex(hash, offset = 0, length = 1)
    }

    fun isValidBucket(bucket: String): Boolean = BUCKET_REGEX.matches(bucket)

    fun requireValidBucket(bucket: String): String {
        require(isValidBucket(bucket)) { "Bucket must be 2 lowercase hex chars (got '$bucket')" }
        return bucket
    }

    /** Ordinal UTF-8 byte comparison of `entityType + "\n" + entityKey` per Section 4.5. */
    fun compareRecordKeys(entityTypeA: String, entityKeyA: String, entityTypeB: String, entityKeyB: String): Int {
        val bytesA = "$entityTypeA\n$entityKeyA".toByteArray(Charsets.UTF_8)
        val bytesB = "$entityTypeB\n$entityKeyB".toByteArray(Charsets.UTF_8)
        val minLen = minOf(bytesA.size, bytesB.size)
        for (i in 0 until minLen) {
            val a = bytesA[i].toInt() and 0xFF
            val b = bytesB[i].toInt() and 0xFF
            if (a != b) return a - b
        }
        return bytesA.size - bytesB.size
    }

    fun compareRecordOrder(a: SyncRecord, b: SyncRecord): Int =
        compareRecordKeys(a.entityType, a.entityKey, b.entityType, b.entityKey)

    /** `hex(SHA-256(canonicalBytes))` (64 lowercase hex chars). */
    fun contentHash(canonicalBytes: ByteArray): String = SyncCrypto.encodeHex(SyncCrypto.sha256(canonicalBytes))
}

/**
 * Independent last-writer-wins register `{ "hlc": ..., "value": { ... } }` for one field group (Section 4.5).
 */
data class SyncGroupRegister(val hlc: String, val value: JsonObject) {
    init {
        require(hlc.isNotEmpty()) { "Group register hlc must not be empty" }
        CanonicalJson.validateElement(value)
    }

    fun toJsonObject(): JsonObject = JsonObject(
        mapOf(
            "hlc" to JsonPrimitive(hlc),
            "value" to value
        )
    )

    fun canonicalValueBytes(): ByteArray = CanonicalJson.encodeToBytes(value)

    companion object {
        fun fromJsonObject(obj: JsonObject): SyncGroupRegister {
            val hlcPrimitive = obj["hlc"] as? JsonPrimitive
                ?: throw IllegalArgumentException("Group register missing string 'hlc'")
            require(hlcPrimitive.isString) { "Group register 'hlc' must be a string" }
            val valueObj = obj["value"] as? JsonObject
                ?: throw IllegalArgumentException("Group register missing object 'value'")
            return SyncGroupRegister(hlc = hlcPrimitive.content, value = valueObj)
        }
    }
}

/**
 * Wire and replica-store record `{ entityKey, entityType, groups }` (Section 4.5).
 *
 * Unknown [entityType]s, unknown group names, and unknown fields inside group values are preserved verbatim.
 */
data class SyncRecord(val entityType: String, val entityKey: String, val groups: Map<String, SyncGroupRegister>) {
    init {
        require(entityType.isNotEmpty()) { "SyncRecord entityType must not be empty" }
        require(entityKey.isNotEmpty()) { "SyncRecord entityKey must not be empty" }
        require(groups.isNotEmpty()) { "SyncRecord must have at least one group" }
    }

    val knownEntityType: SyncEntityType?
        get() = SyncEntityType.fromWireName(entityType)

    val bucket: String
        get() = SyncBuckets.bucketFor(entityType, entityKey)

    val maxHlc: String
        get() = groups.values.maxOf { it.hlc }

    fun toJsonObject(): JsonObject = JsonObject(
        mapOf(
            "entityKey" to JsonPrimitive(entityKey),
            "entityType" to JsonPrimitive(entityType),
            "groups" to JsonObject(groups.mapValues { (_, register) -> register.toJsonObject() })
        )
    )

    fun toCanonicalJson(): String = CanonicalJson.encodeToString(toJsonObject())

    fun toCanonicalBytes(): ByteArray = CanonicalJson.encodeToBytes(toJsonObject())

    companion object {
        fun fromJsonObject(obj: JsonObject): SyncRecord {
            val typePrimitive = obj["entityType"] as? JsonPrimitive
                ?: throw IllegalArgumentException("SyncRecord missing 'entityType'")
            require(typePrimitive.isString) { "SyncRecord 'entityType' must be a string" }
            val keyPrimitive = obj["entityKey"] as? JsonPrimitive
                ?: throw IllegalArgumentException("SyncRecord missing 'entityKey'")
            require(keyPrimitive.isString) { "SyncRecord 'entityKey' must be a string" }
            val groupsObj = obj["groups"] as? JsonObject
                ?: throw IllegalArgumentException("SyncRecord missing 'groups' object")

            val parsedGroups = LinkedHashMap<String, SyncGroupRegister>(groupsObj.size)
            for ((groupName, groupElement) in groupsObj) {
                require(groupName.isNotEmpty()) { "Group name must not be empty" }
                val groupObj = groupElement as? JsonObject
                    ?: throw IllegalArgumentException("Group '$groupName' must be a JSON object")
                parsedGroups[groupName] = SyncGroupRegister.fromJsonObject(groupObj)
            }
            return SyncRecord(
                entityType = typePrimitive.content,
                entityKey = keyPrimitive.content,
                groups = parsedGroups
            )
        }

        fun fromCanonicalJson(json: String): SyncRecord = fromJsonObject(CanonicalJson.parseObject(json))
    }
}

/**
 * Canonical bucket segment `{ "bucket": "<2-hex>", "records": [...], "schemaVersion": 1 }` (Section 4.5).
 *
 * Records are normalized into ordinal UTF-8 byte order of `entityType + "\n" + entityKey` on construction, so
 * any permutation of the same record set produces byte-identical canonical bytes and an identical [contentHash].
 */
data class SyncBucketSegment(
    val bucket: String,
    val records: List<SyncRecord>,
    val schemaVersion: Int = SCHEMA_VERSION
) {
    val canonicalRecords: List<SyncRecord>

    init {
        SyncBuckets.requireValidBucket(bucket)
        require(schemaVersion >= 1) { "schemaVersion must be >= 1 (got $schemaVersion)" }
        val seen = HashSet<Pair<String, String>>(records.size)
        for (record in records) {
            val recordBucket = record.bucket
            require(recordBucket == bucket) {
                "Record (${record.entityType}, ${record.entityKey}) hashes to bucket '$recordBucket', " +
                    "expected '$bucket'"
            }
            require(seen.add(record.entityType to record.entityKey)) {
                "Duplicate record (${record.entityType}, ${record.entityKey}) in bucket '$bucket'"
            }
        }
        canonicalRecords = records.sortedWith(SyncBuckets::compareRecordOrder)
    }

    fun toJsonObject(): JsonObject = JsonObject(
        mapOf(
            "bucket" to JsonPrimitive(bucket),
            "records" to JsonArray(canonicalRecords.map { it.toJsonObject() }),
            "schemaVersion" to JsonPrimitive(schemaVersion)
        )
    )

    fun toCanonicalJson(): String = CanonicalJson.encodeToString(toJsonObject())

    fun toCanonicalBytes(): ByteArray = CanonicalJson.encodeToBytes(toJsonObject())

    fun contentHash(): String = SyncBuckets.contentHash(toCanonicalBytes())

    companion object {
        const val SCHEMA_VERSION = 1

        fun fromJsonObject(obj: JsonObject): SyncBucketSegment {
            val bucketPrimitive = obj["bucket"] as? JsonPrimitive
                ?: throw IllegalArgumentException("Segment missing 'bucket'")
            require(bucketPrimitive.isString) { "Segment 'bucket' must be a string" }
            val versionPrimitive = obj["schemaVersion"] as? JsonPrimitive
                ?: throw IllegalArgumentException("Segment missing 'schemaVersion'")
            require(!versionPrimitive.isString) { "Segment 'schemaVersion' must be an integer" }
            val schemaVersion = versionPrimitive.jsonPrimitive.intOrNull
                ?: throw IllegalArgumentException("Segment 'schemaVersion' must be an integer")
            val recordsArray = obj["records"] as? JsonArray
                ?: throw IllegalArgumentException("Segment missing 'records' array")

            val records = recordsArray.map { element ->
                val recordObj = element as? JsonObject
                    ?: throw IllegalArgumentException("Segment record entry must be a JSON object")
                SyncRecord.fromJsonObject(recordObj)
            }
            return SyncBucketSegment(
                bucket = bucketPrimitive.content,
                records = records,
                schemaVersion = schemaVersion
            )
        }

        fun fromCanonicalBytes(bytes: ByteArray): SyncBucketSegment =
            fromJsonObject(CanonicalJson.parseObject(bytes.toString(Charsets.UTF_8)))
    }
}
