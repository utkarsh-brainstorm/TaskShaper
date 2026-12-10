package com.utkarsh.taskshaper.sync

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin RFC-compliant cryptographic primitives matching GNOME Python daemon byte-for-byte:
 * - RFC 8439 ChaCha20-Poly1305 AEAD
 * - RFC 5869 HKDF-SHA256
 * - RFC 3526 Group 14 (2048-bit MODP) Diffie-Hellman
 * - HMAC-SHA256 & SHA-256
 */
object SyncCrypto {

    private val random = SecureRandom()

    // RFC 3526 Section 3: 2048-bit MODP Group 14 Prime
    private val DH_PRIME = BigInteger(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
            "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
            "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
            "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
            "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
            "83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
            "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9" +
            "DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
            "15728E5A8AACAA68FFFFFFFFFFFFFFFF",
        16
    )
    private val DH_GENERATOR = BigInteger.valueOf(2L)
    private val P_MINUS_ONE = DH_PRIME.subtract(BigInteger.ONE)

    data class DhKeyPair(val privateKey: BigInteger, val publicBytes: ByteArray) {
        val publicHex: String get() = toHex(publicBytes)
    }

    fun generateDhKeyPair(): DhKeyPair {
        val privBytes = randomBytes(32)
        // Ensure private key is in [2, P-2]
        var priv = BigInteger(1, privBytes)
        if (priv < BigInteger.TWO) priv = BigInteger.TWO
        if (priv >= P_MINUS_ONE) priv = priv.mod(P_MINUS_ONE)
        val pub = DH_GENERATOR.modPow(priv, DH_PRIME)
        return DhKeyPair(priv, bigIntToFixedBytes(pub, 256))
    }

    fun computeDhSharedSecret(privateKey: BigInteger, peerPublicHex: String): ByteArray {
        val peerPubBytes = fromHex(peerPublicHex)
        val peerPub = BigInteger(1, peerPubBytes)
        require(peerPub > BigInteger.ONE && peerPub < P_MINUS_ONE) { "Invalid DH public key" }
        val shared = peerPub.modPow(privateKey, DH_PRIME)
        return bigIntToFixedBytes(shared, 256)
    }

