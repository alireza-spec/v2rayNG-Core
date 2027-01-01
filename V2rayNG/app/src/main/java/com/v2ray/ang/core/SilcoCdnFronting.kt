package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.TrojanFmt
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.fmt.VmessFmt
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.InetSocketAddress
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/**
 * CDN Fronting, ported from V2rayAG (lib/engine/fronting.dart,
 * lib/engine/scanner.dart and the Store host finder):
 *
 *  - A clean CDN edge IP replaces the connect address while the original
 *    SNI and Host are preserved (filled in from the original address when
 *    the config left them empty, so the TLS/Host routing still reaches
 *    the real server behind the CDN).
 *  - A front host optionally overrides the SNI only; the Host header /
 *    gRPC authority stay the config's own, exactly like V2rayAG.
 *  - Front domains are tested with a real TLS handshake (certificate
 *    must validate for the SNI) plus GET /cdn-cgi/trace against a
 *    Cloudflare edge IP; only a reply carrying "colo=" passes.
 *  - Clean IPs are scanned from Cloudflare's published ranges with the
 *    same three stages as V2rayAG: probe many, re-probe the fastest
 *    five times keeping stable ones, then a real download-speed test.
 *
 * Applied at config-build time on a copy of the profile
 * (CoreConfigManager.convertProfile2Outbound), so stored configs are
 * never rewritten and connect + ping both see the fronted address.
 * Only VMess/VLESS/Trojan over a CDN transport qualify (TLS mode, or
 * plain-HTTP mode for VMess/VLESS without TLS); REALITY,
 * WireGuard/WARP and the Psiphon SOCKS lane are untouched. QUIC has
 * no Xray CDN transport to wire here — Psiphon's fronted-meek-QUIC
 * lives in Psiphon Settings (protocol mode CDN fronting, carrier
 * QUIC) and the UI says so instead of faking a QUIC option.
 * Psiphon has no custom front-domain setting (its fronted-meek
 * transports use Psiphon's own fronting domains from the server list),
 * so there is nothing honest to apply there.
 *
 * MahsaNG parity additions: CDN type (Cloudflare/Akamai/Fastly/
 * CloudFront/custom ranges) driving the built-in front hosts and the
 * clean-IP scanner, SNI mode (preserve / front host / no SNI), TLS
 * fingerprint profile + ALPN, skip-certificate, a saved clean-IP
 * list, and Raw / AES-encrypted export of the fronted profile with
 * copy and add-to-list.
 */
object SilcoCdnFronting {

    private const val K_ENABLED = "silco_cdn_enabled"
    private const val K_CLEAN_IP = "silco_cdn_clean_ip"
    private const val K_FRONT_HOST = "silco_cdn_front_host"
    private const val K_USER_HOSTS = "silco_cdn_user_hosts"
    private const val K_HOST_RESULTS = "silco_cdn_host_results"
    private const val K_IP_RESULTS = "silco_cdn_ip_results"
    private const val K_CDN_TYPE = "silco_cdn_type"
    private const val K_TRANSPORT = "silco_cdn_transport"
    private const val K_SNI_MODE = "silco_cdn_sni_mode"
    private const val K_TLS_PROFILE = "silco_cdn_tls_profile"
    private const val K_ALPN = "silco_cdn_alpn"
    private const val K_SKIP_CERT = "silco_cdn_skip_cert"
    private const val K_CUSTOM_RANGES = "silco_cdn_custom_ranges"
    private const val K_USER_IPS = "silco_cdn_user_ips"
    private const val K_BUILTIN = "silco_cdn_builtin_configs"

    /** CDN whose edge ranges/hosts the scanner and built-ins use. */
    enum class CdnType { CLOUDFLARE, AKAMAI, FASTLY, CLOUDFRONT, CUSTOM }

    /** Config-side CDN carrier. QUIC is Psiphon-only (see class doc). */
    enum class CdnTransport { TLS, HTTP }

    enum class SniMode { PRESERVE, FRONT_HOST, NO_SNI }

    /** Xray uTLS fingerprint profiles. */
    enum class TlsProfile(val fingerprint: String?) {
        DEFAULT(null), CHROME("chrome"), FIREFOX("firefox"),
        SAFARI("safari"), IOS("ios"), ANDROID("android"),
        EDGE("edge"), RANDOM("random")
    }

    enum class AlpnMode(val value: String?) {
        DEFAULT(null), H2("h2"), HTTP11("http/1.1"), H2_HTTP11("h2,http/1.1")
    }

    /**
     * Marks "send no SNI" on the applied copy. A blank sni would be
     * back-filled from Host/server by CoreOutboundBuilder, so the
     * builder recognises this sentinel and emits no serverName.
     * Never stored in a saved profile: export strips it (a share URI
     * cannot express no-SNI; re-import then uses the config's SNI).
     */
    const val NO_SNI_SENTINEL = " "

    /**
     * Front/SNI candidates, identical to V2rayAG's audited list
     * (2026-12-22: only Cloudflare-fronted hosts; the in-app probe on
     * the user's own operator is the decider for each one).
     */
    val FRONT_HOSTS = listOf(
        "speed.cloudflare.com",
        "www.cloudflare.com",
        "cdnjs.cloudflare.com",
        "developers.cloudflare.com",
        "dash.cloudflare.com",
        "blog.cloudflare.com",
        "workers.cloudflare.com",
        "pages.cloudflare.com",
        "one.one.one.one",
        "cloudflare.com",
        "static.cloudflareinsights.com",
        "discord.com",
        "canva.com", "medium.com", "gitlab.com", "nodejs.org",
        "chatgpt.com", "openai.com", "claude.ai", "anthropic.com",
        "perplexity.ai", "notion.so", "linear.app", "npmjs.com",
        "cdn.jsdelivr.net", "codepen.io", "signal.org", "shopify.com",
        "www.shopify.com", "udemy.com", "sourceforge.net", "creativecommons.org",
        "phpbb.com", "artstation.com", "www.speedtest.net", "www.digitalocean.com",
        "www.fiverr.com", "fiverr.com", "netlify.com", "helm.sh",
        "vuejs.org", "nuxt.com", "vitejs.dev", "kubernetes.io",
        "letsencrypt.org", "e7.c.lencr.org", "cdnjs.com", "jsdelivr.com",
        "coingecko.cfd",
        "chat.deepseek.com",
        "www.hcaptcha.com",
        "sciencedirect.com",
        "stackoverflow.com", "etsy.com", "glassdoor.com", "upwork.com",
        "coursera.org", "khanacademy.org", "edx.org", "duolingo.com",
        "figma.com", "asana.com", "slack.com", "mastodon.social",
        "bluesky.social", "deviantart.com", "behance.net", "dribbble.com",
        "pnpm.io", "cert-manager.io", "smashingmagazine.com", "istio.io",
        "cilium.io", "linkerd.io", "tekton.dev", "crossplane.io",
        "www.figma.com", "api.openai.com", "gemini.google.com", "huggingface.co",
        "registry.npmjs.org", "objects.githubusercontent.com", "raw.githubusercontent.com"
    )

