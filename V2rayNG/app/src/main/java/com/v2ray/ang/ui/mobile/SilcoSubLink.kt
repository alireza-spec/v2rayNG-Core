package com.v2ray.ang.ui.mobile

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * SilcoNG-only subscription link: `silcong://s/<payload>`.
 *
 * The payload is base64url (no padding) of the shortest of raw-DEFLATE
 * or plain UTF-8 for `name\nconfig1\nconfig2...`, prefixed by one flag
 * byte ('z' deflated, 'p' plain) and followed by a CRC32 of the raw
 * bytes, so truncated or altered links are rejected. No host is involved, so the link
 * only works inside SilcoNG; its length honestly grows with the number
 * and size of the configs it carries.
 */
object SilcoSubLink {

    const val PREFIX = "silcong://s/"
    private const val MAX_DECODED_BYTES = 2 * 1024 * 1024
    private const val MAX_CONFIGS = 2000
    private val SCHEMES = listOf(
        "vless://", "vmess://", "trojan://", "ss://", "socks://",
        "wireguard://", "hysteria2://", "hy2://", "hysteria://",
        "masque://", "http://", "https://"
    )

    data class Decoded(val name: String, val configs: List<String>)

    /** Name carried by a link whose creator left the optional name
     *  blank (also the legacy payload name). On import it becomes
     *  the next numbered default, "SilcoNG ¹", "SilcoNG ²", ...;
     *  any other carried name is the creator's custom name and is
     *  used exactly as chosen. */
    const val DEFAULT_NAME = "SilcoNG"

    fun isDefaultName(name: String): Boolean =
        name.trim().isEmpty() || name.trim() == DEFAULT_NAME

    /** Superscript digits: 1 -> ¹, 10 -> ¹⁰, 100 -> ¹⁰⁰. */
    fun superscript(number: Int): String {
        val digits = charArrayOf('⁰', '¹', '²', '³', '⁴', '⁵', '⁶', '⁷', '⁸', '⁹')
        return number.coerceAtLeast(1).toString()
            .map { digits[it - '0'] }.joinToString("")
    }

    fun defaultName(number: Int): String = "$DEFAULT_NAME ${superscript(number)}"

    private val DEFAULT_NAME_PATTERN =
        Regex("""^SilcoNG\s+([⁰¹²³⁴⁵⁶⁷⁸⁹0-9]+)$""")
    private const val SUPERSCRIPT_DIGITS = "⁰¹²³⁴⁵⁶⁷⁸⁹"

    /** Number of an existing default-named sub, or null. Plain
     *  digits count too, so a hand-renamed "SilcoNG 3" is honoured. */
    fun defaultNumberOf(remarks: String): Int? {
        val match = DEFAULT_NAME_PATTERN.matchEntire(remarks.trim()) ?: return null
        var value = 0
        for (ch in match.groupValues[1]) {
            val digit = if (ch in '0'..'9') ch - '0'
                else SUPERSCRIPT_DIGITS.indexOf(ch)
            if (digit < 0) return null
            value = value * 10 + digit
            if (value > 1_000_000) return null
        }
        return value.takeIf { it > 0 }
    }

    /**
     * Next default number: one past the highest ever used. The
     * persisted [lastUsed] counter keeps numbers climbing even
     * after the highest sub is deleted; existing subs are scanned
     * too, so a lost counter can never collide with a live sub.
     */
    fun nextDefaultNumber(existingRemarks: Collection<String>, lastUsed: Int): Int {
        val highestExisting = existingRemarks
            .mapNotNull { defaultNumberOf(it) }.maxOrNull() ?: 0
        return maxOf(highestExisting, lastUsed.coerceAtLeast(0)) + 1
    }

    /**
     * Import name for a decoded link: custom name exactly as the
     * creator chose it (second = null, no number consumed), or
     * the next numbered default (second = its number, to persist
     * as the counter after a successful import).
     */
    fun resolveImportName(
        decodedName: String,
        existingRemarks: Collection<String>,
        lastUsed: Int
    ): Pair<String, Int?> {
        if (!isDefaultName(decodedName)) return decodedName.trim() to null
        val number = nextDefaultNumber(existingRemarks, lastUsed)
        return defaultName(number) to number
    }

    fun isSubLink(text: String?): Boolean =
        text?.trim()?.startsWith(PREFIX, ignoreCase = true) == true

    /** Valid config lines from pasted text (one per line, deduped). */
    fun configLines(text: String): List<String> = text.lines()
        .map { it.trim() }
        .filter { line -> SCHEMES.any { line.startsWith(it, ignoreCase = true) } }
        .distinct()

    /** Builds the link, or null when there is no valid config. */
    fun encode(name: String, configsText: String): String? {
        val configs = configLines(configsText)
        if (configs.isEmpty() || configs.size > MAX_CONFIGS) return null
        // Blank stays blank in the payload: it means "default
        // numbered name on import", not a custom name.
        val cleanName = name.trim().replace('\n', ' ').take(80)
        val raw = (cleanName + "\n" + configs.joinToString("\n"))
            .toByteArray(Charsets.UTF_8)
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

    /** Parses a link back, or null when malformed/oversized/invalid. */
    fun decode(link: String): Decoded? {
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
        val lines = text.lines()
        if (lines.size < 2) return null
        val name = lines.first().trim().take(80).ifEmpty { DEFAULT_NAME }
        val configs = configLines(lines.drop(1).joinToString("\n"))
        if (configs.isEmpty() || configs.size > MAX_CONFIGS) return null
        // Every carried line must be a config; no silent drops.
        if (configs.size != lines.drop(1).count { it.isNotBlank() }) return null
        return Decoded(name, configs)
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
