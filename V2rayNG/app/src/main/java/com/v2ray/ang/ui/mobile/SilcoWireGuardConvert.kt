package com.v2ray.ang.ui.mobile

/**
 * WireGuard .conf <-> text conversion for Tools. Exact roundtrip:
 * the text is never trimmed, reordered or rewritten; validation only
 * reads it, so file -> text -> file returns the identical bytes
 * (UTF-8). Unknown keys, comments and extra peers are preserved.
 */
object SilcoWireGuardConvert {

    enum class Error { EMPTY, FORMAT, INTERFACE, PEER, KEY }

    /** Null when [text] is a usable WireGuard client config. */
    fun validate(text: String): Error? {
        if (text.isBlank()) return Error.EMPTY
        var section = ""
        var interfaceCount = 0
        var privateKeys = 0
        var peerCount = 0
        var peerPublicKeys = 0
        var peerEndpoints = 0
        for (rawLine in text.lineSequence()) {
            // A UTF-8 BOM (Windows editors) is not part of the first
            // section header; the stored text itself stays exact.
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim().lowercase()
                when (section) {
                    "interface" -> interfaceCount++
                    "peer" -> peerCount++
                }
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) return Error.FORMAT
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            when {
                section == "interface" && key == "privatekey" -> {
                    if (!isWireGuardKey(value)) return Error.KEY
                    privateKeys++
                }
                section == "peer" && key == "publickey" -> {
                    if (!isWireGuardKey(value)) return Error.KEY
                    peerPublicKeys++
                }
                section == "peer" && key == "presharedkey" -> {
                    if (!isWireGuardKey(value)) return Error.KEY
                }
                section == "peer" && key == "endpoint" -> {
                    if (!isEndpoint(value)) return Error.PEER
                    peerEndpoints++
                }
            }
        }
        if (interfaceCount != 1 || privateKeys != 1) return Error.INTERFACE
        if (peerCount < 1 || peerPublicKeys != peerCount || peerEndpoints != peerCount) {
            return Error.PEER
        }
        return null
    }

    /** host:port or [ipv6]:port with a real port. */
    fun isEndpoint(value: String): Boolean {
        val portText: String
        val host: String
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close <= 1 || close + 1 >= value.length || value[close + 1] != ':') return false
            host = value.substring(1, close)
            portText = value.substring(close + 2)
        } else {
            val colon = value.lastIndexOf(':')
            if (colon <= 0) return false
            host = value.substring(0, colon)
            portText = value.substring(colon + 1)
        }
        if (host.isBlank() || host.any { it.isWhitespace() }) return false
        val port = portText.toIntOrNull() ?: return false
        return port in 1..65535
    }

    /**
     * A WireGuard key is 32 bytes in canonical base64: 44 chars,
     * one '=' pad, and re-encoding the decoded bytes must give the
     * identical string (rejects non-zero pad bits). Pure Kotlin so
     * it works below API 26 and in unit tests.
     */
    fun isWireGuardKey(value: String): Boolean {
        if (value.length != 44 || !value.endsWith("=") || value.endsWith("==")) return false
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val bytes = ByteArray(32)
        var acc = 0
        var accBits = 0
        var out = 0
        for (i in 0 until 43) {
            val v = alphabet.indexOf(value[i])
            if (v < 0) return false
            acc = (acc shl 6) or v
            accBits += 6
            if (accBits >= 8) {
                accBits -= 8
                if (out >= 32) return false
                bytes[out++] = (acc shr accBits).toByte()
            }
        }
        if (out != 32) return false
        // Canonical check: re-encode and compare exactly.
        val sb = StringBuilder(44)
        var i = 0
        while (i < 32) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < 32) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < 32) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(alphabet[b0 shr 2])
            sb.append(alphabet[((b0 and 3) shl 4) or (b1 shr 4)])
            sb.append(if (i + 1 < 32) alphabet[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
            sb.append(if (i + 2 < 32) alphabet[b2 and 63] else '=')
            i += 3
        }
        return sb.toString() == value
    }
}