    /** Cloudflare's official IPv4 ranges (https://www.cloudflare.com/ips-v4). */
    val CF_RANGES = listOf(
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22",
        "141.101.64.0/18", "108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20",
        "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13",
        "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22"
    )

    /**
     * Akamai edge blocks from Akamai's published IPv4 CIDR list
     * (techdocs.akamai.com akamai_ipv4_CIDRs.txt, snapshot 2026-12-25).
     */
    val AKAMAI_RANGES = listOf(
        "2.16.0.0/13", "23.0.0.0/12", "23.192.0.0/11",
        "23.32.0.0/11", "95.100.0.0/15", "184.24.0.0/13"
    )

    /** Fastly ranges from api.fastly.com/public-ip-list (2026-12-25). */
    val FASTLY_RANGES = listOf(
        "23.235.32.0/20", "43.249.72.0/22", "90.98.0.0/17", "90.98.128.0/18",
        "103.244.50.0/24", "103.245.222.0/23", "103.245.224.0/24",
        "104.156.80.0/20", "140.248.64.0/18", "140.248.128.0/17",
        "146.75.0.0/17", "151.101.0.0/16", "157.52.64.0/18",
        "167.82.0.0/17", "167.82.128.0/20", "167.82.160.0/20",
        "167.82.224.0/20", "172.111.64.0/18", "185.31.16.0/22",
        "199.27.72.0/21", "199.232.0.0/16"
    )

    /**
     * Largest CloudFront global ranges from AWS's published list
     * (list-cloudfront-ips, snapshot 2026-12-25). A snapshot, not the
     * full list: the scanner verifies every hit live, so a stale
     * range only yields fewer hits, never a false clean IP.
     */
    val CLOUDFRONT_RANGES = listOf(
        "3.160.0.0/14", "13.32.0.0/15", "13.224.0.0/14", "18.64.0.0/14",
        "18.154.0.0/15", "18.160.0.0/15", "18.164.0.0/15", "18.172.0.0/15",
        "18.238.0.0/15", "18.244.0.0/15", "52.84.0.0/15", "54.192.0.0/16",
        "54.230.0.0/17", "65.8.0.0/16", "99.84.0.0/16", "99.86.0.0/16",
        "108.138.0.0/15", "108.156.0.0/14", "130.176.0.0/17",
        "143.204.0.0/16", "144.220.0.0/16", "205.251.208.0/20"
    )

    /** Built-in front/SNI candidates per CDN type (scanner decides). */
    val BUILTIN_HOSTS: Map<CdnType, List<String>> = mapOf(
        CdnType.CLOUDFLARE to FRONT_HOSTS,
        CdnType.AKAMAI to listOf(
            "www.akamai.com", "akamai.com", "www.microsoft.com",
            "www.apple.com", "www.adobe.com", "www.intel.com",
            "www.dell.com", "www.nike.com", "www.ikea.com"
        ),
        CdnType.FASTLY to listOf(
            "www.fastly.com", "fastly.com", "pypi.org", "cdn.shopify.com", "www.bbc.co.uk",
            "files.pythonhosted.org", "github.githubassets.com",
            "www.reddit.com", "www.nytimes.com", "www.theguardian.com"
        ),
        CdnType.CLOUDFRONT to listOf(
            "d1.awsstatic.com", "a0.awsstatic.com", "aws.amazon.com",
            "www.amazon.com", "m.media-amazon.com", "images-na.ssl-images-amazon.com"
        ),
        CdnType.CUSTOM to emptyList()
    )

    /** SNI the clean-IP scanner probes with, per CDN type. */
    fun probeHostFor(type: CdnType): String = when (type) {
        CdnType.CLOUDFLARE -> "speed.cloudflare.com"
        CdnType.AKAMAI -> "www.akamai.com"
        CdnType.FASTLY -> "www.fastly.com"
        CdnType.CLOUDFRONT -> "d1.awsstatic.com"
        CdnType.CUSTOM -> frontHost()
    }

    /** Edge ranges scanned for [type]; CUSTOM parses the user's CIDRs. */
    fun rangesFor(type: CdnType): List<String> = when (type) {
        CdnType.CLOUDFLARE -> CF_RANGES
        CdnType.AKAMAI -> AKAMAI_RANGES
        CdnType.FASTLY -> FASTLY_RANGES
        CdnType.CLOUDFRONT -> CLOUDFRONT_RANGES
        CdnType.CUSTOM -> parseCidrs(customRanges())
    }

    /** Valid IPv4 CIDRs from pasted text; invalid entries dropped. */
    fun parseCidrs(text: String): List<String> =
        text.split(Regex("[\\s,;]+")).map { it.trim() }
            .filter { cidr ->
                val ip = cidr.substringBefore('/')
                val prefix = cidr.substringAfter('/', "").toIntOrNull()
                isIpv4(ip) && prefix != null && prefix in 8..32
            }.distinct()

    // Transports that run over a CDN. V2rayAG: ws/grpc/httpupgrade/xhttp/
    // splithttp; v2rayNG also names HTTP/2 "h2"/"http", same CDN shape.
    private val CDN_NETWORKS = setOf(
        "ws", "grpc", "httpupgrade", "xhttp", "splithttp", "h2", "http"
    )

    // ── Settings (MMKV, consumed on the next config build) ──────────────

