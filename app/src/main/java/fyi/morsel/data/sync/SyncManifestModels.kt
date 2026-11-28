package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

enum class SyncDeviceStatus {
    ACTIVE,
    LEFT;

    companion object {
        fun fromWireName(raw: String): SyncDeviceStatus = entries.firstOrNull { it.name == raw }
            ?: throw IllegalArgumentException("Unknown SyncDeviceStatus '$raw'")
    }
}

/**
 * Plaintext, MAC-authenticated pointer stored at `<sync-root>/morsel-vault.json` (Section 4.2).
 */
data class SyncVaultPointer(
    val protocolVersion: Int = SyncKeyHierarchy.PROTOCOL_VERSION,
    val vaultId: String,
    val mac: String
) {
    init {
        require(protocolVersion >= 1) { "protocolVersion must be >= 1 (got $protocolVersion)" }
        SyncCrypto.requireCanonicalUuid(vaultId, "vaultId")
        require(SyncCrypto.decodeLowercaseHexOrNull(mac, SyncKeyHierarchy.POINTER_MAC_BYTES) != null) {
            "mac must be 64 lowercase hex chars"
        }
    }

    fun toJsonObject(): JsonObject = JsonObject(
        mapOf(
            "mac" to JsonPrimitive(mac),
            "protocolVersion" to JsonPrimitive(protocolVersion),
            "vaultId" to JsonPrimitive(vaultId)
        )
    )

    fun toCanonicalBytes(): ByteArray = CanonicalJson.encodeToBytes(toJsonObject())

    companion object {
        fun fromCanonicalBytes(bytes: ByteArray): SyncVaultPointer =
            fromJsonObject(CanonicalJson.parseObject(bytes.toString(Charsets.UTF_8)))

        fun fromJsonObject(obj: JsonObject): SyncVaultPointer {
            val version = obj.requireInt("protocolVersion")
            val vaultId = obj.requireString("vaultId")
            val mac = obj.requireString("mac")
            return SyncVaultPointer(protocolVersion = version, vaultId = vaultId, mac = mac)
        }
    }
}

/**
 * Per-bucket descriptor inside a [SyncDeviceManifest] (Section 4.4).
 */
data class SyncManifestBucketEntry(
    val contentHash: String,
    val recordCount: Int,
    val segmentId: String,
    val ciphertextSha256: String,
    val ciphertextLength: Long
) {
    init {
        require(SyncCrypto.decodeLowercaseHexOrNull(contentHash, SyncCrypto.SHA256_BYTES) != null) {
            "contentHash must be 64 lowercase hex chars"
        }
        require(recordCount > 0) { "recordCount must be > 0 (empty buckets are omitted; got $recordCount)" }
        require(SyncCrypto.decodeLowercaseHexOrNull(segmentId, 16) != null) {
            "segmentId must be 32 lowercase hex chars"
        }
        require(SyncCrypto.decodeLowercaseHexOrNull(ciphertextSha256, SyncCrypto.SHA256_BYTES) != null) {
            "ciphertextSha256 must be 64 lowercase hex chars"
        }
        require(ciphertextLength > 0L) { "ciphertextLength must be > 0 (got $ciphertextLength)" }
    }

    fun toJsonObject(): JsonObject = JsonObject(
        mapOf(
            "ciphertextLength" to JsonPrimitive(ciphertextLength),
            "ciphertextSha256" to JsonPrimitive(ciphertextSha256),
            "contentHash" to JsonPrimitive(contentHash),
            "recordCount" to JsonPrimitive(recordCount),
            "segmentId" to JsonPrimitive(segmentId)
        )
    )

    companion object {
        fun fromJsonObject(obj: JsonObject): SyncManifestBucketEntry = SyncManifestBucketEntry(
            contentHash = obj.requireString("contentHash"),
            recordCount = obj.requireInt("recordCount"),
            segmentId = obj.requireString("segmentId"),
            ciphertextSha256 = obj.requireString("ciphertextSha256"),
            ciphertextLength = obj.requireLong("ciphertextLength")
        )
    }
}

/**
 * Single-writer device manifest stored at `vaults/<vaultId>/devices/<deviceHash>.mdev` (Section 4.4).
 */
