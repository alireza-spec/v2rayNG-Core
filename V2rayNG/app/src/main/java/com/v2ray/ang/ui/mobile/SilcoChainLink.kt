package com.v2ray.ang.ui.mobile

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * SilcoNG-only config-with-chain link: `silcong://c/<payload>`.
 *
 * The payload is base64url (no padding) of the shortest of raw-DEFLATE
 * or plain UTF-8 for a small JSON document
 * (`{"v":1,"profiles":[main, chainHop1, ...]}`), prefixed by one flag
 * byte ('z' deflated, 'p' plain) and followed by a CRC32 of the raw
 * bytes, so truncated or altered links are rejected. Profiles are
 * carried as full profile JSON (not share URIs) so every field —
 * WireGuard keys included — survives exactly, and the chain
 * relationship is rebuilt on import. No host is involved, so the link
 * only works inside SilcoNG.
 */
object SilcoChainLink {

    const val PREFIX = "silcong://c/"
    private const val MAX_DECODED_BYTES = 256 * 1024

    fun isChainLink(text: String?): Boolean =
        text?.trim()?.startsWith(PREFIX, ignoreCase = true) == true

    /** Builds the link from [json], or null when empty/oversized. */
    fun encode(json: String): String? {
        if (json.isBlank()) return null
        val raw = json.toByteArray(Charsets.UTF_8)
        if (raw.size > MAX_DECODED_BYTES) return null
        val deflated = deflate(raw)
        val crc = CRC32().apply { update(raw) }.value
        val checksum = ByteArray(4) { i -> (crc shr (24 - 8 * i)).toByte() }
        val body = if (deflated.size < raw.size) {
            byteArrayOf('z'.code.toByte()) + deflated + checksum
        } else {
            byteArrayOf('p'.code.toByte()) + raw + checksum
        }
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(body)
    }

    /** Parses a link back to its JSON, or null when malformed. */
    fun decode(link: String): String? {
        val payload = link.trim()
            .takeIf { it.startsWith(PREFIX, ignoreCase = true) }
            ?.substring(PREFIX.length)
            ?.substringBefore('#')?.substringBefore('?')
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_DECODED_BYTES * 2 }
            ?: return null
        val body = try {
            Base64.getUrlDecoder().decode(payload)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (body.size < 6) return null
        val data = body.copyOfRange(1, body.size - 4)
        val raw = when (body[0].toInt().toChar()) {
            'p' -> data
            'z' -> inflate(data) ?: return null
            else -> return null
        }
        val expected = CRC32().apply { update(raw) }.value
        var actual = 0L
        for (i in body.size - 4 until body.size) {
            actual = (actual shl 8) or (body[i].toLong() and 0xff)
        }
        if (actual != expected) return null
        if (raw.size > MAX_DECODED_BYTES) return null
        val text = raw.toString(Charsets.UTF_8)
        // Strict UTF-8: re-encoding must reproduce the bytes.
        if (!text.toByteArray(Charsets.UTF_8).contentEquals(raw)) return null
        return text.takeIf { it.isNotBlank() }
    }

    private fun deflate(raw: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        return try {
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count <= 0) break
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflate(data: ByteArray): ByteArray? {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count <= 0) return null
                out.write(buffer, 0, count)
                if (out.size() > MAX_DECODED_BYTES) return null
            }
            out.toByteArray()
        } catch (e: Exception) {
            null
        } finally {
            inflater.end()
        }
    }
}