    // Smart's CDN stage leases fronting in memory instead of
    // flipping the persisted toggle: flipping it clobbered a user
    // toggle made during the stage, and a process death mid-stage
    // left fronting on forever. A lease dies with the process.
    @Volatile private var smartLeaseCount = 0
    fun acquireSmartLease() { synchronized(this) { smartLeaseCount++ } }
    fun releaseSmartLease() {
        synchronized(this) { if (smartLeaseCount > 0) smartLeaseCount-- }
    }
    fun enabled(): Boolean =
        smartLeaseCount > 0 || MmkvManager.decodeSettingsBool(K_ENABLED, false)
    /** Persisted user toggle only, ignoring any Smart lease. */
    fun storedEnabled(): Boolean =
        MmkvManager.decodeSettingsBool(K_ENABLED, false)
    fun setEnabled(v: Boolean) = MmkvManager.encodeSettings(K_ENABLED, v)
    fun cleanIp(): String = MmkvManager.decodeSettingsString(K_CLEAN_IP).orEmpty().trim()
    fun setCleanIp(v: String) = MmkvManager.encodeSettings(K_CLEAN_IP, v.trim())
    fun frontHost(): String = MmkvManager.decodeSettingsString(K_FRONT_HOST).orEmpty().trim()
    fun setFrontHost(v: String) = MmkvManager.encodeSettings(K_FRONT_HOST, v.trim().lowercase())
    fun cdnType(): CdnType = runCatching {
        CdnType.valueOf(MmkvManager.decodeSettingsString(K_CDN_TYPE).orEmpty())
    }.getOrDefault(CdnType.CLOUDFLARE)
    fun setCdnType(v: CdnType) = MmkvManager.encodeSettings(K_CDN_TYPE, v.name)
    fun transport(): CdnTransport = runCatching {
        CdnTransport.valueOf(MmkvManager.decodeSettingsString(K_TRANSPORT).orEmpty())
    }.getOrDefault(CdnTransport.TLS)
    fun setTransport(v: CdnTransport) = MmkvManager.encodeSettings(K_TRANSPORT, v.name)
    fun sniMode(): SniMode = runCatching {
        SniMode.valueOf(MmkvManager.decodeSettingsString(K_SNI_MODE).orEmpty())
    }.getOrDefault(SniMode.FRONT_HOST)
    fun setSniMode(v: SniMode) = MmkvManager.encodeSettings(K_SNI_MODE, v.name)
    fun tlsProfile(): TlsProfile = runCatching {
        TlsProfile.valueOf(MmkvManager.decodeSettingsString(K_TLS_PROFILE).orEmpty())
    }.getOrDefault(TlsProfile.DEFAULT)
    fun setTlsProfile(v: TlsProfile) = MmkvManager.encodeSettings(K_TLS_PROFILE, v.name)
    fun alpnMode(): AlpnMode = runCatching {
        AlpnMode.valueOf(MmkvManager.decodeSettingsString(K_ALPN).orEmpty())
    }.getOrDefault(AlpnMode.DEFAULT)
    fun setAlpnMode(v: AlpnMode) = MmkvManager.encodeSettings(K_ALPN, v.name)
    /** Skip certificate verification on fronted TLS configs
     *  (allowInsecure). Scanner probes stay strict regardless. */
    /** MahsaNG "Add built-in configs": include the built-in front
     *  domains in scans/exports; off = only the user's own hosts. */
    fun builtInConfigs(): Boolean =
        MmkvManager.decodeSettingsBool(K_BUILTIN, true)
    fun setBuiltInConfigs(v: Boolean) = MmkvManager.encodeSettings(K_BUILTIN, v)

    fun skipCert(): Boolean = MmkvManager.decodeSettingsBool(K_SKIP_CERT, false)
    fun setSkipCert(v: Boolean) = MmkvManager.encodeSettings(K_SKIP_CERT, v)
    fun customRanges(): String =
        MmkvManager.decodeSettingsString(K_CUSTOM_RANGES).orEmpty()
    fun setCustomRanges(v: String) = MmkvManager.encodeSettings(K_CUSTOM_RANGES, v)

    /** Saved clean IPs (user list, tap to use as the clean IP). */
    fun userIps(): List<String> =
        MmkvManager.decodeSettingsString(K_USER_IPS).orEmpty()
            .lines().map { it.trim() }.filter { isValidCleanIp(it) && it.isNotEmpty() }
            .distinct()

    fun addUserIps(text: String): Int {
        val current = userIps().toMutableList()
        var added = 0
        for (raw in text.split(Regex("[\\s,;]+"))) {
            val ip = raw.trim().trim('[', ']')
            if (ip.isEmpty() || !isValidCleanIp(ip)) continue
            if (ip !in current && current.size < 64) {
                current += ip
                added++
            }
        }
        if (added > 0) MmkvManager.encodeSettings(K_USER_IPS, current.joinToString("\n"))
        return added
    }

    fun clearUserIps() = MmkvManager.encodeSettings(K_USER_IPS, "")

    fun userHosts(): List<String> =
        MmkvManager.decodeSettingsString(K_USER_HOSTS).orEmpty()
            .lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

    /** Built-ins for [type] + user-added hosts, deduplicated. */
    fun allHosts(type: CdnType = cdnType()): List<String> {
        val seen = HashSet<String>()
        val builtins = if (builtInConfigs()) BUILTIN_HOSTS[type].orEmpty()
            else emptyList()
        return (builtins + userHosts())
            .filter { seen.add(it.lowercase()) }
    }

    /**
     * Adds hosts from pasted text (one per line / comma / space), like
     * V2rayAG's addUserHosts. Invalid or duplicate entries are skipped,
     * never stored. Returns how many new hosts were added.
     */
    fun addUserHosts(text: String): Int {
        val known = (BUILTIN_HOSTS.values.flatten() + userHosts())
            .map { it.lowercase() }.toMutableSet()
        val current = userHosts().toMutableList()
        var added = 0
        for (raw in text.split(Regex("[\\s,;]+"))) {
            val host = raw.trim().lowercase()
                .replace(Regex("^https?://"), "")
                .substringBefore('/')
                .trimEnd('.')
            if (!isValidFrontHost(host) || host.isEmpty()) continue
            if (known.add(host)) {
                current += host
                added++
            }
        }
        if (added > 0) MmkvManager.encodeSettings(K_USER_HOSTS, current.joinToString("\n"))
        return added
    }

    /** Last host-scan verdicts, "host=ms" lines; ms < 0 means no answer. */
    fun hostResults(): Map<String, Long> =
        MmkvManager.decodeSettingsString(K_HOST_RESULTS).orEmpty().lines()
            .mapNotNull { line ->
                val host = line.substringBefore('=', "").trim()
                val ms = line.substringAfter('=', "").trim().toLongOrNull()
                if (host.isEmpty() || ms == null) null else host to ms
            }.toMap()

