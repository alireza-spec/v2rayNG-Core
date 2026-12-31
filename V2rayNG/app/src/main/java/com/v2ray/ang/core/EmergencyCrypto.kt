package com.v2ray.ang.core

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted Emergency mother files.
 *
 * The public sub repo carries ONLY ciphertext (sources.enc,
 * sub.enc, emergency-registry.enc): the plaintext files leaked
 * the quota to anyone who opened the repo. Each file is an ASCII
 * envelope:
 *
 *     SILCO-EMG-ENC v1
 *     <base64: 0x01 || 12-byte nonce || AES-256-GCM ciphertext+tag>
 *
 * The per-file key is HKDF-SHA256 over key material that is split
 * into four obfuscated fragments below (reversed + XOR-masked,
 * shuffled order); info/AAD bind the ciphertext to its logical
 * name ("sources" / "sub" / "registry") so files cannot be
 * swapped. Decryption happens in memory only; plaintext is never
 * written to disk, settings or logs, and a plaintext (legacy)
 * response is rejected outright — there is NO plaintext fallback.
 *
 * Honest limit: the key ships inside the app, so a determined
 * attacker who extracts it from the APK can decrypt. This stops
 * casual scraping / repo browsing / search indexing of the quota,
 * it is not secrecy against reverse engineering. Rotate the
 * fragments (and re-encrypt) whenever a build is suspected leaked.
 */
internal object EmergencyCrypto {

    const val HEADER = "SILCO-EMG-ENC v1"
    private const val VERSION: Byte = 1
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_ENVELOPE_CHARS = 16 * 1024 * 1024

    // Fragment slots in stored order; SLOT_ORDER maps a slot to
    // its position in the key material, SEEDS are the XOR masks.
    private val SLOT_ORDER = intArrayOf(2, 0, 3, 1)
    private val SEEDS = intArrayOf(65, 157, 23, 195)
        private val PART_0 = intArrayOf(
            138, 106, 37, 92, 234, 234, 51, 52,
            142, 50, 103, 137, 49, 135, 214, 241
        )
        private val PART_1 = intArrayOf(
            234, 45, 84, 164, 92, 162, 150, 184,
            39, 208, 38, 35, 176, 146, 43, 22
        )
        private val PART_2 = intArrayOf(
            237, 89, 208, 149, 81, 210, 30, 210,
            22, 26, 242, 11, 112, 118, 198, 128
        )
        private val PART_3 = intArrayOf(
            176, 211, 82, 250, 84, 16, 198, 40,
            17, 94, 31, 148, 147, 98, 248, 7
        )

    private fun fragment(slot: Int): ByteArray {
        val stored = when (slot) {
            0 -> PART_0; 1 -> PART_1; 2 -> PART_2; else -> PART_3
        }
        val seed = SEEDS[slot]
        val out = ByteArray(stored.size)
        for (i in stored.indices) {
            out[stored.size - 1 - i] =
                (stored[i] xor ((seed + i * 37) and 0xff)).toByte()
        }
        return out
    }

    private fun keyMaterial(): ByteArray {
        val parts = arrayOfNulls<ByteArray>(4)
        for (slot in 0..3) parts[SLOT_ORDER[slot]] = fragment(slot)
        val out = ByteArray(64)
        for (i in 0..3) parts[i]!!.copyInto(out, i * 16)
        return out
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** HKDF-SHA256 (RFC 5869), 32-byte output. */
    private fun deriveKey(logicalName: String): ByteArray {
        val salt = "silco-emergency-enc-v1".toByteArray(Charsets.UTF_8)
        val info = "silco-emergency:$logicalName".toByteArray(Charsets.UTF_8)
        val prk = hmac(salt, keyMaterial())
        return hmac(prk, info + byteArrayOf(1))
    }

    private fun aad(logicalName: String): ByteArray =
        "silco-emergency:v1:$logicalName".toByteArray(Charsets.UTF_8)

    /**
     * Decrypt one envelope in memory. Returns null on ANY problem
     * (plaintext legacy body, bad header/version, tampering, wrong
     * logical name) so callers keep existing configs and never
     * fall back to plaintext.
     */
    fun decrypt(logicalName: String, envelope: String?): String? {
        if (envelope.isNullOrBlank() || envelope.length > MAX_ENVELOPE_CHARS) {
            return null
        }
        return try {
            val lines = envelope.trim().lines()
            if (lines.isEmpty() || lines[0].trim() != HEADER) return null
            val raw = decodeBase64(lines.drop(1).joinToString(""))
                ?: return null
            if (raw.size < 1 + NONCE_BYTES + TAG_BITS / 8) return null
            if (raw[0] != VERSION) return null
            val nonce = raw.copyOfRange(1, 1 + NONCE_BYTES)
            val cipherText = raw.copyOfRange(1 + NONCE_BYTES, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(deriveKey(logicalName), "AES"),
                GCMParameterSpec(TAG_BITS, nonce)
            )
            cipher.updateAAD(aad(logicalName))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    /** Own base64 decoder: java.util.Base64 needs API 26 (minSdk
     *  24) and android.util.Base64 cannot run in JVM unit tests. */
    private fun decodeBase64(text: String): ByteArray? {
        val clean = text.filter { !it.isWhitespace() }
        if (clean.isEmpty() || clean.length % 4 != 0) return null
        val table = IntArray(128) { -1 }
        val alphabet =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (i in alphabet.indices) table[alphabet[i].code] = i
        var padding = 0
        if (clean.endsWith("==")) padding = 2
        else if (clean.endsWith("=")) padding = 1
        val out = ByteArray(clean.length / 4 * 3 - padding)
        var o = 0
        var i = 0
        while (i < clean.length) {
            var acc = 0
            for (j in 0..3) {
                val ch = clean[i + j]
                val v = when {
                    ch == '=' -> 0
                    ch.code < 128 -> table[ch.code]
                    else -> -1
                }
                if (v < 0) return null
                acc = (acc shl 6) or v
            }
            if (o < out.size) out[o++] = (acc shr 16).toByte()
            if (o < out.size) out[o++] = (acc shr 8).toByte()
            if (o < out.size) out[o++] = acc.toByte()
            i += 4
        }
        return out
    }
}
