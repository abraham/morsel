package fyi.morsel.data.sync

import kotlin.random.Random
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Bip39CodecTest {
    @Serializable
    private data class Bip39VectorFile(
        val protocolVersion: Int,
        val wordListSha256: String,
        val cases: List<Bip39VectorCase>
    )

    @Serializable
    private data class Bip39VectorCase(val name: String, val entropyHex: String, val mnemonic: String)

    @Test
    fun goldenVectors_matchWordListHashAndOfficial256BitRoundTrips() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("sync/vectors/bip39.json")) {
            "Missing sync/vectors/bip39.json test resource"
        }
        val vectors = stream.bufferedReader(Charsets.UTF_8).use {
            Json.decodeFromString<Bip39VectorFile>(it.readText())
        }
        assertEquals(SyncKeyHierarchy.PROTOCOL_VERSION, vectors.protocolVersion)

        // Verify the bundled English wordlist matches the official BIP-39 SHA-256 hash.
        val wordListStream = checkNotNull(
            Bip39Codec::class.java.classLoader?.getResourceAsStream(Bip39Codec.WORD_LIST_RESOURCE)
        )
        val wordListBytes = wordListStream.use { it.readBytes() }
        assertEquals(vectors.wordListSha256, SyncCrypto.encodeHex(SyncCrypto.sha256(wordListBytes)))

        for (case in vectors.cases) {
            val entropy = checkNotNull(SyncCrypto.decodeLowercaseHexOrNull(case.entropyHex, 32))
            val encodedPhrase = Bip39Codec.encodeToPhrase(entropy)
            assertEquals("${case.name}: encode", case.mnemonic, encodedPhrase)

            val decoded = Bip39Codec.decodePhrase(case.mnemonic)
            try {
                assertArrayEquals("${case.name}: decode", entropy, decoded)
            } finally {
                decoded.fill(0)
            }
            assertEquals(Bip39ValidationResult.Valid, Bip39Codec.validatePhrase(case.mnemonic))
        }
    }

    @Test
    fun roundTrip_preservesRandom256BitKeysAndNormalizesWhitespaceAndCase() {
        val rng = Random(20261127L)
        repeat(64) {
            val entropy = rng.nextBytes(32)
            val words = Bip39Codec.encode(entropy)
            assertEquals(24, words.size)

            // Extra spaces, newlines, tabs, and uppercase normalize cleanly on decode.
            val messyPhrase = "  " + words.joinToString(separator = "  \n\t ") { it.uppercase() } + "  "
            val decoded = Bip39Codec.decodePhrase(messyPhrase)
            try {
                assertArrayEquals(entropy, decoded)
            } finally {
                decoded.fill(0)
            }
        }
    }

    @Test
    fun checksumAndInputValidation_rejectsCorruptedWordWrongCountAndUnknownWords() {
        val validWords = Bip39Codec.encode(ByteArray(32))
        assertEquals("art", validWords.last())

        // Changing the final word (art -> abandon) breaks the 8-bit SHA-256 checksum.
        val badChecksum = validWords.dropLast(1) + "abandon"
        val checksumError = assertThrows(Bip39Exception::class.java) { Bip39Codec.decode(badChecksum) }
        assertEquals(Bip39Error.INVALID_CHECKSUM, checksumError.error)
        assertEquals(Bip39ValidationResult.InvalidChecksum, Bip39Codec.validate(badChecksum))

        // Swapping two different words also fails checksum validation.
        val nonUniform = Bip39Codec.encode(ByteArray(32) { it.toByte() }).toMutableList()
        val tmp = nonUniform[0]
        nonUniform[0] = nonUniform[1]
        nonUniform[1] = tmp
        val swapError = assertThrows(Bip39Exception::class.java) { Bip39Codec.decode(nonUniform) }
        assertEquals(Bip39Error.INVALID_CHECKSUM, swapError.error)

        // Wrong word count (12 words, 23 words, 25 words, empty) rejected.
        for (badList in listOf(emptyList(), validWords.take(12), validWords.take(23), validWords + "abandon")) {
            val countError = assertThrows(Bip39Exception::class.java) { Bip39Codec.decode(badList) }
            assertEquals(Bip39Error.INVALID_WORD_COUNT, countError.error)
            assertEquals(Bip39ValidationResult.InvalidWordCount(badList.size), Bip39Codec.validate(badList))
        }

        // Unknown word rejected with exact offending index in validate().
        val withUnknown = validWords.toMutableList().apply {
            this[3] = "notaword"
            this[19] = "morsel"
        }
        val unknownError = assertThrows(Bip39Exception::class.java) { Bip39Codec.decode(withUnknown) }
        assertEquals(Bip39Error.UNKNOWN_WORD, unknownError.error)
        assertEquals(Bip39ValidationResult.UnknownWords(listOf(3, 19)), Bip39Codec.validate(withUnknown))

        // Non-32-byte entropy rejected on encode.
        assertThrows(IllegalArgumentException::class.java) { Bip39Codec.encode(ByteArray(16)) }
        assertThrows(IllegalArgumentException::class.java) { Bip39Codec.encode(ByteArray(24)) }
    }

    @Test
    fun prefixSuggestions_returnSortedMatchesAndHandleEdgeCases() {
        assertEquals(listOf("abandon", "ability", "able", "about"), Bip39Codec.suggestWords("ab", limit = 4))
        assertEquals(listOf("zoo"), Bip39Codec.suggestWords("ZOO"))
        assertEquals(listOf("abandon"), Bip39Codec.suggestWords("aban"))
        assertTrue(Bip39Codec.suggestWords("").isEmpty())
        assertTrue(Bip39Codec.suggestWords("   ").isEmpty())
        assertTrue(Bip39Codec.suggestWords("zzzz").isEmpty())
        assertTrue(Bip39Codec.suggestWords("ab", limit = 0).isEmpty())

        assertTrue(Bip39Codec.isValidWord("Abandon"))
        assertTrue(Bip39Codec.isValidWord("  zoo  "))
        assertFalse(Bip39Codec.isValidWord("morsel"))
    }
}
