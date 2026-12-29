package com.v2ray.ang.ui.mobile

/**
 * OpenVPN .ovpn <-> text conversion for Tools. Exact roundtrip:
 * the text is never trimmed, reordered or rewritten; validation
 * only reads it, so file -> text -> file returns identical bytes
 * (UTF-8). Inline <ca>/<cert>/<key>/<tls-auth> blocks, comments
 * and unknown directives are preserved.
 */
object SilcoOpenVpnConvert {

    enum class Error { EMPTY, FORMAT, REMOTE, BLOCK }

    private val inlineTags = setOf(
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2",
        "extra-certs", "pkcs12", "secret", "crl-verify", "auth-user-pass",
        "connection"
    )

    /** Null when [text] is a usable OpenVPN client config. */
    fun validate(text: String): Error? {
        if (text.isBlank()) return Error.EMPTY
        var remotes = 0
        var openTag: String? = null
        var blockLines = 0
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim().trimStart('\uFEFF')
            val tag = openTag
            if (tag != null) {
                if (line == "</$tag>") {
                    if (blockLines == 0) return Error.BLOCK
                    openTag = null
                } else if (line.isNotEmpty()) {
                    blockLines++
                    // <connection> carries directives, not key
                    // material: its remote lines are the config's
                    // remotes and must count (and validate).
                    if (tag == "connection" &&
                        !line.startsWith("#") && !line.startsWith(";")
                    ) {
                        val parts = line.split(Regex("\\s+"))
                        if (parts[0].lowercase() == "remote") {
                            if (parts.size < 2 || parts[1].isBlank()) {
                                return Error.REMOTE
                            }
                            if (parts.size >= 3) {
                                val port = parts[2].toIntOrNull()
                                    ?: return Error.REMOTE
                                if (port !in 1..65535) return Error.REMOTE
                            }
                            remotes++
                        }
                    }
                }
                continue
            }
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("<") && line.endsWith(">") && !line.startsWith("</")) {
                val name = line.substring(1, line.length - 1).trim().lowercase()
                if (name !in inlineTags) return Error.BLOCK
                openTag = name
                blockLines = 0
                continue
            }
            if (line.startsWith("</")) return Error.BLOCK
            val parts = line.split(Regex("\\s+"))
            when (parts[0].lowercase()) {
                "remote" -> {
                    // remote host [port] [proto]
                    if (parts.size < 2 || parts[1].isBlank()) return Error.REMOTE
                    if (parts.size >= 3) {
                        val port = parts[2].toIntOrNull() ?: return Error.REMOTE
                        if (port !in 1..65535) return Error.REMOTE
                    }
                    remotes++
                }
                "proto" -> {
                    if (parts.size < 2) return Error.FORMAT
                }
                "dev" -> {
                    if (parts.size < 2) return Error.FORMAT
                }
            }
        }
        if (openTag != null) return Error.BLOCK
        if (remotes < 1) return Error.REMOTE
        return null
    }
}
