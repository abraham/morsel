package fyi.morsel.data.sync

import java.util.Locale

enum class Bip39Error {
    INVALID_WORD_COUNT,
    UNKNOWN_WORD,
    INVALID_CHECKSUM
}

class Bip39Exception(val error: Bip39Error, message: String) : IllegalArgumentException(message)

sealed interface Bip39ValidationResult {
    data object Valid : Bip39ValidationResult

    data class InvalidWordCount(val actualCount: Int) : Bip39ValidationResult

    data class UnknownWords(val invalidIndices: List<Int>) : Bip39ValidationResult

    data object InvalidChecksum : Bip39ValidationResult
}

/**
 * BIP-39 English 256-bit entropy <-> 24-word mnemonic codec (specs/device-sync.md Section 3.2).
 *
 * Implements strictly the raw 32-byte entropy <-> 24-word mapping (256 bits + 8-bit SHA-256 checksum = 264 bits,
 * 11 bits per word). There is intentionally NO PBKDF2 seed derivation and NO BIP-39 passphrase.
 */
object Bip39Codec {
    const val ENTROPY_BYTES = 32
    const val WORD_COUNT = 24
    const val WORD_LIST_SIZE = 2048
    const val WORD_LIST_RESOURCE = "sync/bip39_english.txt"
    private const val CHECKSUM_BYTES = 1
    private const val COMBINED_BYTES = ENTROPY_BYTES + CHECKSUM_BYTES
    private const val BITS_PER_WORD = 11
    private const val BITS_PER_BYTE = 8
    private const val BYTE_MASK = 0xFF
    private const val DEFAULT_SUGGESTION_LIMIT = 6

    private val WHITESPACE_REGEX = Regex("\\s+")

    private val wordList: List<String> by lazy {
        val stream = checkNotNull(Bip39Codec::class.java.classLoader?.getResourceAsStream(WORD_LIST_RESOURCE)) {
            "Bundled BIP-39 English word list resource '$WORD_LIST_RESOURCE' is missing"
        }
        val words = stream.bufferedReader(Charsets.UTF_8).use { reader ->
            reader.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
        }
        check(words.size == WORD_LIST_SIZE) {
            "Expected $WORD_LIST_SIZE BIP-39 words (got ${words.size})"
        }
        words
    }

    private val wordIndex: Map<String, Int> by lazy {
        HashMap<String, Int>(WORD_LIST_SIZE * 2).apply {
            wordList.forEachIndexed { index, word -> put(word, index) }
        }
    }

    /** Encodes a 32-byte `vaultKey` into its 24-word BIP-39 English mnemonic list. */
    fun encode(entropy: ByteArray): List<String> {
        require(entropy.size == ENTROPY_BYTES) {
            "BIP-39 entropy must be exactly $ENTROPY_BYTES bytes (got ${entropy.size})"
        }
        val sha256 = SyncCrypto.sha256(entropy)
        val combined = ByteArray(COMBINED_BYTES)
        try {
            entropy.copyInto(combined, destinationOffset = 0)
            combined[ENTROPY_BYTES] = sha256[0]

            val words = ArrayList<String>(WORD_COUNT)
            for (wordPos in 0 until WORD_COUNT) {
                var index = 0
                val bitStart = wordPos * BITS_PER_WORD
                for (bitOffset in 0 until BITS_PER_WORD) {
                    val bitPos = bitStart + bitOffset
                    val byteVal = combined[bitPos ushr 3].toInt() and BYTE_MASK
                    val bit = (byteVal ushr (BITS_PER_BYTE - 1 - (bitPos and 7))) and 1
                    index = (index shl 1) or bit
                }
                words += wordList[index]
            }
            return words
        } finally {
            sha256.fill(0)
            combined.fill(0)
        }
    }

    /** Encodes a 32-byte `vaultKey` into a single space-separated 24-word BIP-39 English phrase. */
    fun encodeToPhrase(entropy: ByteArray): String = encode(entropy).joinToString(separator = " ")

