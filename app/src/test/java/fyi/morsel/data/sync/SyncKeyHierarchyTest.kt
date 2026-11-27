package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncKeyHierarchyTest {
    @Serializable
    private data class KeyHierarchyVectorFile(val protocolVersion: Int, val cases: List<KeyHierarchyVectorCase>)

    @Serializable
    private data class KeyHierarchyVectorCase(
        val name: String,
        val inputs: KeyHierarchyInputs,
        val expected: KeyHierarchyExpected
    )

    @Serializable
    private data class KeyHierarchyInputs(
        val vaultId: String,
        val vaultKeyHex: String,
        val deviceId: String,
        val photoPlaintextHex: String,
        val fileSaltHex: String,
        val relativePath: String
    )

    @Serializable
    private data class KeyHierarchyExpected(
        val vaultIdBytesHex: String,
        val vaultMacKeyHex: String,
        val deviceIdKeyHex: String,
        val photoIdKeyHex: String,
        val fileMasterKeyHex: String,
        val pointerMac: String,
        val deviceHash: String,
        val photoSha256Hex: String,
        val blobId: String,
        val fileKeyHex: String
    )

    @Test
    fun hkdfSha256_matchesRfc5869AppendixATestCases() {
        // RFC 5869 Appendix A.1 — Basic test case with SHA-256
        val ikm1 = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b")
        val salt1 = hex("000102030405060708090a0b0c")
        val info1 = hex("f0f1f2f3f4f5f6f7f8f9")
        assertEquals(
            "077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5",
            SyncCrypto.encodeHex(HkdfSha256.extract(salt1, ikm1))
        )
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            SyncCrypto.encodeHex(HkdfSha256.deriveKey(ikm1, salt1, info1, length = 42))
        )

        // RFC 5869 Appendix A.2 — Longer inputs/outputs (> 32-byte salt/info/OKM)
        val ikm2 = hex(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f" +
                "202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f" +
                "404142434445464748494a4b4c4d4e4f"
        )
        val salt2 = hex(
            "606162636465666768696a6b6c6d6e6f707172737475767778797a7b7c7d7e7f" +
                "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f" +
                "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"
        )
        val info2 = hex(
            "b0b1b2b3b4b5b6b7b8b9babbbcbdbebfc0c1c2c3c4c5c6c7c8c9cacbcccdcecf" +
                "d0d1d2d3d4d5d6d7d8d9dadbdcdddedfe0e1e2e3e4e5e6e7e8e9eaebecedeeef" +
                "f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff"
        )
        assertEquals(
            "b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c" +
                "59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71" +
                "cc30c58179ec3e87c14c01d5c1f3434f1d87",
            SyncCrypto.encodeHex(HkdfSha256.deriveKey(ikm2, salt2, info2, length = 82))
        )

        // RFC 5869 Appendix A.3 — Zero-length salt and info
        val ikm3 = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b")
        assertEquals(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
            SyncCrypto.encodeHex(HkdfSha256.deriveKey(ikm3, ByteArray(0), ByteArray(0), length = 42))
        )
    }

    @Test
    fun goldenVectors_matchAllDerivedSubkeysAndIdentifiers() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("sync/vectors/key-hierarchy.json")) {
            "Missing sync/vectors/key-hierarchy.json test resource"
        }
        val vectorFile = stream.bufferedReader(Charsets.UTF_8).use { reader ->
            Json.decodeFromString<KeyHierarchyVectorFile>(reader.readText())
        }
        assertEquals(SyncKeyHierarchy.PROTOCOL_VERSION, vectorFile.protocolVersion)
        assertTrue(vectorFile.cases.isNotEmpty())

        for (case in vectorFile.cases) {
            val vaultKey = hex(case.inputs.vaultKeyHex)
            val photoBytes = hex(case.inputs.photoPlaintextHex)
            val fileSalt = hex(case.inputs.fileSaltHex)

            SyncVaultKeys.derive(case.inputs.vaultId, vaultKey).use { keys ->
                assertEquals(case.name, case.expected.vaultIdBytesHex, SyncCrypto.encodeHex(keys.vaultIdBytesCopy()))
                assertEquals(case.name, case.inputs.vaultId, SyncCrypto.bytesToUuid(keys.vaultIdBytesCopy()))

                val vaultMacKey = keys.vaultMacKeyCopy()
                val deviceIdKey = keys.deviceIdKeyCopy()
                val photoIdKey = keys.photoIdKeyCopy()
                val fileMasterKey = keys.fileMasterKeyCopy()
                val fileKey = keys.deriveFileKey(fileSalt, case.inputs.relativePath)
                try {
                    assertEquals("${case.name}: vaultMacKey", case.expected.vaultMacKeyHex, encode(vaultMacKey))
                    assertEquals("${case.name}: deviceIdKey", case.expected.deviceIdKeyHex, encode(deviceIdKey))
                    assertEquals("${case.name}: photoIdKey", case.expected.photoIdKeyHex, encode(photoIdKey))
                    assertEquals("${case.name}: fileMasterKey", case.expected.fileMasterKeyHex, encode(fileMasterKey))
                    assertEquals("${case.name}: fileKey", case.expected.fileKeyHex, encode(fileKey))
                } finally {
                    vaultMacKey.fill(0)
                    deviceIdKey.fill(0)
                    photoIdKey.fill(0)
                    fileMasterKey.fill(0)
                    fileKey.fill(0)
                }

                assertEquals("${case.name}: pointerMac", case.expected.pointerMac, keys.computeVaultPointerMac())
                assertTrue("${case.name}: verifyVaultPointerMac", keys.verifyVaultPointerMac(case.expected.pointerMac))
                assertTrue(
                    "${case.name}: standalone verifyVaultPointerMac",
                    SyncKeyHierarchy.verifyVaultPointerMac(case.inputs.vaultId, vaultKey, case.expected.pointerMac)
                )
                assertEquals(
                    "${case.name}: deviceHash",
                    case.expected.deviceHash,
                    keys.computeDeviceHash(case.inputs.deviceId)
                )
                assertEquals(32, keys.computeDeviceHash(case.inputs.deviceId).length)

                val photoSha256 = SyncCrypto.sha256(photoBytes)
                assertEquals("${case.name}: photoSha256", case.expected.photoSha256Hex, encode(photoSha256))
                assertEquals("${case.name}: blobId", case.expected.blobId, keys.computeBlobId(photoBytes))
                assertEquals(
                    "${case.name}: streaming blobId",
                    case.expected.blobId,
                    keys.computeBlobId(ByteArrayInputStream(photoBytes))
                )
                assertEquals(
                    "${case.name}: sha256 blobId",
                    case.expected.blobId,
                    keys.computeBlobIdFromSha256(photoSha256)
                )
                assertEquals(64, keys.computeBlobId(photoBytes).length)
            }
        }
    }

    @Test
    fun domainSeparation_isolatesSubkeysVaultsDevicesPhotosAndFilePaths() {
        val keyA = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        val keyB = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1e")
        val vaultId1 = "550e8400-e29b-41d4-a716-446655440000"
        val vaultId2 = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"
        val device1 = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
        val device2 = "123e4567-e89b-42d3-a456-426614174000"
        val photo = "identical-jpeg-bytes".toByteArray(Charsets.UTF_8)
        val salt1 = ByteArray(32) { it.toByte() }
        val salt2 = ByteArray(32) { (it + 1).toByte() }
        val path1 = "devices/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.mdev"
        val path2 = "segments/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/00-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb.mseg"

        SyncVaultKeys.derive(vaultId1, keyA).use { vault1KeyA ->
            // All four subkeys are distinct from each other and from the root vaultKey.
            val subkeys = setOf(
                encode(keyA),
                encode(vault1KeyA.vaultMacKeyCopy()),
                encode(vault1KeyA.deviceIdKeyCopy()),
                encode(vault1KeyA.photoIdKeyCopy()),
                encode(vault1KeyA.fileMasterKeyCopy())
            )
            assertEquals(5, subkeys.size)

            // Same vault, different devices -> different deviceHash.
            assertNotEquals(vault1KeyA.computeDeviceHash(device1), vault1KeyA.computeDeviceHash(device2))

            // Same vault, different path or salt -> different fileKey.
            assertNotEquals(
                encode(vault1KeyA.deriveFileKey(salt1, path1)),
                encode(vault1KeyA.deriveFileKey(salt1, path2))
            )
            assertNotEquals(
                encode(vault1KeyA.deriveFileKey(salt1, path1)),
                encode(vault1KeyA.deriveFileKey(salt2, path1))
            )

            // Same vaultKey, different vaultId -> completely separate subkeys, MAC, deviceHash, blobId, fileKey.
            SyncVaultKeys.derive(vaultId2, keyA).use { vault2KeyA ->
                assertNotEquals(encode(vault1KeyA.vaultMacKeyCopy()), encode(vault2KeyA.vaultMacKeyCopy()))
                assertNotEquals(encode(vault1KeyA.deviceIdKeyCopy()), encode(vault2KeyA.deviceIdKeyCopy()))
                assertNotEquals(encode(vault1KeyA.photoIdKeyCopy()), encode(vault2KeyA.photoIdKeyCopy()))
                assertNotEquals(encode(vault1KeyA.fileMasterKeyCopy()), encode(vault2KeyA.fileMasterKeyCopy()))
                assertNotEquals(vault1KeyA.computeVaultPointerMac(), vault2KeyA.computeVaultPointerMac())
                assertNotEquals(vault1KeyA.computeDeviceHash(device1), vault2KeyA.computeDeviceHash(device1))
                assertNotEquals(vault1KeyA.computeBlobId(photo), vault2KeyA.computeBlobId(photo))
                assertNotEquals(
                    encode(vault1KeyA.deriveFileKey(salt1, path1)),
                    encode(vault2KeyA.deriveFileKey(salt1, path1))
                )
            }

            // Same vaultId, different vaultKey (1-bit flip) -> completely separate outputs.
            SyncVaultKeys.derive(vaultId1, keyB).use { vault1KeyB ->
                assertNotEquals(vault1KeyA.computeVaultPointerMac(), vault1KeyB.computeVaultPointerMac())
                assertNotEquals(vault1KeyA.computeDeviceHash(device1), vault1KeyB.computeDeviceHash(device1))
                assertNotEquals(vault1KeyA.computeBlobId(photo), vault1KeyB.computeBlobId(photo))
                assertFalse(vault1KeyB.verifyVaultPointerMac(vault1KeyA.computeVaultPointerMac()))
            }
        }
    }

    @Test
    fun pointerMacVerification_acceptsValidAndRejectsTamperedMalformedOrWrongKey() {
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val otherVaultId = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"
        val vaultKey = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        val wrongKey = hex("ff0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val validMac = keys.computeVaultPointerMac()
            assertTrue(keys.verifyVaultPointerMac(validMac))
            assertTrue(SyncKeyHierarchy.verifyVaultPointerMac(vaultId, vaultKey, validMac))

            // Single character / bit flip rejected.
            val flippedChar = if (validMac[0] == 'a') 'b' else 'a'
            val tampered = flippedChar + validMac.substring(1)
            assertFalse(keys.verifyVaultPointerMac(tampered))
            assertFalse(SyncKeyHierarchy.verifyVaultPointerMac(vaultId, vaultKey, tampered))

            // Uppercase, truncated, extended, non-hex, empty rejected.
            assertFalse(keys.verifyVaultPointerMac(validMac.uppercase()))
            assertFalse(keys.verifyVaultPointerMac(validMac.dropLast(2)))
            assertFalse(keys.verifyVaultPointerMac("${validMac}00"))
            assertFalse(keys.verifyVaultPointerMac("z".repeat(64)))
            assertFalse(keys.verifyVaultPointerMac(""))

            // Wrong key or wrong vaultId rejected.
            assertFalse(SyncKeyHierarchy.verifyVaultPointerMac(vaultId, wrongKey, validMac))
            assertFalse(SyncKeyHierarchy.verifyVaultPointerMac(otherVaultId, vaultKey, validMac))
        }
    }

    @Test
    fun bufferHygiene_closeZeroesAllDerivedSubkeysAndBlocksFurtherUse() {
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val callerVaultKey = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")

        val keys = SyncVaultKeys.derive(vaultId, callerVaultKey)
        // Zeroing caller's vaultKey immediately does not affect derived keys.
        callerVaultKey.fill(0)
        assertFalse(keys.allSubkeyBuffersZeroed())
        val macBeforeClose = keys.computeVaultPointerMac()
        assertEquals(64, macBeforeClose.length)

        keys.close()
        assertTrue(keys.allSubkeyBuffersZeroed())

        assertThrows(IllegalStateException::class.java) { keys.computeVaultPointerMac() }
        assertThrows(IllegalStateException::class.java) { keys.verifyVaultPointerMac(macBeforeClose) }
        assertThrows(IllegalStateException::class.java) {
            keys.computeDeviceHash("9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f")
        }
        assertThrows(IllegalStateException::class.java) { keys.computeBlobId(byteArrayOf(1, 2, 3)) }
        assertThrows(IllegalStateException::class.java) {
            keys.deriveFileKey(ByteArray(32), "devices/0123456789abcdef0123456789abcdef.mdev")
        }
    }

    @Test
    fun validation_rejectsMalformedVaultKeysUuidsSaltsAndPaths() {
        val validVaultId = "550e8400-e29b-41d4-a716-446655440000"
        val validKey = ByteArray(32) { 1 }

        assertThrows(IllegalArgumentException::class.java) { SyncVaultKeys.derive(validVaultId, ByteArray(16)) }
        assertThrows(IllegalArgumentException::class.java) { SyncVaultKeys.derive(validVaultId, ByteArray(64)) }
        assertThrows(IllegalArgumentException::class.java) {
            SyncVaultKeys.derive(validVaultId.uppercase(), validKey)
        }
        assertThrows(IllegalArgumentException::class.java) { SyncVaultKeys.derive("not-a-uuid", validKey) }
        assertThrows(IllegalArgumentException::class.java) { SyncVaultKeys.derive("1-2-3-4-5", validKey) }

        SyncVaultKeys.derive(validVaultId, validKey).use { keys ->
            assertThrows(IllegalArgumentException::class.java) {
                keys.computeDeviceHash("9F8C2A1B-4D3E-4F6A-9B8C-1A2B3C4D5E6F")
            }
            assertThrows(IllegalArgumentException::class.java) { keys.computeBlobIdFromSha256(ByteArray(16)) }
            assertThrows(IllegalArgumentException::class.java) {
                keys.deriveFileKey(ByteArray(16), "devices/0123456789abcdef0123456789abcdef.mdev")
            }

            val salt = ByteArray(32)
            for (
            invalidPath in listOf(
                "",
                "/devices/abc.mdev",
                "devices/abc.mdev/",
                "devices/../secret.mdev",
                "devices/./abc.mdev",
                "devices//abc.mdev",
                "devices/ABC.mdev",
                "devices/a b.mdev",
                "a".repeat(257)
            )
            ) {
                assertThrows("Expected rejection for '$invalidPath'", IllegalArgumentException::class.java) {
                    keys.deriveFileKey(salt, invalidPath)
                }
            }
        }
    }

    private fun hex(value: String): ByteArray = checkNotNull(SyncCrypto.decodeLowercaseHexOrNull(value)) {
        "Invalid hex literal: $value"
    }

    private fun encode(bytes: ByteArray): String = SyncCrypto.encodeHex(bytes)
}