    fun saveHostResults(results: Map<String, Long>) {
        MmkvManager.encodeSettings(
            K_HOST_RESULTS,
            results.entries.joinToString("\n") { "${it.key}=${it.value}" }
        )
    }

    data class IpHit(
        val ip: String,
        val cdn: String,
        val colo: String,
        val ms: Long,
        val ok: Int = 0,
        val tries: Int = 0,
        val mbps: Double? = null
    ) {
        // V2rayAG ranking: stability first, then latency, then speed.
        val score: Double get() = ok * 200.0 - ms + (mbps ?: 0.0) * 10
    }

    /** Last clean-IP scan, "ip|cdn|colo|ms|ok|tries|mbps" lines. */
    fun ipResults(): List<IpHit> =
        MmkvManager.decodeSettingsString(K_IP_RESULTS).orEmpty().lines()
            .mapNotNull { line ->
                val p = line.split('|')
                if (p.size < 6) return@mapNotNull null
                IpHit(
                    ip = p[0], cdn = p[1], colo = p[2],
                    ms = p[3].toLongOrNull() ?: return@mapNotNull null,
                    ok = p[4].toIntOrNull() ?: 0,
                    tries = p[5].toIntOrNull() ?: 0,
                    mbps = p.getOrNull(6)?.toDoubleOrNull()
                )
            }

    fun saveIpResults(hits: List<IpHit>) {
        MmkvManager.encodeSettings(
            K_IP_RESULTS,
            hits.joinToString("\n") {
                "${it.ip}|${it.cdn}|${it.colo}|${it.ms}|${it.ok}|${it.tries}|${it.mbps ?: ""}"
            }
        )
    }

    // ── Validation (mirrors V2rayAG validFrontHost) ─────────────────────

    private val FRONT_HOST_REGEX = Regex(
        """^(?!-)[A-Za-z0-9-]{1,63}(?<!-)(\.(?!-)[A-Za-z0-9-]{1,63}(?<!-))*\.[A-Za-z]{2,}$"""
    )

    /** A front/SNI hostname; empty is valid and means "not set". */
    fun isValidFrontHost(value: String): Boolean {
        val t = value.trim()
        if (t.isEmpty()) return true
        if (t.length > 253 || t.startsWith('.') || t.endsWith('.')) return false
        return FRONT_HOST_REGEX.matches(t)
    }

