package fyi.morsel.data.sync

/**
 * State-based per-group CRDT merge for Morsel Sync v1 (specs/device-sync.md Section 5.4).
 *
 * For each field group present in either copy, the register with the greater `hlc` wins; equal `hlc`s tie-break
 * by greater canonical UTF-8 value bytes. Unknown entity types, unknown group names, and unknown fields inside
 * group values are merged and preserved verbatim.
 *
 * All operations are commutative, associative, and idempotent by construction.
 */
object SyncRecordMerger {
    fun mergeRegister(a: SyncGroupRegister, b: SyncGroupRegister): SyncGroupRegister {
        val hlcCmp = a.hlc.compareTo(b.hlc)
        if (hlcCmp > 0) return a
        if (hlcCmp < 0) return b
        return if (compareUnsignedBytes(a.canonicalValueBytes(), b.canonicalValueBytes()) >= 0) a else b
    }

    fun mergeRecord(a: SyncRecord, b: SyncRecord): SyncRecord {
        require(a.entityType == b.entityType && a.entityKey == b.entityKey) {
            "Cannot merge records with different keys: (${a.entityType}, ${a.entityKey}) vs " +
                "(${b.entityType}, ${b.entityKey})"
        }
        val allGroupNames = (a.groups.keys + b.groups.keys).sorted()
        val mergedGroups = LinkedHashMap<String, SyncGroupRegister>(allGroupNames.size)
        for (name in allGroupNames) {
            val regA = a.groups[name]
            val regB = b.groups[name]
            mergedGroups[name] = when {
                regA != null && regB != null -> mergeRegister(regA, regB)
                regA != null -> regA
                else -> checkNotNull(regB)
            }
        }
        return SyncRecord(
            entityType = a.entityType,
            entityKey = a.entityKey,
            groups = mergedGroups
        )
    }

    /**
     * Merges [incoming] into an optional [existing] record, returning `(mergedRecord, changed)` where `changed`
     * is `true` iff [existing] was `null` or the merged canonical bytes differ from [existing].
     */
    fun mergeInto(existing: SyncRecord?, incoming: SyncRecord): Pair<SyncRecord, Boolean> {
        if (existing == null) return incoming to true
        val merged = mergeRecord(existing, incoming)
        val changed = !existing.toCanonicalBytes().contentEquals(merged.toCanonicalBytes())
        return merged to changed
    }

    fun mergeRecords(a: Collection<SyncRecord>, b: Collection<SyncRecord>): List<SyncRecord> {
        val byKey = LinkedHashMap<Pair<String, String>, SyncRecord>(a.size + b.size)
        for (record in a) {
            val key = record.entityType to record.entityKey
            val prev = byKey[key]
            byKey[key] = if (prev == null) record else mergeRecord(prev, record)
        }
        for (record in b) {
            val key = record.entityType to record.entityKey
            val prev = byKey[key]
            byKey[key] = if (prev == null) record else mergeRecord(prev, record)
        }
        return byKey.values.sortedWith(SyncBuckets::compareRecordOrder)
    }

    fun mergeBucket(a: SyncBucketSegment, b: SyncBucketSegment): SyncBucketSegment {
        require(a.bucket == b.bucket) {
            "Cannot merge segments from different buckets: '${a.bucket}' vs '${b.bucket}'"
        }
        return SyncBucketSegment(
            bucket = a.bucket,
            records = mergeRecords(a.canonicalRecords, b.canonicalRecords),
            schemaVersion = maxOf(a.schemaVersion, b.schemaVersion)
        )
    }

    private fun compareUnsignedBytes(a: ByteArray, b: ByteArray): Int {
        val minLen = minOf(a.size, b.size)
        for (i in 0 until minLen) {
            val av = a[i].toInt() and 0xFF
            val bv = b[i].toInt() and 0xFF
            if (av != bv) return av - bv
        }
        return a.size - b.size
    }
}
