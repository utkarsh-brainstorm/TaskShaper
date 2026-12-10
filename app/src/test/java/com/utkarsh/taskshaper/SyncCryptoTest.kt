package com.utkarsh.taskshaper

import com.utkarsh.taskshaper.sync.SqliteSyncEngine
import com.utkarsh.taskshaper.sync.SyncCrypto
import org.junit.Assert.*
import org.junit.Test

class SyncCryptoTest {

    @Test
    fun testRfc8439ChaCha20Poly1305Vector() {
        val plaintext = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
            .toByteArray(Charsets.US_ASCII)
        val aad = SyncCrypto.fromHex("50515253c0c1c2c3c4c5c6c7")
        val key = SyncCrypto.fromHex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val nonce = SyncCrypto.fromHex("070000004041424344454647")

        val expectedCiphertext = SyncCrypto.fromHex(
            "d31a8d34648e60db7b86afbc53ef7ec2" +
                "a4aded51296e08fea9e2b5a736ee62d6" +
                "3dbea45e8ca9671282fafb69da92728b" +
                "1a71de0a9e060b2905d6a5b67ecd3b36" +
                "92ddbd7f2d778b8c9803aee328091b58" +
                "fab324e4fad675945585808b4831d7bc" +
                "3ff4def08e4b7a9de576d26586cec64b" +
                "6116"
        )
        val expectedTag = SyncCrypto.fromHex("1ae10b594f09e26a7e902ecbd0600691")

        val encrypted = SyncCrypto.aeadEncrypt(key, nonce, plaintext, aad)
        assertArrayEquals(expectedCiphertext + expectedTag, encrypted)

        val decrypted = SyncCrypto.aeadDecrypt(key, nonce, encrypted, aad)
        assertArrayEquals(plaintext, decrypted)
    }

    @Test
    fun testAeadRejectsTamperedCiphertext() {
        val key = SyncCrypto.randomBytes(32)
        val nonce = SyncCrypto.makeFrameNonce("I2R_", 42L)
        val aad = "TASKSHAPER_SYNC_V1".toByteArray(Charsets.US_ASCII)
        val ct = SyncCrypto.aeadEncrypt(key, nonce, "Secret task data".toByteArray(), aad)

        val tampered = ct.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0xFF).toByte()

        var failed = false
        try {
            SyncCrypto.aeadDecrypt(key, nonce, tampered, aad)
        } catch (_: SecurityException) {
            failed = true
        }
        assertTrue("Tampered ciphertext must throw SecurityException", failed)
    }

    @Test
    fun testDhKeyExchangeAndSymmetricPairingDerivation() {
        val pairA = SyncCrypto.generateDhKeyPair()
        val pairB = SyncCrypto.generateDhKeyPair()

        val secA = SyncCrypto.computeDhSharedSecret(pairA.privateKey, pairB.publicHex)
        val secB = SyncCrypto.computeDhSharedSecret(pairB.privateKey, pairA.publicHex)
        assertArrayEquals(secA, secB)

        val sasA = SyncCrypto.computePairingSasCode(secA, "android-node", "gnome-node")
        val sasB = SyncCrypto.computePairingSasCode(secB, "gnome-node", "android-node")
        assertEquals(6, sasA.length)
        assertEquals(sasA, sasB)

        val permA = SyncCrypto.derivePermanentSharedSecret(secA, "android-node", "gnome-node")
        val permB = SyncCrypto.derivePermanentSharedSecret(secB, "gnome-node", "android-node")
        assertArrayEquals(permA, permB)

        val nonceA = SyncCrypto.randomBytes(32)
        val nonceB = SyncCrypto.randomBytes(32)
        val sessA = SyncCrypto.deriveSessionKey(permA, secA, nonceA, nonceB)
        val sessB = SyncCrypto.deriveSessionKey(permB, secB, nonceA, nonceB)
        assertArrayEquals(sessA, sessB)
    }

    @Test
    fun testHlcLexicographicalOrderingAndBatchSha256() {
        val h1 = SqliteSyncEngine.formatHlc(1700000000000L, 0L, "peer-a")
        val h2 = SqliteSyncEngine.formatHlc(1700000000000L, 1L, "peer-a")
        val h3 = SqliteSyncEngine.formatHlc(1700000000500L, 0L, "peer-a")

        assertTrue(h1 < h2)
        assertTrue(h2 < h3)

        val sha = SqliteSyncEngine.computeBatchSha256Lines(
            listOf(listOf("node1:1", "tasks", "sync-1", "UPSERT", h1))
        )
        assertEquals(64, sha.length)
        assertEquals(
            SyncCrypto.sha256Hex("node1:1|tasks|sync-1|UPSERT|$h1\n".toByteArray(Charsets.UTF_8)),
            sha
        )
    }
}