    fun isIpv4(text: String): Boolean {
        val parts = text.trim().split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.length == 1 || part[0] != '0') && part.toInt() in 0..255
        }
    }

    /** A clean connect address: IPv4, or a bracketless IPv6 literal. */
    fun isValidCleanIp(value: String): Boolean {
        val t = value.trim()
        if (t.isEmpty()) return true
        if (isIpv4(t)) return true
        // IPv6: hex groups and colons, with "::" compression or 8 groups.
        if (!t.contains(':') || t.any { it !in "0123456789abcdefABCDEF:." }) return false
        return runCatching {
            java.net.InetAddress.getByName(t).hostAddress?.contains(':') == true
        }.getOrDefault(false)
    }

    // ── Apply ────────────────────────────────────────────────────────────

    /** True for configs that run over a CDN: WS/gRPC/upgrade/xhttp/h2 + TLS. */
    fun isCdnProfile(
        profile: ProfileItem,
        transport: CdnTransport = CdnTransport.TLS
    ): Boolean {
        if (profile.configType != EConfigType.VMESS &&
            profile.configType != EConfigType.VLESS &&
            profile.configType != EConfigType.TROJAN
        ) return false
        val network = profile.network.orEmpty().trim().lowercase()
        if (network !in CDN_NETWORKS) return false
        val security = profile.security.orEmpty().trim().lowercase()
        return when (transport) {
            CdnTransport.TLS ->
                // Trojan implies TLS when the field is blank, same as V2rayAG.
                security == AppConfig.TLS ||
                    (security.isEmpty() && profile.configType == EConfigType.TROJAN)
            CdnTransport.HTTP ->
                // Plain-HTTP CDN edge: no TLS to front, Host routes.
                // Trojan is TLS by definition and gRPC needs h2/TLS
                // at a CDN edge, so neither qualifies here.
                profile.configType != EConfigType.TROJAN &&
                    network != "grpc" &&
                    (security.isEmpty() || security == "none")
        }
    }

    /** Everything [applyToProfile] can change, from settings or tests. */
    data class CdnOptions(
        val cleanIp: String = "",
        val frontHost: String = "",
        val transport: CdnTransport = CdnTransport.TLS,
        val sniMode: SniMode = SniMode.FRONT_HOST,
        val skipCert: Boolean = false,
        val tlsProfile: TlsProfile = TlsProfile.DEFAULT,
        val alpnMode: AlpnMode = AlpnMode.DEFAULT
    )

    fun currentOptions(): CdnOptions = CdnOptions(
        cleanIp = cleanIp(), frontHost = frontHost(),
        transport = transport(), sniMode = sniMode(),
        skipCert = skipCert(), tlsProfile = tlsProfile(),
        alpnMode = alpnMode()
    )

    /**
     * The profile as it should be dialled with fronting on, or the
     * profile itself when fronting is off / not applicable / nothing is
     * set. Never mutates the stored profile: a copy is rewritten.
     *
     * Clean IP: address swapped, SNI/Host preserved — filled from the
     * original host/address when empty, because after the swap nothing
     * else remembers the real name (the outbound builder would fall
     * back to the IP and the CDN could not route the request).
     * Front host: SNI overridden only; Host/authority untouched.
     */
    fun applyToProfile(profile: ProfileItem): ProfileItem {
        if (!enabled()) return profile
        return applyToProfile(profile, currentOptions())
    }

    fun applyToProfile(profile: ProfileItem, cleanIp: String, frontHost: String): ProfileItem =
        applyToProfile(profile, CdnOptions(cleanIp = cleanIp, frontHost = frontHost))

    fun applyToProfile(profile: ProfileItem, options: CdnOptions): ProfileItem {
        val ip = options.cleanIp.trim()
        val front = options.frontHost.trim().lowercase()
        val tls = options.transport == CdnTransport.TLS
        val useIp = ip.isNotEmpty() && isValidCleanIp(ip)
        val useFront = tls && options.sniMode == SniMode.FRONT_HOST &&
            front.isNotEmpty() && isValidFrontHost(front)
        val useNoSni = tls && options.sniMode == SniMode.NO_SNI
        val useSkipCert = tls && options.skipCert
        val useTlsProfile = tls && options.tlsProfile != TlsProfile.DEFAULT
        val useAlpn = tls && options.alpnMode != AlpnMode.DEFAULT
        if (!useIp && !useFront && !useNoSni && !useSkipCert &&
            !useTlsProfile && !useAlpn
        ) return profile
        if (!isCdnProfile(profile, options.transport)) return profile

        val out = profile.copy()
        if (useIp) {
            val original = out.server.orEmpty().trim()
            // Host may be a comma list and/or carry a port
            // ("a.com,b.com", "a.com:443"): copying it verbatim
            // into SNI/:authority produced an invalid TLS name
            // and every fronted handshake failed.
            val realName = listOf(
                out.sni, out.host, out.authority, original
            ).firstNotNullOfOrNull { candidate ->
                candidate?.split(",")?.firstOrNull()?.trim()
                    ?.substringBefore(":")?.trim()
                    ?.takeIf { it.isNotEmpty() && isValidFrontHost(it) }
            }
            if (realName == null) {
                // No real name anywhere (address already an IP,
                // SNI/Host/authority blank): swapping in the clean
                // IP leaves the CDN nothing to route by and the
                // builder would send Host=<clean IP>. Keep the
                // original address; front/SNI options below may
                // still apply on their own.
                LogUtil.w(
                    AppConfig.TAG,
                    "CDN fronting: no real host name for ${profile.remarks}, " +
                        "clean IP not applied"
                )
            } else {
                out.server = ip
                if (tls && out.sni.isNullOrBlank()) out.sni = realName
                if (out.host.isNullOrBlank()) out.host = realName
                // gRPC routes by :authority, not Host; keep it
                // pointing at the real name (never the clean IP,
                // never a comma list) after the address swap.
                if (out.network.orEmpty().trim().lowercase() == "grpc" &&
                    out.authority.isNullOrBlank()
                ) {
                    out.authority = realName
                }
            }
        }
        if (useFront) out.sni = front
        // No SNI: Host/authority above still carry the real name for
        // CDN routing; only the TLS ClientHello name is dropped.
        // The certificate must still verify against the real name,
        // or the core checks it against the clean IP and every
        // no-SNI handshake fails unless cert checking is skipped.
        if (useNoSni) {
            if (out.verifyPeerCertByName.isNullOrBlank() &&
                !options.skipCert && out.insecure != true &&
                out.pinnedCA256.isNullOrBlank()
            ) {
                val realName = listOf(
                    out.sni, out.host?.split(",")?.firstOrNull(),
                    out.authority, profile.server
                ).firstOrNull { candidate ->
                    !candidate.isNullOrBlank() &&
                        candidate.trim() != NO_SNI_SENTINEL &&
                        isValidFrontHost(candidate.trim())
                }?.trim()
                if (realName != null) out.verifyPeerCertByName = realName
            }
            out.sni = NO_SNI_SENTINEL
        }
        if (useSkipCert) out.insecure = true
        if (useTlsProfile) out.fingerPrint = options.tlsProfile.fingerprint
        if (useAlpn) out.alpn = options.alpnMode.value
        if (out != profile) {
            LogUtil.i(
                AppConfig.TAG,
                "CDN fronting applied: ${profile.remarks} " +
                    "addr=${out.server} sni=${out.sni} host=${out.host}"
            )
        }
        return out
    }

    /** How many stored configs fronting would apply to (for the UI). */
    fun eligibleCount(): Pair<Int, Int> {
        val guids = MmkvManager.decodeAllServerList()
        var eligible = 0
        for (guid in guids) {
            val profile = MmkvManager.decodeServerConfig(guid) ?: continue
            if (!MmkvManager.isShareLockedProfile(profile) &&
                isCdnProfile(profile, transport())) eligible++
        }
        return eligible to guids.size
    }

    /** Stored configs fronting applies to, for export (guid to profile). */
    fun eligibleProfiles(): List<Pair<String, ProfileItem>> =
        MmkvManager.decodeAllServerList().mapNotNull { guid ->
            val profile = MmkvManager.decodeServerConfig(guid) ?: return@mapNotNull null
            if (!MmkvManager.isShareLockedProfile(profile) &&
                isCdnProfile(profile, transport())) guid to profile else null
        }

    // ── Probes (real TLS, certificate validated for the SNI) ────────────

    data class ProbeHit(val ip: String, val colo: String, val ms: Long)

    /**
     * One real probe: TCP + TLS with [sni] to [ip]:443, then an HTTP
     * GET. Returns the lower-cased response head and elapsed ms, or
     * null. No certificate bypass: the certificate must validate for
     * the SNI, so a spoofed or broken endpoint can never pass — the
     * same rule as V2rayAG's probeIp/probeCdn.
     */
    private fun tlsProbe(ip: String, sni: String, path: String, timeoutMs: Int): Pair<String, Long>? {
        val started = System.currentTimeMillis()
        var socket: SSLSocket? = null
        return try {
            socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket.connect(InetSocketAddress(ip, 443), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.sslParameters = socket.sslParameters.apply {
                serverNames = listOf(SNIHostName(sni))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            socket.startHandshake()
            val out = socket.outputStream
            out.write(
                ("GET $path HTTP/1.1\r\nHost: $sni\r\n" +
                    "User-Agent: Mozilla/5.0\r\nAccept: */*\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII)
            )
            out.flush()
            val buf = ByteArray(8192)
            val text = StringBuilder()
            val input = socket.inputStream
            while (text.length < 8192) {
                val n = input.read(buf)
                if (n < 0) break
                text.append(String(buf, 0, n, Charsets.ISO_8859_1))
                if (text.contains("\r\n\r\n") && text.length > 512) break
            }
            if (text.isEmpty()) null
            else text.toString().lowercase() to
                (System.currentTimeMillis() - started).coerceAtLeast(1)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    /** Plain-HTTP probe (HTTP carrier): GET / on port 80, Host=[host]. */
    private fun httpProbe(ip: String, host: String, timeoutMs: Int): Pair<String, Long>? {
        val started = System.currentTimeMillis()
        var socket: java.net.Socket? = null
        return try {
            socket = java.net.Socket()
            socket.connect(InetSocketAddress(ip, 80), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.outputStream.write(
                ("GET / HTTP/1.1\r\nHost: $host\r\n" +
                    "User-Agent: Mozilla/5.0\r\nAccept: */*\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII)
            )
            socket.outputStream.flush()
            val buf = ByteArray(8192)
            val text = StringBuilder()
            val input = socket.inputStream
            while (text.length < 8192) {
                val n = input.read(buf)
                if (n < 0) break
                text.append(String(buf, 0, n, Charsets.ISO_8859_1))
                if (text.contains("\r\n\r\n")) break
            }
            if (text.isEmpty()) null
            else text.toString().lowercase() to
                (System.currentTimeMillis() - started).coerceAtLeast(1)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun cdnName(type: CdnType): String? = when (type) {
        CdnType.CLOUDFLARE -> "Cloudflare"
        CdnType.AKAMAI -> "Akamai"
        CdnType.FASTLY -> "Fastly"
        CdnType.CLOUDFRONT -> "CloudFront"
        CdnType.CUSTOM -> null
    }

    /**
     * Front-domain probe through [ip] with [sni]. Cloudflare keeps
     * the strict rule (GET /cdn-cgi/trace, only "colo=" passes).
     * Other CDNs: certificate must validate for the SNI (TLS mode)
     * and the edge must answer HTTP with that CDN's headers or a
     * non-error status — a 403 from the right CDN still proves the
     * SNI reaches its edge, which is what fronting needs.
     */
    fun probeFront(
        ip: String,
        sni: String,
        type: CdnType = CdnType.CLOUDFLARE,
        transport: CdnTransport = CdnTransport.TLS,
        timeoutMs: Int = 4000
    ): ProbeHit? {
        if (type == CdnType.CLOUDFLARE && transport == CdnTransport.TLS) {
            val (head, ms) = tlsProbe(ip, sni, "/cdn-cgi/trace", timeoutMs) ?: return null
            val colo = Regex("""colo=(\w+)""").find(head)?.groupValues?.get(1) ?: return null
            return ProbeHit(ip, colo.uppercase(), ms)
        }
        val (head, ms) = (if (transport == CdnTransport.HTTP) {
            httpProbe(ip, sni, timeoutMs)
        } else {
            tlsProbe(ip, sni, "/", timeoutMs)
        }) ?: return null
        if (!head.startsWith("http/")) return null
        val status = head.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        val detected = detectCdn(head)
        val expected = cdnName(type)
        val ok = when {
            expected != null && detected == expected -> true
            expected == null && detected != null -> true
            else -> status in 200..399
        }
        return if (ok) ProbeHit(ip, detected.orEmpty(), ms) else null
    }

    private fun detectCdn(head: String): String? = when {
        head.contains("cf-ray") || head.contains("server: cloudflare") -> "Cloudflare"
        head.contains("x-served-by") || head.contains("fastly") ||
            head.contains("varnish") -> "Fastly"
        head.contains("akamai") -> "Akamai"
        head.contains("x-amz-cf-id") || head.contains("cloudfront") -> "CloudFront"
        head.contains("server: gws") || head.contains("server: esf") ||
            head.contains("server: gse") -> "Google"
        head.contains("x-azure-ref") -> "Azure"
        else -> null
    }

    /**
     * Clean-IP probe: GET / through [ip] with [sni]; the reply headers
     * must belong to a CDN and the status must not be an error, so dead
     * IPs and look-alike hosts are rejected (V2rayAG probeCdn).
     */
    fun probeCdnIp(
        ip: String,
        sni: String,
        type: CdnType = CdnType.CLOUDFLARE,
        transport: CdnTransport = CdnTransport.TLS,
        timeoutMs: Int = 4000
    ): IpHit? {
        val (head, ms) = (if (transport == CdnTransport.HTTP) {
            httpProbe(ip, sni, timeoutMs)
        } else {
            tlsProbe(ip, sni, "/", timeoutMs)
        }) ?: return null
        if (!head.startsWith("http/")) return null
        val status = head.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        if (status >= 500) return null
        val cdn = detectCdn(head) ?: return null
        // A hit for a different CDN than the one being scanned is not
        // a clean IP for this type (custom ranges accept any CDN).
        // A 403 carrying the right CDN's headers (CloudFront's root
        // path does this) still proves the edge answers for the SNI.
        val expected = cdnName(type)
        if (expected != null && cdn != expected) return null
        if (status >= 400 && expected == null) return null
        val colo = Regex("""cf-ray:\s*[0-9a-f]+-(\w+)""").find(head)
            ?.groupValues?.get(1)?.uppercase().orEmpty()
        return IpHit(ip, cdn, colo, ms)
    }

    /** Real download speed (Mbps) from one Cloudflare IP, ~5 s at most. */
    fun speedVia(ip: String, sni: String = "speed.cloudflare.com"): Double? {
        val started = System.currentTimeMillis()
        var bytes = 0L
        var socket: SSLSocket? = null
        try {
            socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket.connect(InetSocketAddress(ip, 443), 4000)
            socket.soTimeout = 5000
            socket.sslParameters = socket.sslParameters.apply {
                serverNames = listOf(SNIHostName(sni))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            socket.startHandshake()
            socket.outputStream.write(
                ("GET /__down?bytes=3000000 HTTP/1.1\r\nHost: $sni\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
            )
            socket.outputStream.flush()
            val buf = ByteArray(65536)
            val input = socket.inputStream
            while (System.currentTimeMillis() - started <= 5000) {
                val n = input.read(buf)
                if (n < 0) break
                bytes += n
            }
        } catch (e: Exception) {
            // Partial data still counts below if enough arrived.
        } finally {
            runCatching { socket?.close() }
        }
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        return if (bytes < 100_000 || seconds <= 0) null else bytes * 8 / seconds / 1e6
    }

    // ── Scans ────────────────────────────────────────────────────────────

    fun randomIpIn(cidr: String, random: Random): String {
        val base = cidr.substringBefore('/').split('.')
            .fold(0L) { acc, octet -> (acc shl 8) or octet.toLong() }
        val prefix = cidr.substringAfter('/').toInt()
        val size = 1L shl (32 - prefix)
        val ip = (base and (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL) +
            random.nextLong(size)
        return "${(ip shr 24) and 255}.${(ip shr 16) and 255}." +
            "${(ip shr 8) and 255}.${ip and 255}"
    }

    // Weak-phone cap, same numbers as V2rayAG scanConcurrency().
    private fun scanConcurrency(): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        return when {
            cores <= 4 -> 8
            cores <= 6 -> 12
            else -> 16
        }
    }

    /**
     * Tests every front candidate as SNI against a Cloudflare edge IP
     * (the saved clean IP first, then random 104.16.0.0/13 addresses),
     * up to 3 tries each, 4 workers — V2rayAG's host finder. Returns
     * host to best ms, -1 for no answer. Cancellable; partial results
     * are returned through [onProgress] as they land.
     */
    /** Random IP from [ranges], weighted by range size. */
    fun pickWeightedIp(ranges: List<String>, random: Random): String {
        val sizes = ranges.map { 1L shl (32 - it.substringAfter('/').toInt()) }
        var x = random.nextLong(sizes.sum())
        for (i in ranges.indices) {
            if (x < sizes[i]) return randomIpIn(ranges[i], random)
            x -= sizes[i]
        }
        return randomIpIn(ranges.last(), random)
    }

    suspend fun scanFrontHosts(
        hosts: List<String>,
        type: CdnType = cdnType(),
        transport: CdnTransport = transport(),
        onProgress: (done: Int, total: Int, results: Map<String, Long>) -> Unit
    ): Map<String, Long> {
        val ranges = rangesFor(type)
        val savedIp = cleanIp().takeIf { it.isNotEmpty() && isIpv4(it) }
        val results = LinkedHashMap<String, Long>()
        var done = 0
        val semaphore = Semaphore(4)
        // Bounded + deduped: an unbounded pasted host list spawned
        // an async per entry on a weak phone.
        val boundedHosts = hosts.map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }.distinct().take(200)
        coroutineScope {
            boundedHosts.map { host ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        coroutineContext.ensureActive()
                        // kotlin Random is not thread-safe; sharing
                        // one across workers corrupted its state.
                        val random = Random(System.nanoTime() xor host.hashCode().toLong())
                        var ms = -1L
                        for (attempt in 0 until 3) {
                            if (ms > 0) break
                            coroutineContext.ensureActive()
                            val ip = when {
                                attempt == 0 && savedIp != null -> savedIp
                                ranges.isNotEmpty() -> pickWeightedIp(ranges, random)
                                else -> savedIp ?: break
                            }
                            probeFront(ip, host, type, transport)?.let { ms = it.ms }
                        }
                        synchronized(results) {
                            results[host] = ms
                            done++
                            onProgress(done, boundedHosts.size, LinkedHashMap(results))
                        }
                    }
                }
            }.awaitAll()
        }
        return results
    }

    /**
     * Three-stage clean-IP scan over Cloudflare's ranges, weighted by
     * range size (V2rayAG scanSmart): probe [count] random IPs with
     * [sni], re-probe the 30 fastest five times keeping those that
     * answer at least 3 of 5, then measure real download speed on the
     * best 8. [onProgress] reports (stage, done, total) and the
     * current ranked hits once stage 2 lands.
     */
    suspend fun scanCleanIps(
        count: Int = 200,
        type: CdnType = cdnType(),
        transport: CdnTransport = transport(),
        sni: String = probeHostFor(type).ifEmpty { frontHost() },
        onProgress: (stage: Int, done: Int, total: Int, hits: List<IpHit>) -> Unit
    ): List<IpHit> {
        val ranges = rangesFor(type)
        if (ranges.isEmpty() || sni.isBlank()) return emptyList()
        val random = Random(System.nanoTime())
        // A small custom range (e.g. one /32) holds fewer addresses
        // than [count]: cap the target at the address-space size and
        // bound the attempts, or this loop never ends and Stop
        // cannot interrupt it.
        val addressSpace = ranges.sumOf { 1L shl (32 - it.substringAfter('/').toInt()) }
        // Hard cap whatever the caller asks: scan pressure on a
        // weak phone/network is bounded here, not by the UI.
        val target = minOf(count.coerceIn(1, 1000).toLong(), addressSpace).toInt()
        val candidates = LinkedHashSet<String>()
        var guard = 0
        while (candidates.size < target && guard++ < target * 40 + 40) {
            coroutineContext.ensureActive()
            candidates += pickWeightedIp(ranges, random)
        }
        if (candidates.isEmpty()) return emptyList()

        // Stage 1: quick probe of many random IPs.
        val found = mutableListOf<IpHit>()
        var done1 = 0
        val semaphore = Semaphore(scanConcurrency())
        coroutineScope {
            candidates.map { ip ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        coroutineContext.ensureActive()
                        val hit = probeCdnIp(ip, sni, type, transport)
                        synchronized(found) {
                            if (hit != null) found += hit
                            done1++
                            if (done1 % 8 == 0 || done1 == candidates.size) {
                                onProgress(1, done1, candidates.size, emptyList())
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        if (found.isEmpty()) return emptyList()

        // Stage 2: five probes each for the 30 fastest; stable only.
        val top = found.sortedBy { it.ms }.take(30)
        var done2 = 0
        // Stage 2 used to run all 30 re-probes concurrently (30
        // simultaneous TLS handshakes) while stage 1 was capped;
        // same weak-phone cap applies here.
        val semaphore2 = Semaphore(scanConcurrency())
        val retested = coroutineScope {
            top.map { hit ->
                async(Dispatchers.IO) {
                    semaphore2.withPermit {
                        val times = mutableListOf<Long>()
                        repeat(5) {
                            coroutineContext.ensureActive()
                            probeCdnIp(hit.ip, sni, type, transport)?.let { times += it.ms }
                        }
                        synchronized(found) {
                            done2++
                            onProgress(2, done2, top.size, emptyList())
                        }
                        if (times.isEmpty()) null else hit.copy(
                            ms = times.sorted()[times.size / 2],
                            ok = times.size,
                            tries = 5
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
        var stable = retested.filter { it.ok >= 3 }
        if (stable.isEmpty()) stable = retested.filter { it.ok >= 1 }
        var ranked = stable.sortedByDescending { it.score }
        onProgress(2, top.size, top.size, ranked)

        // Stage 3: real download on the best 8 (Cloudflare only).
        val best = ranked.take(8)
        val measured = ranked.toMutableList()
        for ((index, hit) in best.withIndex()) {
            coroutineContext.ensureActive()
            if (hit.cdn == "Cloudflare") {
                val mbps = withIo { speedVia(hit.ip) }
                if (mbps != null) {
                    val at = measured.indexOfFirst { it.ip == hit.ip }
                    if (at >= 0) measured[at] = measured[at].copy(mbps = mbps)
                }
            }
            ranked = measured.sortedByDescending { it.score }
            onProgress(3, index + 1, best.size, ranked)
        }
        return ranked
    }

    // ── Export (Raw / AES) and add-to-list ───────────────────────────────

    /**
     * The fronted copy of [profile] as a share URI ("Raw" export), or
     * null when the type has no URI form. The no-SNI sentinel is
     * stripped: a share URI cannot express it, so an imported copy
     * falls back to the config's own SNI (UI notes this).
     */
    fun exportUri(profile: ProfileItem, options: CdnOptions = currentOptions()): String? {
        if (MmkvManager.isShareLockedProfile(profile)) return null
        val fronted = applyToProfile(profile, options).copy()
        if (fronted.sni == NO_SNI_SENTINEL) fronted.sni = null
        val body = when (fronted.configType) {
            EConfigType.VMESS -> VmessFmt.toUri(fronted)
            EConfigType.VLESS -> VlessFmt.toUri(fronted)
            EConfigType.TROJAN -> TrojanFmt.toUri(fronted)
            else -> return null
        }
        return fronted.configType.protocolScheme + body
    }

    /**
     * Adds the fronted copy of [profile] to the server list as
     * "<remarks> (CDN)", updating that entry when it already exists
     * instead of piling up duplicates. Returns its GUID.
     */
    fun addFrontedToList(
        profile: ProfileItem,
        options: CdnOptions = currentOptions()
    ): String {
        if (MmkvManager.isShareLockedProfile(profile)) return ""
        val fronted = applyToProfile(profile, options).copy()
        // A stored profile must never carry the no-SNI sentinel: it
        // would survive into edits/exports as a blank-looking SNI.
        if (fronted.sni == NO_SNI_SENTINEL) fronted.sni = null
        val baseName = profile.remarks.trim().ifEmpty { "CDN" } + " (CDN)"
        fronted.subscriptionId = ""
        fronted.addedTime = System.currentTimeMillis()
        // Match by name AND connection identity: matching the name
        // alone overwrote a different config that happened to be
        // called "<remarks> (CDN)" (another server, or the user's
        // own entry). A name taken by a different identity gets a
        // numbered name instead of destroying that entry.
        fun sameIdentity(other: ProfileItem): Boolean =
            other.configType == fronted.configType &&
                other.password == fronted.password &&
                other.username == fronted.username &&
                other.path == fronted.path &&
                other.serviceName == fronted.serviceName
        val all = MmkvManager.decodeAllServerList()
            .mapNotNull { guid ->
                MmkvManager.decodeServerConfig(guid)?.let { guid to it }
            }
        var name = baseName
        var suffix = 2
        while (true) {
            val clash = all.firstOrNull { it.second.remarks == name }
            when {
                clash == null -> {
                    fronted.remarks = name
                    return MmkvManager.encodeServerConfig("", fronted)
                }
                sameIdentity(clash.second) -> {
                    fronted.remarks = name
                    return MmkvManager.encodeServerConfig(clash.first, fronted)
                }
                else -> name = "$baseName (${suffix++})"
            }
        }
    }

    // SilcoNG AES export format (not MahsaNG-compatible; MahsaNG's
    // config-encryption format is closed). AES-256-GCM, key from the
    // user's password via PBKDF2-HMAC-SHA256 (120k iterations):
    //   silcong-aes://v1.<b64url salt>.<b64url iv>.<b64url ciphertext>
    const val AES_PREFIX = "silcong-aes://v1."
    private const val AES_ITERATIONS = 120_000

    private fun aesKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, AES_ITERATIONS, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }

    // Own base64url codec: java.util.Base64 needs API 26, minSdk is
    // 24, and android.util.Base64 cannot run in JVM unit tests.
    private const val B64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private fun b64Url(bytes: ByteArray): String {
        val out = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            out.append(B64_ALPHABET[b0 shr 2])
            out.append(B64_ALPHABET[((b0 and 3) shl 4) or (b1 shr 4)])
            if (i + 1 < bytes.size) {
                out.append(B64_ALPHABET[((b1 and 15) shl 2) or (b2 shr 6)])
            }
            if (i + 2 < bytes.size) out.append(B64_ALPHABET[b2 and 63])
            i += 3
        }
        return out.toString()
    }

    private fun b64UrlDecode(text: String): ByteArray {
        val values = text.map { c ->
            val v = B64_ALPHABET.indexOf(c)
            require(v >= 0) { "bad base64url" }
            v
        }
        val out = mutableListOf<Byte>()
        var i = 0
        while (i < values.size) {
            val remaining = values.size - i
            require(remaining != 1) { "bad base64url length" }
            val v0 = values[i]
            val v1 = values[i + 1]
            out += ((v0 shl 2) or (v1 shr 4)).toByte()
            if (remaining > 2) {
                val v2 = values[i + 2]
                out += (((v1 and 15) shl 4) or (v2 shr 2)).toByte()
                if (remaining > 3) {
                    out += (((v2 and 3) shl 6) or values[i + 3]).toByte()
                }
            }
            i += 4
        }
        return out.toByteArray()
    }

    /** Encrypts [plain] (a Raw export URI) under [password]. */
    fun aesEncrypt(plain: String, password: String): String {
        require(password.isNotEmpty()) { "password required" }
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE, aesKey(password, salt), GCMParameterSpec(128, iv)
        )
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return AES_PREFIX + b64Url(salt) + "." + b64Url(iv) + "." + b64Url(ct)
    }

    /** Decrypts an [aesEncrypt] payload; null on wrong password/format. */
    fun aesDecrypt(payload: String, password: String): String? {
        val text = payload.trim()
        if (!text.startsWith(AES_PREFIX) || password.isEmpty()) return null
        val parts = text.removePrefix(AES_PREFIX).split('.')
        if (parts.size != 3) return null
        return runCatching {
            val salt = b64UrlDecode(parts[0])
            val iv = b64UrlDecode(parts[1])
            val ct = b64UrlDecode(parts[2])
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, aesKey(password, salt), GCMParameterSpec(128, iv)
            )
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    private suspend fun <T> withIo(block: () -> T): T =
        kotlinx.coroutines.withContext(Dispatchers.IO) { block() }
}