    fun bigIntToFixedBytes(value: BigInteger, length: Int): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(length)
        if (raw.size == length) {
            System.arraycopy(raw, 0, out, 0, length)
        } else if (raw.size > length) {
            // Strip leading sign byte
            System.arraycopy(raw, raw.size - length, out, 0, length)
        } else {
            System.arraycopy(raw, 0, out, length - raw.size, raw.size)
        }
        return out
    }

    fun randomBytes(size: Int): ByteArray {
        val b = ByteArray(size)
        random.nextBytes(b)
        return b
    }

    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun sha256Hex(data: ByteArray): String = toHex(sha256(data))

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hmacSha256Hex(key: ByteArray, data: ByteArray): String = toHex(hmacSha256(key, data))

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val input = ByteArray(t.size + info.size + 1)
            System.arraycopy(t, 0, input, 0, t.size)
            System.arraycopy(info, 0, input, t.size, info.size)
            input[t.size + info.size] = counter.toByte()
            t = hmacSha256(prk, input)
            val copyLen = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, copyLen)
            offset += copyLen
            counter++
        }
        return out
    }

    fun computePairingSasCode(dhSecret: ByteArray, nodeA: String, nodeB: String): String {
        val ordered = listOf(nodeA, nodeB).sorted().joinToString("|")
        val derived = hkdfSha256(
            ikm = dhSecret,
            salt = "TASKSHAPER_SAS_SALT_V1".toByteArray(Charsets.UTF_8),
            info = "SAS|$ordered".toByteArray(Charsets.UTF_8),
            length = 4
        )
        val num = ByteBuffer.wrap(derived).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0x7FFFFFFFL
        return String.format(java.util.Locale.US, "%06d", num % 1_000_000L)
    }

    fun derivePermanentSharedSecret(dhSecret: ByteArray, nodeA: String, nodeB: String): ByteArray {
        val ordered = listOf(nodeA, nodeB).sorted().joinToString("|")
        return hkdfSha256(
            ikm = dhSecret,
            salt = "TASKSHAPER_PAIR_SALT_V1".toByteArray(Charsets.UTF_8),
            info = "PEER_SECRET|$ordered".toByteArray(Charsets.UTF_8),
            length = 32
        )
    }

    fun deriveSessionKey(
        sharedSecret: ByteArray,
        dhShared: ByteArray,
        nonceA: ByteArray,
        nonceB: ByteArray
    ): ByteArray {
        val ikm = dhShared + nonceA + nonceB
        return hkdfSha256(
            ikm = ikm,
            salt = sharedSecret,
            info = "TASKSHAPER_SESSION_V1".toByteArray(Charsets.UTF_8),
            length = 32
        )
    }

    fun makeFrameNonce(directionTag4: String, seq: Long): ByteArray {
        require(directionTag4.length == 4) { "Direction tag must be 4 ASCII chars" }
        val buf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(directionTag4.toByteArray(Charsets.US_ASCII))
        buf.putLong(seq)
        return buf.array()
    }

    // ── RFC 8439 ChaCha20-Poly1305 AEAD ──

    private fun rotl32(v: Int, c: Int): Int = (v shl c) or (v ushr (32 - c))

    private fun quarterRound(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = rotl32(x[d] xor x[a], 16)
        x[c] += x[d]; x[b] = rotl32(x[b] xor x[c], 12)
        x[a] += x[b]; x[d] = rotl32(x[d] xor x[a], 8)
        x[c] += x[d]; x[b] = rotl32(x[b] xor x[c], 7)
    }

    private fun chacha20Block(key: ByteArray, counter: Int, nonce: ByteArray): ByteArray {
        require(key.size == 32) { "ChaCha20 key must be 32 bytes" }
        require(nonce.size == 12) { "ChaCha20 nonce must be 12 bytes" }

        val keyBuf = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        val nonceBuf = ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN)

        val state = intArrayOf(
            0x61707865, 0x3320646e, 0x79622d32, 0x6b206574,
            keyBuf.int, keyBuf.int, keyBuf.int, keyBuf.int,
            keyBuf.int, keyBuf.int, keyBuf.int, keyBuf.int,
            counter,
            nonceBuf.int, nonceBuf.int, nonceBuf.int
        )

        val working = state.copyOf()
        for (i in 0 until 10) {
            // Column rounds
            quarterRound(working, 0, 4, 8, 12)
            quarterRound(working, 1, 5, 9, 13)
            quarterRound(working, 2, 6, 10, 14)
            quarterRound(working, 3, 7, 11, 15)
            // Diagonal rounds
            quarterRound(working, 0, 5, 10, 15)
            quarterRound(working, 1, 6, 11, 12)
            quarterRound(working, 2, 7, 8, 13)
            quarterRound(working, 3, 4, 9, 14)
        }

        val out = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 16) {
            out.putInt(working[i] + state[i])
        }
        return out.array()
    }

    private fun chacha20Xor(key: ByteArray, initialCounter: Int, nonce: ByteArray, input: ByteArray): ByteArray {
        val output = ByteArray(input.size)
        var counter = initialCounter
        var offset = 0
        while (offset < input.size) {
            val block = chacha20Block(key, counter, nonce)
            val len = minOf(64, input.size - offset)
            for (i in 0 until len) {
                output[offset + i] = (input[offset + i].toInt() xor block[i].toInt()).toByte()
            }
            offset += len
            counter++
        }
        return output
    }

    private val POLY1305_P = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5L))
    private val MOD_2_128 = BigInteger.ONE.shiftLeft(128)

    private fun leBytesToBigInt(bytes: ByteArray): BigInteger {
        val reversed = ByteArray(bytes.size)
        for (i in bytes.indices) {
            reversed[i] = bytes[bytes.size - 1 - i]
        }
        return BigInteger(1, reversed)
    }

    private fun bigIntToLe16(value: BigInteger): ByteArray {
        val out = ByteArray(16)
        val reduced = value.mod(MOD_2_128)
        val be = reduced.toByteArray()
        for (i in 0 until minOf(16, be.size)) {
            out[i] = be[be.size - 1 - i]
        }
        return out
    }

    private fun poly1305Mac(msg: ByteArray, otk32: ByteArray): ByteArray {
        require(otk32.size >= 32)
        val rBytes = otk32.copyOfRange(0, 16)
        // RFC 8439 clamp
        rBytes[3] = (rBytes[3].toInt() and 15).toByte()
        rBytes[7] = (rBytes[7].toInt() and 15).toByte()
        rBytes[11] = (rBytes[11].toInt() and 15).toByte()
        rBytes[15] = (rBytes[15].toInt() and 15).toByte()
        rBytes[4] = (rBytes[4].toInt() and 252).toByte()
        rBytes[8] = (rBytes[8].toInt() and 252).toByte()
        rBytes[12] = (rBytes[12].toInt() and 252).toByte()

        val r = leBytesToBigInt(rBytes)
        val s = leBytesToBigInt(otk32.copyOfRange(16, 32))

        var acc = BigInteger.ZERO
        var offset = 0
        while (offset < msg.size) {
            val end = minOf(offset + 16, msg.size)
            val chunkLen = end - offset
            val block = ByteArray(chunkLen + 1)
            System.arraycopy(msg, offset, block, 0, chunkLen)
            block[chunkLen] = 0x01
            val n = leBytesToBigInt(block)
            acc = acc.add(n).multiply(r).mod(POLY1305_P)
            offset = end
        }

        acc = acc.add(s)
        return bigIntToLe16(acc)
    }

    private fun buildAeadMacData(aad: ByteArray, ciphertext: ByteArray): ByteArray {
        val aadPad = (16 - (aad.size % 16)) % 16
        val ctPad = (16 - (ciphertext.size % 16)) % 16
        val total = aad.size + aadPad + ciphertext.size + ctPad + 16
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(aad)
        repeat(aadPad) { buf.put(0) }
        buf.put(ciphertext)
        repeat(ctPad) { buf.put(0) }
        buf.putLong(aad.size.toLong())
        buf.putLong(ciphertext.size.toLong())
        return buf.array()
    }

    fun aeadEncrypt(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        val otk = chacha20Block(key, 0, nonce).copyOfRange(0, 32)
        val ciphertext = chacha20Xor(key, 1, nonce, plaintext)
        val macData = buildAeadMacData(aad, ciphertext)
        val tag = poly1305Mac(macData, otk)
        return ciphertext + tag
    }

    fun aeadDecrypt(
        key: ByteArray,
        nonce: ByteArray,
        ciphertextAndTag: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        require(ciphertextAndTag.size >= 16) { "Ciphertext too short" }
        val split = ciphertextAndTag.size - 16
        val ciphertext = ciphertextAndTag.copyOfRange(0, split)
        val receivedTag = ciphertextAndTag.copyOfRange(split, ciphertextAndTag.size)

        val otk = chacha20Block(key, 0, nonce).copyOfRange(0, 32)
        val macData = buildAeadMacData(aad, ciphertext)
        val expectedTag = poly1305Mac(macData, otk)

        if (!constantTimeEquals(expectedTag, receivedTag)) {
            throw SecurityException("ChaCha20-Poly1305 authentication failed: message tampered or wrong key")
        }
        return chacha20Xor(key, 1, nonce, ciphertext)
    }

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(java.util.Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    fun fromHex(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Odd hex length" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