    /**
     * Decodes 24 BIP-39 English words back into the 32-byte `vaultKey`, rejecting wrong word counts, unknown
     * words, or checksum mismatches. Callers MUST zero the returned array in a `finally` block.
     */
    fun decode(words: List<String>): ByteArray {
        if (words.size != WORD_COUNT) {
            throw Bip39Exception(
                Bip39Error.INVALID_WORD_COUNT,
                "Recovery phrase must contain exactly $WORD_COUNT words (got ${words.size})"
            )
        }

        val indices = IntArray(WORD_COUNT)
        val combined = ByteArray(COMBINED_BYTES)
        var entropy: ByteArray? = null
        var sha256: ByteArray? = null
        var succeeded = false
        try {
            for (i in 0 until WORD_COUNT) {
                val normalized = normalizeWord(words[i])
                val index = wordIndex[normalized]
                    ?: throw Bip39Exception(Bip39Error.UNKNOWN_WORD, "Unknown BIP-39 word at position ${i + 1}")
                indices[i] = index
            }

            for (wordPos in 0 until WORD_COUNT) {
                val index = indices[wordPos]
                val bitStart = wordPos * BITS_PER_WORD
                for (bitOffset in 0 until BITS_PER_WORD) {
                    if (((index ushr (BITS_PER_WORD - 1 - bitOffset)) and 1) != 0) {
                        val bitPos = bitStart + bitOffset
                        val byteIdx = bitPos ushr 3
                        val bitMask = 1 shl (BITS_PER_BYTE - 1 - (bitPos and 7))
                        combined[byteIdx] = (combined[byteIdx].toInt() or bitMask).toByte()
                    }
                }
            }

            entropy = combined.copyOfRange(0, ENTROPY_BYTES)
            val expectedChecksum = combined[ENTROPY_BYTES]
            sha256 = SyncCrypto.sha256(entropy)
            if (sha256[0] != expectedChecksum) {
                throw Bip39Exception(Bip39Error.INVALID_CHECKSUM, "Recovery phrase checksum is invalid")
            }
            succeeded = true
            return entropy
        } finally {
            indices.fill(0)
            combined.fill(0)
            sha256?.fill(0)
            if (!succeeded) {
                entropy?.fill(0)
            }
        }
    }

    /** Splits [phrase] on whitespace and decodes via [decode]. Callers MUST zero the returned array in `finally`. */
    fun decodePhrase(phrase: String): ByteArray = decode(splitPhrase(phrase))

    /** Live validation for the recovery phrase entry UI; zeroes temporary entropy before returning. */
    fun validate(words: List<String>): Bip39ValidationResult {
        if (words.size != WORD_COUNT) {
            return Bip39ValidationResult.InvalidWordCount(words.size)
        }
        val invalidIndices = ArrayList<Int>()
        for (i in words.indices) {
            if (!isValidWord(words[i])) {
                invalidIndices += i
            }
        }
        if (invalidIndices.isNotEmpty()) {
            return Bip39ValidationResult.UnknownWords(invalidIndices)
        }
        return try {
            val entropy = decode(words)
            entropy.fill(0)
            Bip39ValidationResult.Valid
        } catch (e: Bip39Exception) {
            when (e.error) {
                Bip39Error.INVALID_WORD_COUNT -> Bip39ValidationResult.InvalidWordCount(words.size)
                Bip39Error.UNKNOWN_WORD -> Bip39ValidationResult.UnknownWords(emptyList())
                Bip39Error.INVALID_CHECKSUM -> Bip39ValidationResult.InvalidChecksum
            }
        }
    }

    fun validatePhrase(phrase: String): Bip39ValidationResult = validate(splitPhrase(phrase))

    fun isValidWord(word: String): Boolean = wordIndex.containsKey(normalizeWord(word))

    /** Returns up to [limit] sorted BIP-39 English words starting with [prefix] for recovery phrase autocomplete. */
    fun suggestWords(prefix: String, limit: Int = DEFAULT_SUGGESTION_LIMIT): List<String> {
        require(limit >= 0) { "Suggestion limit must be non-negative (got $limit)" }
        val normalized = normalizeWord(prefix)
        if (normalized.isEmpty() || limit == 0) return emptyList()

        // Binary search the sorted 2048-word list for the first word >= normalized.
        val rawIndex = wordList.binarySearch(normalized)
        var start = if (rawIndex >= 0) rawIndex else -(rawIndex + 1)
        val results = ArrayList<String>(minOf(limit, 8))
        while (start < wordList.size && results.size < limit) {
            val candidate = wordList[start]
            if (!candidate.startsWith(normalized)) break
            results += candidate
            start += 1
        }
        return results
    }

    fun splitPhrase(phrase: String): List<String> {
        val trimmed = phrase.trim()
        if (trimmed.isEmpty()) return emptyList()
        return trimmed.split(WHITESPACE_REGEX)
    }

    private fun normalizeWord(word: String): String = word.trim().lowercase(Locale.ROOT)
}
