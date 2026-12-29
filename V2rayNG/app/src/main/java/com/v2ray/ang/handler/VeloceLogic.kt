package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import java.net.InetAddress

/** Pure logic for the Veloce-inspired additions; unit-tested, no I/O. */
object VeloceLogic {
    const val MAX_NAME_LENGTH = 120

    /** Strip control/bidi/format characters and cap length; keep the
     *  visible name (including duplicates) otherwise exact. */
    fun sanitizeName(raw: String?): String {
        val cleaned = raw.orEmpty().filterNot { ch ->
            ch.isISOControl() || ch in '\u202A'..'\u202E' ||
                ch in '\u2066'..'\u2069' || ch == '\u200E' || ch == '\u200F' ||
                ch == '\uFEFF' || ch == '\u00AD'
        }.trim()
        return if (cleaned.length <= MAX_NAME_LENGTH) cleaned
        else cleaned.take(MAX_NAME_LENGTH).trimEnd()
    }

    /** Emergency sub number carried by a remarks bracket, if any.
     *  Mirrors SilcoConnect.emergencyBracketNumber; kept here so
     *  this pure logic needs no core dependency. */
    fun emergencyBracketNumber(remarks: String): Int? {
        val match = Regex("""\(SilcoNG Emergency\s*([⁰¹²³⁴⁵⁶⁷⁸⁹0-9]+)\)\s*$""")
            .find(remarks.trim()) ?: return null
        val superscriptDigits = "⁰¹²³⁴⁵⁶⁷⁸⁹"
        return match.groupValues[1].map { ch ->
            val idx = superscriptDigits.indexOf(ch)
            if (idx >= 0) '0' + idx else ch
        }.joinToString("").toIntOrNull()?.takeIf { it > 0 }
    }