data class SyncDeviceManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val minWriterSchemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val deviceId: String,
    val displayName: String,
    val platform: String = PLATFORM_ANDROID,
    val status: SyncDeviceStatus = SyncDeviceStatus.ACTIVE,
    val manifestSeq: Long,
    val publishedAtMs: Long,
    val coveredManifests: Map<String, Long> = emptyMap(),
    val removedDevices: List<String> = emptyList(),
    val buckets: Map<String, SyncManifestBucketEntry> = emptyMap()
) {
    init {
        require(schemaVersion >= 1) { "schemaVersion must be >= 1 (got $schemaVersion)" }
        require(minWriterSchemaVersion >= 1) {
            "minWriterSchemaVersion must be >= 1 (got $minWriterSchemaVersion)"
        }
        SyncCrypto.requireCanonicalUuid(deviceId, "deviceId")
        require(displayName.isNotBlank()) { "displayName must not be blank" }
        require(platform.isNotBlank()) { "platform must not be blank" }
        require(manifestSeq >= 1L) { "manifestSeq must be >= 1 (got $manifestSeq)" }
        require(publishedAtMs >= 0L) { "publishedAtMs must be >= 0 (got $publishedAtMs)" }
        for ((peerId, seq) in coveredManifests) {
            SyncCrypto.requireCanonicalUuid(peerId, "coveredManifests key")
            require(seq >= 1L) { "coveredManifests[$peerId] must be >= 1 (got $seq)" }
        }
        for (removedId in removedDevices) {
            SyncCrypto.requireCanonicalUuid(removedId, "removedDevices entry")
        }
        for (bucket in buckets.keys) {
            SyncBuckets.requireValidBucket(bucket)
        }
    }

    fun toJsonObject(): JsonObject = JsonObject(
        mapOf(
            "buckets" to JsonObject(buckets.mapValues { (_, entry) -> entry.toJsonObject() }),
            "coveredManifests" to JsonObject(coveredManifests.mapValues { (_, seq) -> JsonPrimitive(seq) }),
            "deviceId" to JsonPrimitive(deviceId),
            "displayName" to JsonPrimitive(displayName),
            "manifestSeq" to JsonPrimitive(manifestSeq),
            "minWriterSchemaVersion" to JsonPrimitive(minWriterSchemaVersion),
            "platform" to JsonPrimitive(platform),
            "publishedAtMs" to JsonPrimitive(publishedAtMs),
            "removedDevices" to JsonArray(removedDevices.distinct().sorted().map { JsonPrimitive(it) }),
            "schemaVersion" to JsonPrimitive(schemaVersion),
            "status" to JsonPrimitive(status.name)
        )
    )

    fun toCanonicalBytes(): ByteArray = CanonicalJson.encodeToBytes(toJsonObject())

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val PLATFORM_ANDROID = "ANDROID"

        fun fromCanonicalBytes(bytes: ByteArray): SyncDeviceManifest =
            fromJsonObject(CanonicalJson.parseObject(bytes.toString(Charsets.UTF_8)))

        fun fromJsonObject(obj: JsonObject): SyncDeviceManifest {
            val coveredObj = obj["coveredManifests"] as? JsonObject
                ?: throw IllegalArgumentException("Manifest missing 'coveredManifests' object")
            val covered = LinkedHashMap<String, Long>(coveredObj.size)
            for ((peerId, seqElement) in coveredObj) {
                val primitive = seqElement as? JsonPrimitive
                    ?: throw IllegalArgumentException("coveredManifests[$peerId] must be an integer")
                require(!primitive.isString) { "coveredManifests[$peerId] must be an integer" }
                val seq = primitive.longOrNull
                    ?: throw IllegalArgumentException("coveredManifests[$peerId] must be an integer")
                covered[peerId] = seq
            }

            val removedArray = obj["removedDevices"] as? JsonArray
                ?: throw IllegalArgumentException("Manifest missing 'removedDevices' array")
            val removed = removedArray.map { element ->
                val primitive = element as? JsonPrimitive
                    ?: throw IllegalArgumentException("removedDevices entry must be a string")
                require(primitive.isString) { "removedDevices entry must be a string" }
                primitive.content
            }

            val bucketsObj = obj["buckets"] as? JsonObject
                ?: throw IllegalArgumentException("Manifest missing 'buckets' object")
            val buckets = LinkedHashMap<String, SyncManifestBucketEntry>(bucketsObj.size)
            for ((bucketName, entryElement) in bucketsObj) {
                val entryObj = entryElement as? JsonObject
                    ?: throw IllegalArgumentException("buckets[$bucketName] must be an object")
                buckets[bucketName] = SyncManifestBucketEntry.fromJsonObject(entryObj)
            }

            return SyncDeviceManifest(
                schemaVersion = obj.requireInt("schemaVersion"),
                minWriterSchemaVersion = obj.requireInt("minWriterSchemaVersion"),
                deviceId = obj.requireString("deviceId"),
                displayName = obj.requireString("displayName"),
                platform = obj.requireString("platform"),
                status = SyncDeviceStatus.fromWireName(obj.requireString("status")),
                manifestSeq = obj.requireLong("manifestSeq"),
                publishedAtMs = obj.requireLong("publishedAtMs"),
                coveredManifests = covered,
                removedDevices = removed,
                buckets = buckets
            )
        }
    }
}

/**
 * Bounded GZIP compression/decompression helpers for `.mdev` and `.mseg` payloads (Section 4.3).
 */
object SyncWireCompression {
    const val MAX_MANIFEST_UNCOMPRESSED_BYTES = 16 * 1024 * 1024
    const val MAX_SEGMENT_UNCOMPRESSED_BYTES = 64 * 1024 * 1024

    fun gzip(plaintext: ByteArray): ByteArray {
        val output = ByteArrayOutputStream(maxOf(64, plaintext.size / 2))
        GZIPOutputStream(output).use { gz ->
            gz.write(plaintext)
        }
        return output.toByteArray()
    }

    fun gunzip(compressed: ByteArray, maxUncompressedBytes: Int): ByteArray {
        require(maxUncompressedBytes > 0) { "maxUncompressedBytes must be > 0" }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gz ->
            while (true) {
                val read = gz.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxUncompressedBytes) {
                    throw IOException("GZIP payload exceeds maximum decompressed size ($maxUncompressedBytes bytes)")
                }
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }
}

private fun JsonObject.requireString(key: String): String {
    val primitive = this[key] as? JsonPrimitive
        ?: throw IllegalArgumentException("Missing string field '$key'")
    require(primitive.isString) { "Field '$key' must be a string" }
    return primitive.content
}

private fun JsonObject.requireInt(key: String): Int {
    val primitive = this[key] as? JsonPrimitive
        ?: throw IllegalArgumentException("Missing integer field '$key'")
    require(!primitive.isString) { "Field '$key' must be an integer" }
    return primitive.intOrNull ?: throw IllegalArgumentException("Field '$key' must be an integer")
}

private fun JsonObject.requireLong(key: String): Long {
    val primitive = this[key] as? JsonPrimitive
        ?: throw IllegalArgumentException("Missing integer field '$key'")
    require(!primitive.isString) { "Field '$key' must be an integer" }
    return primitive.longOrNull ?: throw IllegalArgumentException("Field '$key' must be an integer")
}
