package com.v2ray.ang.ui.mobile

/** Pure logic for Network-Checker-style tools. Real answers only. */
object SilcoNetToolsLogic {
    enum class CleanVerdict { CLEAN, HOSTING, FLAGGED }
    fun cleanVerdict(proxy: Boolean, vpn: Boolean, tor: Boolean, hosting: Boolean): CleanVerdict = when {
        proxy || vpn || tor -> CleanVerdict.FLAGGED
        hosting -> CleanVerdict.HOSTING
        else -> CleanVerdict.CLEAN
    }

    val DOMAIN_DEFAULTS = listOf(
        "google.com", "youtube.com", "telegram.org", "instagram.com",
        "github.com", "cloudflare.com", "chatgpt.com", "claude.ai",
        "x.com", "whatsapp.com", "signal.org", "wikipedia.org"
    )

    // Iranian + global resolvers compared by DNS Hunter.
    val HUNTER_RESOLVERS = listOf(
        "1.1.1.1", "8.8.8.8", "9.9.9.9",
        "178.22.122.100", "185.51.200.2", "10.202.10.10",
        "78.157.42.100", "185.55.224.24", "185.55.225.25"
    )

    val WARP_ENDPOINTS = listOf(
        "162.159.198.2", "162.159.198.1", "162.159.198.3", "162.159.198.4",
        "162.159.198.10", "162.159.199.2", "162.159.192.1", "162.159.193.1",
        "188.114.96.1", "188.114.97.1", "188.114.98.1", "188.114.99.1",
        "162.159.195.1", "162.159.196.1", "162.159.197.1", "162.159.200.1"
    )

    fun buildDnsQuery(domain: String, id: Int): ByteArray? {
        val labels = domain.trim().trimEnd('.').split('.')
        if (labels.any { it.isEmpty() || it.length > 63 || !it.all { c -> c.isLetterOrDigit() || c == '-' } }) return null
        val out = mutableListOf<Byte>()
        out += (id shr 8).toByte(); out += id.toByte()
        out += 0x01; out += 0; out += 0; out += 1; out += 0; out += 0; out += 0; out += 0; out += 0; out += 0
        for (l in labels) { out += l.length.toByte(); l.forEach { out += it.code.toByte() } }
        out += 0; out += 0; out += 1; out += 0; out += 1
        return out.toByteArray()
    }

    /** A records from a DNS response; empty on malformed/truncated. */
    fun parseDnsAnswers(buf: ByteArray, length: Int): List<String> {
        if (length < 12 || (buf[2].toInt() and 0x80) == 0) return emptyList()
        fun u16(i: Int) = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
        val qd = u16(4); val an = u16(6)
        var pos = 12
        fun skipName(): Boolean {
            while (pos < length) {
                val len = buf[pos].toInt() and 0xFF
                if (len == 0) { pos++; return true }
                if (len and 0xC0 == 0xC0) { pos += 2; return pos <= length }
                pos += 1 + len
            }
            return false
        }
        repeat(qd) { if (!skipName() || pos + 4 > length) return emptyList(); pos += 4 }
        val out = mutableListOf<String>()
        repeat(an) {
            if (!skipName() || pos + 10 > length) return out
            val type = u16(pos); val rdLen = u16(pos + 8); pos += 10
            if (pos + rdLen > length) return out
            if (type == 1 && rdLen == 4) out += (0..3).joinToString(".") { (buf[pos + it].toInt() and 0xFF).toString() }
            pos += rdLen
        }
        return out.distinct()
    }

    /** ECH config (base64) from a DoH HTTPS-record JSON answer text. */
    fun echFromDohText(text: String): String? {
        val m = Regex("""ech=([A-Za-z0-9+/=_-]+)""").find(text) ?: return null
        return m.groupValues[1].trimEnd('\\', '"').takeIf { it.length >= 20 }
    }
}