    /** GUID to reuse for each incoming profile when appending to a
     *  group: an identical config already in the group (or earlier in
     *  the batch) is updated in place instead of duplicated.
     *
     *  [preserveEmergencyBrackets] (Emergency group only): the same
     *  config in two subs is two quotas, so identity alone must not
     *  collapse them. Keying by identity only reused the bracketed
     *  row of sub A for sub B's identical config and overwrote its
     *  remarks, stealing it to B's bracket (or stripping the
     *  bracket on a merged-file import); A then counted missing
     *  and the next sync stole it back. With the bracket in the
     *  key, a raw incoming config never reuses a bracketed row:
     *  it lands as its own row and rename/dedupe finish the job. */
    /** Loose Emergency identity: the same quota imported from its
     *  own sub and from the mother merged file parses with
     *  different defaults (blank vs "none"/"tcp", host case,
     *  alpn order, user chain/system flags), so exact
     *  duplicateIdentity never matched and 35 unbracketed copies
     *  survived every dedupe (168 total, phone log 2026-12-29
     *  21:02). Normalize those away; credential/server/port and
     *  real transport fields still distinguish quotas. */
    fun emergencyIdentity(profile: ProfileItem): String {
        fun n(v: String?, vararg defaults: String): String {
            val t = v?.trim().orEmpty()
            return if (t.isEmpty() || defaults.any { t.equals(it, true) }) ""
            else t
        }
        fun host(v: String?): String =
            n(v).lowercase().trimEnd('.')
        val parts = listOf(
            profile.configType.name,
            host(profile.server),
            profile.serverPort?.trim()?.toIntOrNull()?.toString()
                ?: n(profile.serverPort),
            n(profile.password), n(profile.method), n(profile.flow),
            n(profile.username),
            n(profile.network, "tcp").lowercase(),
            n(profile.headerType, "none").lowercase(),
            host(profile.host), n(profile.path), n(profile.headers),
            n(profile.seed), n(profile.quicSecurity), n(profile.quicKey),
            n(profile.mode), n(profile.serviceName), host(profile.authority),
            n(profile.xhttpMode), n(profile.xhttpExtra),
            n(profile.security, "none").lowercase(), host(profile.sni),
            profile.alpn.orEmpty().split(",").map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }.sorted().joinToString(","),
            n(profile.fingerPrint).lowercase(),
            if (profile.insecure == true) "1" else "",
            n(profile.echConfigList), n(profile.publicKey),
            n(profile.shortId), n(profile.secretKey),
            n(profile.preSharedKey), n(profile.localAddress),
            n(profile.reserved), n(profile.allowedIPs),
            n(profile.obfs).lowercase(), n(profile.obfsPassword),
            n(profile.minPacketSize), n(profile.maxPacketSize),
            n(profile.portHopping), n(profile.bandwidthDown),
            n(profile.bandwidthUp), n(profile.finalMask),
        )
        return parts.joinToString("\u0001")
    }

    fun dedupeGuids(
        incoming: Map<String, ProfileItem>,
        existing: Map<String, ProfileItem?>,
        preserveEmergencyBrackets: Boolean = false,
    ): Map<String, String> {
        fun key(profile: ProfileItem): Pair<Int?, String> =
            (if (preserveEmergencyBrackets) {
                emergencyBracketNumber(profile.remarks)
            } else null) to if (preserveEmergencyBrackets) {
                emergencyIdentity(profile)
            } else {
                profile.duplicateIdentity().toString()
            }
        val byIdentity = HashMap<Pair<Int?, String>, String>()
        if (preserveEmergencyBrackets) {
            // Unbracketed (mother-file) copy of a bracketed quota
            // resolves to the bracketed row; the caller must not
            // overwrite it (saveServerProfiles skips that write),
            // so no duplicate row is created at all.
            existing.forEach { (guid, profile) ->
                if (profile != null &&
                    emergencyBracketNumber(profile.remarks) != null
                ) {
                    byIdentity.putIfAbsent(
                        null to emergencyIdentity(profile), guid
                    )
                }
            }
        }
        existing.forEach { (guid, profile) ->
            if (profile != null) byIdentity.putIfAbsent(key(profile), guid)
        }
        return incoming.mapValues { (guid, profile) ->
            byIdentity.getOrPut(key(profile)) { guid }
        }
    }

    enum class LanMode { MIXED, SOCKS, HTTP }

    fun lanMode(raw: String?): LanMode = when (raw?.trim()?.lowercase()) {
        "socks" -> LanMode.SOCKS
        "http" -> LanMode.HTTP
        else -> LanMode.MIXED
    }

    /** Ports for the LAN inbounds. Mixed = SOCKS on [port], HTTP on
     *  port+1 (Xray has no single-port mixed inbound here). */
    fun lanPorts(mode: LanMode, port: Int): List<Pair<String, Int>> {
        val base = port.coerceIn(1, 65534)
        return when (mode) {
            LanMode.MIXED -> listOf("socks" to base, "http" to base + 1)
            LanMode.SOCKS -> listOf("socks" to base)
            LanMode.HTTP -> listOf("http" to base)
        }
    }

    fun validPort(raw: String?): Boolean =
        raw?.trim()?.toIntOrNull()?.let { it in 1..65535 } == true

    /** Bind choice: "lan" (default, detected LAN address), "all"
     *  (0.0.0.0, only when the user explicitly picks it), or a literal
     *  IPv4 address. Returns null for an invalid literal. */
    fun resolveBind(choice: String?, detectedLanIp: String?): String? =
        when (val c = choice?.trim()?.lowercase().orEmpty()) {
            "", "lan" -> detectedLanIp?.takeIf { isIpv4(it) }
            "all" -> "0.0.0.0"
            else -> c.takeIf { isIpv4(it) }
        }

    fun isIpv4(value: String): Boolean {
        val parts = value.split(".")
        return parts.size == 4 && parts.all {
            it.isNotEmpty() && it.all(Char::isDigit) &&
                (it.toIntOrNull() ?: -1) in 0..255 &&
                (it.length == 1 || !it.startsWith("0"))
        }
    }

    fun isPrivateLanIp(value: String): Boolean {
        if (!isIpv4(value)) return false
        val p = value.split(".").map { it.toInt() }
        return p[0] == 10 || p[0] == 192 && p[1] == 168 ||
            p[0] == 172 && p[1] in 16..31 || p[0] == 169 && p[1] == 254
    }

    /** QR payload another device can scan/type: plain proxy URI. The
     *  password is included only when auth is set, as the user asked
     *  for a connect QR; it never goes to logs. */
    fun lanQrPayload(
        mode: LanMode, host: String, port: Int,
        username: String?, password: String?,
    ): String {
        val scheme = if (mode == LanMode.HTTP) "http" else "socks5"
        val auth = if (!username.isNullOrBlank() && !password.isNullOrBlank()) {
            "${urlEncode(username)}:${urlEncode(password)}@"
        } else ""
        return "$scheme://$auth$host:$port#SilcoNG-LAN"
    }

    private fun urlEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** Warm delay: both requests must succeed, only the second counts. */
    fun warmResult(first: Long, second: () -> Long): Long =
        if (first < 0) -1 else second()

    // ── Multi-select ────────────────────────────────────────────────

    /** Toggle one guid; returns the new selection (order preserved). */
    fun toggleSelection(selected: Set<String>, guid: String): Set<String> =
        if (guid in selected) selected - guid else selected + guid

    /** Export partition: locked (system/Emergency) guids are skipped. */
    fun partitionExportable(
        selected: Collection<String>,
        isLocked: (String) -> Boolean,
    ): Pair<List<String>, List<String>> =
        selected.partition { !isLocked(it) }

    /** Delete partition: system guids need their own confirmation. */
    fun partitionDeletable(
        selected: Collection<String>,
        isSystem: (String) -> Boolean,
    ): Pair<List<String>, List<String>> =
        selected.partition { !isSystem(it) }

    // ── Routing validation ──────────────────────────────────────────

    /** First validation error key, or null when the rule is usable. */
    fun routingError(rule: RulesetItem): String? {
        if (rule.remarks.isNullOrBlank()) return "remarks"
        if (rule.outboundTag.isBlank()) return "outbound"
        val hasCondition = !rule.domain.isNullOrEmpty() || !rule.ip.isNullOrEmpty() ||
            !rule.process.isNullOrEmpty() || !rule.port.isNullOrBlank() ||
            !rule.protocol.isNullOrEmpty()
        if (!hasCondition) return "condition"
        rule.domain?.forEach { if (!validDomainRule(it)) return "domain" }
        rule.ip?.forEach { if (!validIpRule(it)) return "ip" }
        rule.process?.forEach { if (!validPackage(it)) return "process" }
        if (!rule.port.isNullOrBlank() && !validPortRule(rule.port!!)) return "port"
        return null
    }

    fun validDomainRule(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty() || value.any { it.isWhitespace() || it.isISOControl() }) return false
        val body = when {
            value.startsWith("domain:") -> value.removePrefix("domain:")
            value.startsWith("full:") -> value.removePrefix("full:")
            value.startsWith("keyword:") -> return value.length > 8
            value.startsWith("regexp:") -> return runCatching {
                Regex(value.removePrefix("regexp:")); true
            }.getOrDefault(false)
            value.startsWith("geosite:") || value.startsWith("ext:") -> return value.length > 8
            else -> value
        }
        if (body.isEmpty() || body.startsWith(".") || body.endsWith(".") ||
            body.contains("..") || body.contains("/") || body.contains(":")
        ) return false
        return body.split(".").all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
                !label.startsWith("-") && !label.endsWith("-")
        }
    }

    fun validIpRule(raw: String): Boolean {
        val value = raw.trim()
        if (value.startsWith("geoip:") || value.startsWith("ext:")) return value.length > 6
        val parts = value.split("/")
        if (parts.size > 2) return false
        val address = parts[0]
        val isV6 = address.contains(":")
        // Reject hostnames before any lookup: literals only.
        if (!isV6 && !isIpv4(address)) return false
        val parsed = runCatching { InetAddress.getByName(address) }.getOrNull() ?: return false
        if (isV6 && !address.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return false
        if (parsed.hostAddress.isNullOrBlank()) return false
        if (parts.size == 2) {
            val prefix = parts[1].toIntOrNull() ?: return false
            if (prefix !in 0..(if (isV6) 128 else 32)) return false
        }
        return true
    }

    fun validPackage(raw: String): Boolean {
        val value = raw.trim()
        return value.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))
    }

    fun validPortRule(raw: String): Boolean =
        raw.split(",").all { part ->
            val range = part.trim().split("-")
            when (range.size) {
                1 -> validPort(range[0])
                2 -> {
                    val a = range[0].trim().toIntOrNull()
                    val b = range[1].trim().toIntOrNull()
                    a != null && b != null && a in 1..65535 && b in a..65535
                }
                else -> false
            }
        }
}
