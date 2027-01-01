package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Persisted Psiphon / WARP lane settings (MMKV) and their wiring into the
 * Psiphon tunnel-core config JSON, the WARP WireGuard profile and the
 * proxy-chain profiles. Every value here is consumed on connect; nothing
 * is decorative. Where an engine cannot do something (Psiphon after a
 * config, WARP MASQUE credentials) the UI says so instead of faking it.
 */
object SilcoLaneSettings {

    enum class ChainMode { ONLY, BEFORE, AFTER }

    // ── Psiphon keys ─────────────────────────────────────────────────────
    private const val K_PSI_WILD = "silco_psi_wild"
    private const val K_PSI_REGION = "silco_psi_region"
    private const val K_PSI_TRANSPORT = "silco_psi_transport"
    private const val K_PSI_CUSTOM_PROTOCOLS = "silco_psi_custom_protocols"
    private const val K_PSI_INPROXY = "silco_psi_inproxy"
    private const val K_PSI_INPROXY_IDS = "silco_psi_inproxy_personal_ids"
    private const val K_PSI_SHARE = "silco_psi_share_inproxy"
    private const val K_PSI_SHARE_MAX = "silco_psi_share_max_clients"
    private const val K_PSI_SHARE_UP = "silco_psi_share_up_kbps"
    private const val K_PSI_SHARE_DOWN = "silco_psi_share_down_kbps"
    private const val K_PSI_SHARE_IDS = "silco_psi_share_personal_ids"
    private const val K_PSI_FRAGMENT = "silco_psi_fragment"
    private const val K_PSI_FRAG_MIN_WRITE = "silco_psi_frag_min_write"
    private const val K_PSI_FRAG_MAX_WRITE = "silco_psi_frag_max_write"
    private const val K_PSI_FRAG_MIN_DELAY = "silco_psi_frag_min_delay_ms"
    private const val K_PSI_FRAG_MAX_DELAY = "silco_psi_frag_max_delay_ms"
    private const val K_PSI_CHAIN = "silco_psi_chain"
    private const val K_PSI_SOCKS_PORT = "silco_psi_socks_port"
    private const val K_PSI_HTTP_PORT = "silco_psi_http_port"
    private const val K_PSI_TIMEOUT = "silco_psi_timeout_sec"
    private const val K_PSI_POOL = "silco_psi_tunnel_pool"
    private const val K_PSI_WORKERS = "silco_psi_workers"
    private const val K_PSI_UPSTREAM = "silco_psi_upstream_proxy"
    private const val K_PSI_CHAIN_TARGET = "silco_psi_chain_target"
    private const val K_PSI_PROTOCOL_MODE = "silco_psi_protocol_mode"
    private const val K_PSI_CDN_TRANSPORT = "silco_psi_cdn_transport"
    private const val K_PSI_LAN = "silco_psi_lan_sharing"
    private const val K_PSI_MODE = "silco_psi_mode"
    private const val K_PSI_CDN_CARRIERS = "silco_psi_cdn_carriers"

    // ── WARP keys ────────────────────────────────────────────────────────
    private const val K_WARP_CHAIN = "silco_warp_chain"
    private const val K_WARP_ENDPOINT = "silco_warp_endpoint"
    private const val K_WARP_ENDPOINT_CUSTOM = "silco_warp_endpoint_custom"
    private const val K_WARP_PORT = "silco_warp_port"
    private const val K_WARP_MTU = "silco_warp_mtu"
    private const val K_WARP_DNS = "silco_warp_dns"
    private const val K_WARP_NOISE = "silco_warp_noise"
    private const val K_WARP_NOISE_RAND = "silco_warp_noise_rand"
    private const val K_WARP_NOISE_DELAY = "silco_warp_noise_delay"
    private const val K_WARP_NOISE_COUNT = "silco_warp_noise_count"
    private const val K_WARP_LICENSE = "silco_warp_license"
    private const val K_WARP_REG_ID = "silco_warp_reg_id"
    private const val K_WARP_REG_TOKEN = "silco_warp_reg_token"
    private const val K_WARP_REG_HOST = "silco_warp_registered_host"
    private const val K_WARP_ACCOUNT_TYPE = "silco_warp_account_type"
    private const val K_WARP_CHAIN_TARGET = "silco_warp_chain_target"
    private const val K_WARP_LAST_GOOD = "silco_warp_last_good"
    private const val K_WARP_TRANSPORT = "silco_warp_transport"
    private const val K_WARP_MASQUE_MODE = "silco_warp_masque_mode"
    private const val K_WARP_MASQUE_HOST = "silco_warp_masque_custom_host"
    private const val K_WARP_MASQUE_PORT = "silco_warp_masque_port"
    private const val K_WARP_MASQUE_SNI = "silco_warp_masque_sni"
    private const val K_WARP_TLS_PROFILE = "silco_warp_tls_profile"
    private const val K_WARP_KEEPALIVE = "silco_warp_keepalive"
    private const val K_WARP_ALLOWED_IPS = "silco_warp_allowed_ips"
    private const val K_WARP_IP_MODE = "silco_warp_ip_mode"
    private const val K_WARP_FRAG = "silco_warp_fragment"
    private const val K_WARP_FRAG_PACKETS = "silco_warp_frag_packets"
    private const val K_WARP_FRAG_LENGTH = "silco_warp_frag_length"
    private const val K_WARP_FRAG_INTERVAL = "silco_warp_frag_interval"
    private const val K_WARP_FRAG_BATCH = "silco_warp_frag_batch"
    private const val K_AETHER_PROTOCOL = "silco_aether_protocol"
    private const val K_AETHER_SCAN = "silco_aether_scan"
    private const val K_AETHER_IP = "silco_aether_ip"
    private const val K_AETHER_TRANSPORT = "silco_aether_transport"
    private const val K_AETHER_NOIZE = "silco_aether_noize"
    private const val K_AETHER_ECH = "silco_aether_ech"
    private const val K_AETHER_PEER = "silco_aether_peer"
    private const val K_AETHER_EXIT_LOC = "silco_aether_exit_loc"
    private const val K_AETHER_NAT64 = "silco_aether_nat64"
    private const val K_AETHER_LAST_GATEWAY = "silco_aether_last_gateway"
    private const val K_WARP_MUX = "silco_warp_mux"
    private const val K_WARP_REMARK = "silco_warp_remark"

    const val WARP_ENDPOINT_AUTO = "auto"
    const val WARP_ENDPOINT_CUSTOM = "custom"

    /** Known WARP WireGuard endpoints (MahsaNG / wgcf style). */
    val WARP_ENDPOINTS = listOf(
        WARP_ENDPOINT_AUTO,
        "engage.cloudflareclient.com",
        "162.159.192.1", "162.159.193.1", "162.159.195.1",
        "162.159.197.1", "188.114.96.1", "188.114.97.1",
        "188.114.98.1", "188.114.99.1",
        WARP_ENDPOINT_CUSTOM
    )

    /** Ports Cloudflare publishes for the WARP WireGuard endpoint. */
    val WARP_PORTS = listOf(2408, 500, 1701, 4500, 4443, 8443, 8095)
    val WARP_MASQUE_PORTS = listOf(443, 8443, 8095, 4443, 500, 1701, 4500)
    val WARP_TLS_PROFILES = listOf("auto", "chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized")

    enum class WarpTransport { AUTO, WIREGUARD, MASQUE }
    enum class WarpMasqueMode { AUTO, H2, H3 }
    enum class WarpIpMode { IPV4, IPV4_IPV6 }

    // ── Psiphon transports ───────────────────────────────────────────────

    enum class PsiTransport(val protocols: List<String>?) {
        // Current proven default: direct transports only (meek dies under TUN).
        AUTO_DIRECT(listOf("SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH", "FRONTED-MEEK-OSSH")),
        // No LimitTunnelProtocols: engine + tactics choose, incl. inproxy.
        AUTO_ALL(null),
        DIRECT(listOf("SSH", "OSSH", "TLS-OSSH")),
        QUIC(listOf("QUIC-OSSH", "FRONTED-MEEK-QUIC-OSSH")),
        MEEK_FRONTED(listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH")),
        MEEK_UNFRONTED(listOf("UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH", "UNFRONTED-MEEK-SESSION-TICKET-OSSH")),
        SHADOWSOCKS(listOf("SHADOWSOCKS-OSSH")),
        CONJURE(listOf("CONJURE-OSSH", "TAPDANCE-OSSH")),
        CUSTOM(null)
    }

    /**
     * MahsaNG-style top-level Psiphon protocol selector. AUTO keeps the
     * detailed transport preset + inproxy toggle below (and the full
     * Wild sweep); the other three pin one family and override the
     * preset, in Wild Mode too (the sweep then escalates inside that
     * family instead of silently leaving it).
     */
    enum class PsiProtocolMode {
        AUTO, NORMAL, CONDUIT, CDN_FRONTING
    }

    /** How Psiphon carries traffic: whole-device VPN, local proxy
     *  only, or Psiphon in front of the selected config (combo). */
    enum class PsiMode { VPN, PROXY, CHAIN }

    /** CDN-fronting (fronted-meek) carrier, MahsaNG's TLS/HTTP/QUIC. */
    enum class PsiCdnTransport(val protocols: List<String>) {
        ALL(listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH")),
        TLS(listOf("FRONTED-MEEK-OSSH")),
        HTTP(listOf("FRONTED-MEEK-HTTP-OSSH")),
        QUIC(listOf("FRONTED-MEEK-QUIC-OSSH"))
    }

    /** Fronted-meek protocols for a MahsaNG-style multi-select carrier set. */
    fun psiCarrierProtocols(carriers: Set<PsiCdnTransport>): List<String> {
        val picked = carriers.filter { it != PsiCdnTransport.ALL }
        if (picked.isEmpty() || PsiCdnTransport.ALL in carriers) {
            return PsiCdnTransport.ALL.protocols
        }
        return picked.flatMap { it.protocols }.distinct()
    }

    /** Direct ("normal") family: no meek, no inproxy. */
    val NORMAL_PROTOCOLS = listOf(
        "SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH"
    )

    /**
     * Protocols a pinned [mode] allows, or null for AUTO (preset and
     * inproxy toggle decide). CDN_FRONTING follows [cdnTransport];
     * its fronting domains are Psiphon's own from the server list —
     * tunnel-core has no custom front-domain setting to wire.
     */
    fun psiModeProtocols(
        mode: PsiProtocolMode,
        cdnTransport: PsiCdnTransport = PsiCdnTransport.ALL
    ): List<String>? = when (mode) {
        PsiProtocolMode.AUTO -> null
        PsiProtocolMode.NORMAL -> NORMAL_PROTOCOLS
        PsiProtocolMode.CONDUIT -> INPROXY_PROTOCOLS
        PsiProtocolMode.CDN_FRONTING -> cdnTransport.protocols
    }

    fun psiModeProtocols(
        mode: PsiProtocolMode,
        carriers: Set<PsiCdnTransport>
    ): List<String>? = when (mode) {
        PsiProtocolMode.AUTO -> null
        PsiProtocolMode.NORMAL -> NORMAL_PROTOCOLS
        PsiProtocolMode.CONDUIT -> INPROXY_PROTOCOLS
        PsiProtocolMode.CDN_FRONTING -> psiCarrierProtocols(carriers)
    }

    val KNOWN_PROTOCOLS = listOf(
        "SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH",
        "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH",
        "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
        "UNFRONTED-MEEK-SESSION-TICKET-OSSH", "CONJURE-OSSH", "TAPDANCE-OSSH",
        "INPROXY-WEBRTC-SSH", "INPROXY-WEBRTC-OSSH",
        "INPROXY-WEBRTC-QUIC-OSSH", "INPROXY-WEBRTC-FRONTED-MEEK-OSSH"
    )

    /** Psiphon egress regions (code to English name); live list merges in UI. */
    val REGIONS: List<Pair<String, String>> = listOf(
        "US" to "United States", "CA" to "Canada", "GB" to "United Kingdom",
        "DE" to "Germany", "FR" to "France", "NL" to "Netherlands",
        "SE" to "Sweden", "NO" to "Norway", "DK" to "Denmark",
        "FI" to "Finland", "CH" to "Switzerland", "AT" to "Austria",
        "BE" to "Belgium", "IE" to "Ireland", "IT" to "Italy",
        "ES" to "Spain", "PT" to "Portugal", "PL" to "Poland",
        "CZ" to "Czechia", "SK" to "Slovakia", "HU" to "Hungary",
        "RO" to "Romania", "BG" to "Bulgaria", "EE" to "Estonia",
        "LV" to "Latvia", "JP" to "Japan", "SG" to "Singapore",
        "HK" to "Hong Kong", "AU" to "Australia", "NZ" to "New Zealand",
        "BR" to "Brazil", "MX" to "Mexico", "IN" to "India",
        "KR" to "South Korea", "TW" to "Taiwan", "ZA" to "South Africa"
    )

    fun flagEmoji(code: String): String =
        if (code.length == 2) code.uppercase().map { c ->
            String(Character.toChars(0x1F1E6 + (c - 'A')))
        }.joinToString("") else ""

    fun regionName(code: String): String =
        REGIONS.firstOrNull { it.first == code }?.second ?: code

    // ── Typed accessors (MMKV) ───────────────────────────────────────────

    // MMKV is not initialized in plain unit tests (and must never crash a
    // settings read): fall back to the declared default instead of
    // throwing IllegalStateException out of pure logic such as the Wild
    // sweep builder, whose default arguments read these accessors.
    private fun str(key: String, def: String = ""): String =
        runCatching { MmkvManager.decodeSettingsString(key, def) }.getOrNull() ?: def
    private fun int(key: String, def: Int): Int =
        runCatching { MmkvManager.decodeSettingsInt(key, def) }.getOrDefault(def)
    private fun bool(key: String, def: Boolean = false): Boolean =
        runCatching { MmkvManager.decodeSettingsBool(key, def) }.getOrDefault(def)

    /** Wild Mode: cycle every transport family with inproxy and fragment
     *  variants until real traffic is proven, instead of one attempt with
     *  the settings below. On by default, like V2rayAG. */
    fun psiWild(): Boolean = bool(K_PSI_WILD, true)
    fun setPsiWild(v: Boolean) = MmkvManager.encodeSettings(K_PSI_WILD, v)
    fun psiRegion(): String = str(K_PSI_REGION)
    fun setPsiRegion(v: String) = MmkvManager.encodeSettings(K_PSI_REGION, v)
    fun psiTransport(): PsiTransport = runCatching {
        PsiTransport.valueOf(str(K_PSI_TRANSPORT, PsiTransport.AUTO_DIRECT.name))
    }.getOrDefault(PsiTransport.AUTO_DIRECT)
    fun setPsiTransport(v: PsiTransport) = MmkvManager.encodeSettings(K_PSI_TRANSPORT, v.name)
    fun psiCustomProtocols(): String = str(K_PSI_CUSTOM_PROTOCOLS)
    fun setPsiCustomProtocols(v: String) = MmkvManager.encodeSettings(K_PSI_CUSTOM_PROTOCOLS, v)
    fun psiInproxy(): Boolean = bool(K_PSI_INPROXY)
    fun setPsiInproxy(v: Boolean) = MmkvManager.encodeSettings(K_PSI_INPROXY, v)
    fun psiInproxyIds(): String = str(K_PSI_INPROXY_IDS)
    fun setPsiInproxyIds(v: String) = MmkvManager.encodeSettings(K_PSI_INPROXY_IDS, v)
    fun psiShare(): Boolean = bool(K_PSI_SHARE)
    fun setPsiShare(v: Boolean) = MmkvManager.encodeSettings(K_PSI_SHARE, v)
    fun psiShareMaxClients(): Int = int(K_PSI_SHARE_MAX, 0)
    fun setPsiShareMaxClients(v: Int) = MmkvManager.encodeSettings(K_PSI_SHARE_MAX, v.coerceIn(0, 1000))
    fun psiShareUpKbps(): Int = int(K_PSI_SHARE_UP, 0)
    fun setPsiShareUpKbps(v: Int) = MmkvManager.encodeSettings(K_PSI_SHARE_UP, v.coerceIn(0, 1_000_000))
    fun psiShareDownKbps(): Int = int(K_PSI_SHARE_DOWN, 0)
    fun setPsiShareDownKbps(v: Int) = MmkvManager.encodeSettings(K_PSI_SHARE_DOWN, v.coerceIn(0, 1_000_000))
    fun psiShareIds(): String = str(K_PSI_SHARE_IDS)
    fun setPsiShareIds(v: String) = MmkvManager.encodeSettings(K_PSI_SHARE_IDS, v)
    fun psiFragment(): Boolean = bool(K_PSI_FRAGMENT)
    fun setPsiFragment(v: Boolean) = MmkvManager.encodeSettings(K_PSI_FRAGMENT, v)
    fun psiFragMinWrite(): Int = int(K_PSI_FRAG_MIN_WRITE, 1)
    fun setPsiFragMinWrite(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MIN_WRITE, v.coerceIn(1, 65535))
    fun psiFragMaxWrite(): Int = int(K_PSI_FRAG_MAX_WRITE, 100)
    fun setPsiFragMaxWrite(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MAX_WRITE, v.coerceIn(1, 65535))
    fun psiFragMinDelayMs(): Int = int(K_PSI_FRAG_MIN_DELAY, 0)
    fun setPsiFragMinDelayMs(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MIN_DELAY, v.coerceIn(0, 1000))
    fun psiFragMaxDelayMs(): Int = int(K_PSI_FRAG_MAX_DELAY, 10)
    fun setPsiFragMaxDelayMs(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MAX_DELAY, v.coerceIn(0, 1000))
    fun psiChain(): ChainMode = chain(K_PSI_CHAIN)
    fun setPsiChain(v: ChainMode) {
        MmkvManager.encodeSettings(K_PSI_CHAIN, v.name)
        // Keep the mode chips in sync: chain BEFORE is CHAIN mode;
        // ONLY leaves CHAIN for VPN but never cancels PROXY.
        when {
            v == ChainMode.BEFORE ->
                MmkvManager.encodeSettings(K_PSI_MODE, PsiMode.CHAIN.name)
            psiMode() == PsiMode.CHAIN ->
                MmkvManager.encodeSettings(K_PSI_MODE, PsiMode.VPN.name)
        }
    }
    fun psiSocksPort(): Int = int(K_PSI_SOCKS_PORT, PsiphonManager.SOCKS_PORT).coerceIn(1, 65535)
    fun setPsiSocksPort(v: Int) = MmkvManager.encodeSettings(K_PSI_SOCKS_PORT, v.coerceIn(1, 65535))
    fun psiHttpPort(): Int = int(K_PSI_HTTP_PORT, PsiphonManager.HTTP_PORT).coerceIn(1, 65535)
    fun setPsiHttpPort(v: Int) = MmkvManager.encodeSettings(K_PSI_HTTP_PORT, v.coerceIn(1, 65535))
    fun psiTimeoutSec(): Int = int(K_PSI_TIMEOUT, 60).coerceIn(10, 600)
    fun setPsiTimeoutSec(v: Int) = MmkvManager.encodeSettings(K_PSI_TIMEOUT, v.coerceIn(10, 600))
    fun psiTunnelPool(): Int = int(K_PSI_POOL, 1).coerceIn(1, 10)
    fun setPsiTunnelPool(v: Int) = MmkvManager.encodeSettings(K_PSI_POOL, v.coerceIn(1, 10))
    fun psiWorkers(): Int = int(K_PSI_WORKERS, 60).coerceIn(1, 200)
    fun setPsiWorkers(v: Int) = MmkvManager.encodeSettings(K_PSI_WORKERS, v.coerceIn(1, 200))
    fun psiUpstream(): String = str(K_PSI_UPSTREAM)
    fun setPsiUpstream(v: String) = MmkvManager.encodeSettings(K_PSI_UPSTREAM, v)
    fun psiProtocolMode(): PsiProtocolMode = runCatching {
        PsiProtocolMode.valueOf(str(K_PSI_PROTOCOL_MODE, PsiProtocolMode.AUTO.name))
    }.getOrDefault(PsiProtocolMode.AUTO)
    fun setPsiProtocolMode(v: PsiProtocolMode) =
        MmkvManager.encodeSettings(K_PSI_PROTOCOL_MODE, v.name)
    fun psiCdnTransport(): PsiCdnTransport = runCatching {
        PsiCdnTransport.valueOf(str(K_PSI_CDN_TRANSPORT, PsiCdnTransport.ALL.name))
    }.getOrDefault(PsiCdnTransport.ALL)
    fun setPsiCdnTransport(v: PsiCdnTransport) =
        MmkvManager.encodeSettings(K_PSI_CDN_TRANSPORT, v.name)
    /** LAN sharing: Psiphon's local SOCKS/HTTP proxies bind 0.0.0.0
     *  (tunnel-core ListenInterface "any") instead of loopback only.
     *  No authentication exists on those proxies; UI warns. */
    fun psiLanSharing(): Boolean = bool(K_PSI_LAN)
    fun setPsiLanSharing(v: Boolean) = MmkvManager.encodeSettings(K_PSI_LAN, v)

    fun psiMode(): PsiMode = runCatching {
        PsiMode.valueOf(str(K_PSI_MODE))
    }.getOrElse {
        // Migration: a stored combo chain becomes CHAIN, else VPN.
        if (psiChain() == ChainMode.BEFORE) PsiMode.CHAIN else PsiMode.VPN
    }
    fun setPsiMode(v: PsiMode) {
        MmkvManager.encodeSettings(K_PSI_MODE, v.name)
        setPsiChain(if (v == PsiMode.CHAIN) ChainMode.BEFORE else ChainMode.ONLY)
    }

    /** MahsaNG CDN protocol chips: any of TLS/HTTP/QUIC, never empty. */
    fun psiCdnCarriers(): Set<PsiCdnTransport> {
        val stored = str(K_PSI_CDN_CARRIERS)
        if (stored.isBlank()) {
            // Migration from the single-carrier picker.
            return when (val single = psiCdnTransport()) {
                PsiCdnTransport.ALL -> setOf(
                    PsiCdnTransport.TLS, PsiCdnTransport.HTTP, PsiCdnTransport.QUIC
                )
                else -> setOf(single)
            }
        }
        val parsed = stored.split(",").mapNotNull {
            runCatching { PsiCdnTransport.valueOf(it.trim()) }.getOrNull()
        }.filter { it != PsiCdnTransport.ALL }.toSet()
        return parsed.ifEmpty {
            setOf(PsiCdnTransport.TLS, PsiCdnTransport.HTTP, PsiCdnTransport.QUIC)
        }
    }
    fun setPsiCdnCarriers(v: Set<PsiCdnTransport>) {
        val picked = v.filter { it != PsiCdnTransport.ALL }.toSet()
            .ifEmpty { setOf(PsiCdnTransport.TLS) }
        MmkvManager.encodeSettings(
            K_PSI_CDN_CARRIERS, picked.joinToString(",") { it.name }
        )
    }

    /** Psiphon core has no DNS setting; the lane DNS is the app remote DNS
     *  the core uses for tunneled traffic (same store as main Settings). */
    fun psiDns(): String = str(AppConfig.PREF_REMOTE_DNS, AppConfig.DNS_PROXY)
    fun setPsiDns(v: String) = MmkvManager.encodeSettings(AppConfig.PREF_REMOTE_DNS, v)

    fun warpChain(): ChainMode = chain(K_WARP_CHAIN)
    fun setWarpChain(v: ChainMode) = MmkvManager.encodeSettings(K_WARP_CHAIN, v.name)
    fun warpEndpoint(): String = str(K_WARP_ENDPOINT, WARP_ENDPOINT_AUTO)
    fun setWarpEndpoint(v: String) = MmkvManager.encodeSettings(K_WARP_ENDPOINT, v)
    fun warpEndpointCustom(): String = str(K_WARP_ENDPOINT_CUSTOM)
    fun setWarpEndpointCustom(v: String) = MmkvManager.encodeSettings(K_WARP_ENDPOINT_CUSTOM, v)
    fun warpPort(): Int = int(K_WARP_PORT, 2408).coerceIn(1, 65535)
    fun setWarpPort(v: Int) = MmkvManager.encodeSettings(K_WARP_PORT, v.coerceIn(1, 65535))
    fun warpMtu(): Int = int(K_WARP_MTU, 1280).coerceIn(576, 1280)
    fun setWarpMtu(v: Int) = MmkvManager.encodeSettings(K_WARP_MTU, v.coerceIn(576, 1280))
    fun warpDns(): String = str(K_WARP_DNS, "1.1.1.1,1.0.0.1")
    fun setWarpDns(v: String) = MmkvManager.encodeSettings(K_WARP_DNS, v)
    fun warpNoise(): Boolean = bool(K_WARP_NOISE)
    fun setWarpNoise(v: Boolean) = MmkvManager.encodeSettings(K_WARP_NOISE, v)
    fun warpNoiseRand(): String = str(K_WARP_NOISE_RAND, "10-20")
    fun setWarpNoiseRand(v: String) = MmkvManager.encodeSettings(K_WARP_NOISE_RAND, v)
    fun warpNoiseDelay(): String = str(K_WARP_NOISE_DELAY, "10-16")
    fun setWarpNoiseDelay(v: String) = MmkvManager.encodeSettings(K_WARP_NOISE_DELAY, v)
    fun warpNoiseCount(): Int = int(K_WARP_NOISE_COUNT, 5).coerceIn(1, 50)
    fun setWarpNoiseCount(v: Int) = MmkvManager.encodeSettings(K_WARP_NOISE_COUNT, v.coerceIn(1, 50))
    fun warpLicense(): String = str(K_WARP_LICENSE)
    fun setWarpLicense(v: String) = MmkvManager.encodeSettings(K_WARP_LICENSE, v)
    fun warpAccountType(): String = str(K_WARP_ACCOUNT_TYPE)
    /** Last endpoint/port/MTU/DNS that proved real WARP traffic
     *  ("host|port|mtu|dns"); tried early on the next connect. */
    fun warpLastGood(): String = str(K_WARP_LAST_GOOD)
    fun setWarpLastGood(v: String) = MmkvManager.encodeSettings(K_WARP_LAST_GOOD, v)
    fun warpTransport(): WarpTransport = runCatching {
        WarpTransport.valueOf(str(K_WARP_TRANSPORT, WarpTransport.AUTO.name))
    }.getOrDefault(WarpTransport.AUTO)
    fun setWarpTransport(v: WarpTransport) {
        MmkvManager.encodeSettings(K_WARP_TRANSPORT, v.name)
        // Same choice in Aether terms, so the picker is live on the
        // main engine too, not only the Xray fallback.
        MmkvManager.encodeSettings(
            K_AETHER_PROTOCOL,
            when (v) {
                WarpTransport.AUTO -> "auto"
                WarpTransport.WIREGUARD -> "wg"
                WarpTransport.MASQUE -> "masque"
            }
        )
    }
    fun warpMasqueMode(): WarpMasqueMode = runCatching {
        WarpMasqueMode.valueOf(str(K_WARP_MASQUE_MODE, WarpMasqueMode.AUTO.name))
    }.getOrDefault(WarpMasqueMode.AUTO)
    fun setWarpMasqueMode(v: WarpMasqueMode) {
        MmkvManager.encodeSettings(K_WARP_MASQUE_MODE, v.name)
        if (v != WarpMasqueMode.AUTO) {
            MmkvManager.encodeSettings(
                K_AETHER_TRANSPORT, if (v == WarpMasqueMode.H3) "h3" else "h2"
            )
        }
    }
    fun warpMasqueHost(): String = str(K_WARP_MASQUE_HOST)
    fun setWarpMasqueHost(v: String) = MmkvManager.encodeSettings(K_WARP_MASQUE_HOST, v.trim())
    fun warpMasquePort(): Int = int(K_WARP_MASQUE_PORT, 443).coerceIn(1, 65535)
    fun setWarpMasquePort(v: Int) = MmkvManager.encodeSettings(K_WARP_MASQUE_PORT, v.coerceIn(1, 65535))
    fun warpMasqueSni(): String = str(K_WARP_MASQUE_SNI, "consumer-masque.cloudflareclient.com")
    fun setWarpMasqueSni(v: String) = MmkvManager.encodeSettings(K_WARP_MASQUE_SNI, v.trim())
    fun warpTlsProfile(): String = str(K_WARP_TLS_PROFILE, "chrome")
    fun setWarpTlsProfile(v: String) = MmkvManager.encodeSettings(K_WARP_TLS_PROFILE, v)
    fun warpKeepAlive(): Int = int(K_WARP_KEEPALIVE, 5).coerceIn(0, 3600)
    fun setWarpKeepAlive(v: Int) = MmkvManager.encodeSettings(K_WARP_KEEPALIVE, v.coerceIn(0, 3600))
    fun warpAllowedIps(): String = str(K_WARP_ALLOWED_IPS, "0.0.0.0/0")
    fun setWarpAllowedIps(v: String) = MmkvManager.encodeSettings(K_WARP_ALLOWED_IPS, v.trim())
    fun warpIpMode(): WarpIpMode = runCatching {
        WarpIpMode.valueOf(str(K_WARP_IP_MODE, WarpIpMode.IPV4.name))
    }.getOrDefault(WarpIpMode.IPV4)
    fun setWarpIpMode(v: WarpIpMode) {
        MmkvManager.encodeSettings(K_WARP_IP_MODE, v.name)
        MmkvManager.encodeSettings(
            K_AETHER_IP, if (v == WarpIpMode.IPV4_IPV6) "both" else "v4"
        )
    }
    fun warpFragment(): Boolean = bool(K_WARP_FRAG, true)
    fun setWarpFragment(v: Boolean) = MmkvManager.encodeSettings(K_WARP_FRAG, v)
    fun warpFragPackets(): String = str(K_WARP_FRAG_PACKETS, "tlshello")
    fun setWarpFragPackets(v: String) = MmkvManager.encodeSettings(K_WARP_FRAG_PACKETS, v.trim())
    fun warpFragLength(): String = str(K_WARP_FRAG_LENGTH, "10-20")
    fun setWarpFragLength(v: String) = MmkvManager.encodeSettings(K_WARP_FRAG_LENGTH, v.trim())
    fun warpFragInterval(): String = str(K_WARP_FRAG_INTERVAL, "10-20")
    fun setWarpFragInterval(v: String) = MmkvManager.encodeSettings(K_WARP_FRAG_INTERVAL, v.trim())
    fun warpFragBatch(): String = str(K_WARP_FRAG_BATCH, "3-6")
    fun setWarpFragBatch(v: String) = MmkvManager.encodeSettings(K_WARP_FRAG_BATCH, v.trim())
    fun warpMux(): Boolean = bool(K_WARP_MUX)
    fun setWarpMux(v: Boolean) = MmkvManager.encodeSettings(K_WARP_MUX, v)
    fun warpRemark(): String = str(K_WARP_REMARK, SilcoConnect.WARP_REMARKS)
    fun setWarpRemark(v: String) = MmkvManager.encodeSettings(K_WARP_REMARK, v.trim())
    /** LAN sharing of the local SOCKS/HTTP proxy (core inbound listen). */
    fun warpLanSharing(): Boolean = bool(AppConfig.PREF_PROXY_SHARING)
    fun setWarpLanSharing(v: Boolean) =
        MmkvManager.encodeSettings(AppConfig.PREF_PROXY_SHARING, v)
    /** Masked registration id for display; never the token. */
    fun warpRegIdMasked(): String {
        val id = str(K_WARP_REG_ID)
        return if (id.length <= 8) id else id.take(4) + "…" + id.takeLast(4)
    }
    fun warpProfile(): ProfileItem? = MmkvManager.decodeAllServerList()
        .firstNotNullOfOrNull { g ->
            MmkvManager.decodeServerConfig(g)?.takeIf { it.remarks == SilcoConnect.WARP_REMARKS }
        }
    fun warpReservedMasked(): String {
        val r = warpProfile()?.reserved.orEmpty()
        return if (r.isBlank()) "" else r.split(",").joinToString(",") { "••" }
    }
    fun warpRegistered(): Boolean = str(K_WARP_REG_ID).isNotBlank() ||
        MmkvManager.decodeAllServerList().any {
            val p = MmkvManager.decodeServerConfig(it)
            p?.remarks == SilcoConnect.WARP_REMARKS && !p.secretKey.isNullOrBlank()
        }

    // ── Aether WARP core settings ─────────────────────────────────────
    // Aether is the main WARP engine; the older WireGuard/MASQUE
    // settings above map onto it where an equivalent exists (IP mode,
    // DNS, keepalive, fragment, noise) and stay live for the Xray
    // fallback on devices without an Aether binary (32-bit x86).

    fun aetherProtocol(): String =
        str(K_AETHER_PROTOCOL, "auto").takeIf { it in AetherCore.PROTOCOLS } ?: "auto"
    fun setAetherProtocol(v: String) {
        MmkvManager.encodeSettings(K_AETHER_PROTOCOL, v)
        MmkvManager.encodeSettings(
            K_WARP_TRANSPORT,
            when (v) {
                "wg" -> WarpTransport.WIREGUARD.name
                "masque" -> WarpTransport.MASQUE.name
                else -> WarpTransport.AUTO.name
            }
        )
    }
    fun aetherScan(): String =
        str(K_AETHER_SCAN, "balanced").takeIf { it in AetherCore.SCAN_MODES } ?: "balanced"
    fun setAetherScan(v: String) = MmkvManager.encodeSettings(K_AETHER_SCAN, v)
    fun aetherIp(): String = str(K_AETHER_IP).takeIf { it in AetherCore.IP_MODES }
        ?: if (warpIpMode() == WarpIpMode.IPV4_IPV6) "both" else "v4"
    fun setAetherIp(v: String) {
        MmkvManager.encodeSettings(K_AETHER_IP, v)
        MmkvManager.encodeSettings(
            K_WARP_IP_MODE,
            if (v == "v4") WarpIpMode.IPV4.name else WarpIpMode.IPV4_IPV6.name
        )
    }
    fun aetherTransport(): String =
        str(K_AETHER_TRANSPORT, "h2").takeIf { it in AetherCore.TRANSPORTS } ?: "h2"
    fun setAetherTransport(v: String) {
        MmkvManager.encodeSettings(K_AETHER_TRANSPORT, v)
        MmkvManager.encodeSettings(
            K_WARP_MASQUE_MODE,
            if (v == "h3") WarpMasqueMode.H3.name else WarpMasqueMode.H2.name
        )
    }
    fun aetherNoize(): String =
        str(K_AETHER_NOIZE).takeIf { it in AetherCore.NOIZE_MODES } ?: ""
    fun setAetherNoize(v: String) = MmkvManager.encodeSettings(K_AETHER_NOIZE, v)
    // Default OFF: 2026-12-26 phone evidence -- ECH-on provisioning
    // died fetching the ECH key over filtered UDP DNS, every mode,
    // before any tunnel. Fragment (default on) already splits the
    // hello; ECH stays available as an explicit opt-in. No migration:
    // untouched installs have no stored key and get the new default,
    // an explicit user choice is never overwritten.
    fun aetherEch(): Boolean = bool(K_AETHER_ECH, false)
    fun setAetherEch(v: Boolean) = MmkvManager.encodeSettings(K_AETHER_ECH, v)
    fun aetherPeer(): String = str(K_AETHER_PEER)
    fun setAetherPeer(v: String) = MmkvManager.encodeSettings(K_AETHER_PEER, v.trim())
    fun aetherExitLoc(): String = str(K_AETHER_EXIT_LOC)
    fun setAetherExitLoc(v: String) =
        MmkvManager.encodeSettings(K_AETHER_EXIT_LOC, v.trim().uppercase())
    fun aetherNat64(): String = str(K_AETHER_NAT64, "auto")
    fun setAetherNat64(v: String) = MmkvManager.encodeSettings(K_AETHER_NAT64, v.trim())

    /**
     * Aether gateways that carried proven traffic, newest first,
     * stored one per line as "protocol|transport|peer" (the old
     * single-gateway value is exactly one such line, so existing
     * installs migrate untouched). The next connect retries them
     * pinned and skips the scan; a manual peer setting still wins
     * (see [AetherCore.autoPlan]). One dead cached gateway used to
     * erase the only memory and force a full rescan: now only the
     * dead entry is forgotten and older winners still get their
     * short retry. Capped at four, refreshed on every proven
     * connect.
     */
    data class AetherGateway(val protocol: String, val transport: String, val peer: String)

    internal fun parseAetherGateways(raw: String): List<AetherGateway> =
        raw.lineSequence().mapNotNull { line ->
            val parts = line.trim().split("|")
            if (parts.size != 3) return@mapNotNull null
            val (protocol, transport, peer) = parts
            if (protocol !in AetherCore.PROTOCOLS || protocol == "auto") {
                return@mapNotNull null
            }
            if (transport !in AetherCore.TRANSPORTS) return@mapNotNull null
            val hops = peer.split(",").map { it.trim() }
            val want = if (protocol in setOf("gool-classic", "mim")) 2 else 1
            if (hops.size != want || hops.any { !AetherCore.validPeer(it) }) {
                return@mapNotNull null
            }
            AetherGateway(protocol, transport, peer.trim())
        }.distinctBy { it.protocol to it.peer }.take(4).toList()

    internal fun mergeAetherGateways(
        existing: List<AetherGateway>,
        winner: AetherGateway
    ): List<AetherGateway> =
        (listOf(winner) + existing.filterNot {
            it.protocol == winner.protocol && it.peer == winner.peer
        }).take(4)

    private fun storeAetherGateways(gateways: List<AetherGateway>) {
        if (gateways.isEmpty()) {
            MmkvManager.removeSettings(K_AETHER_LAST_GATEWAY)
        } else {
            MmkvManager.encodeSettings(
                K_AETHER_LAST_GATEWAY,
                gateways.joinToString("\n") {
                    "${it.protocol}|${it.transport}|${it.peer}"
                }
            )
        }
    }

    fun aetherLastGateways(): List<AetherGateway> =
        parseAetherGateways(str(K_AETHER_LAST_GATEWAY))

    fun aetherLastGateway(): AetherGateway? = aetherLastGateways().firstOrNull()

    fun setAetherLastGateway(protocol: String, transport: String, peer: String) {
        if (protocol == "auto" || peer.isBlank()) return
        val winner = AetherGateway(protocol, transport, peer.trim())
        if (parseAetherGateways(
                "${winner.protocol}|${winner.transport}|${winner.peer}"
            ).isEmpty()
        ) return
        storeAetherGateways(mergeAetherGateways(aetherLastGateways(), winner))
    }

    /** Forget one dead gateway only; older winners stay remembered. */
    fun forgetAetherGateway(protocol: String, peer: String) {
        storeAetherGateways(
            aetherLastGateways().filterNot {
                it.protocol == protocol && it.peer == peer.trim()
            }
        )
    }

    fun clearAetherLastGateway() = MmkvManager.removeSettings(K_AETHER_LAST_GATEWAY)

    /**
     * The Aether settings for a connect, with the existing WARP
     * settings mapped in: fragment switch, keepalive, DNS (IP
     * resolvers only; anything else stays with the Xray fallback),
     * the old noise switch as balanced noize when no explicit noize
     * mode is picked, and a custom endpoint as the manual peer when
     * it is a real ip:port and no peer is set.
     */
    fun aetherSettings(): AetherCore.Settings {
        val dns = warpDns().split(",").map { it.trim() }
            .filter { AetherCore.isIp(it) }.joinToString(",")
        // Peer precedence: manual Aether peer, then a scanned/picked
        // MASQUE clean host, then a picked/custom WireGuard endpoint
        // IP -- so the Endpoint section is live on Aether too. A
        // hostname endpoint cannot be an Aether peer (IP only) and
        // stays fallback-only.
        fun peerOf(host: String, port: Int): String {
            val h = host.trim().trim('[', ']')
            if (h.isBlank()) return ""
            val candidate = if (h.contains(":")) "[$h]:$port" else "$h:$port"
            return candidate.takeIf { AetherCore.validPeer(it) }.orEmpty()
        }
        val customPeer = aetherPeer().ifBlank {
            peerOf(warpMasqueHost(), warpMasquePort())
        }.ifBlank {
            when (warpEndpoint()) {
                WARP_ENDPOINT_AUTO -> ""
                WARP_ENDPOINT_CUSTOM -> peerOf(warpEndpointCustom(), warpPort())
                else -> peerOf(warpEndpoint(), warpPort())
            }
        }
        // Legacy stored fallback transport with Aether still on Auto
        // (setters keep the two in sync from now on).
        val protocol = aetherProtocol().let { picked ->
            if (picked != "auto") picked else when (warpTransport()) {
                WarpTransport.WIREGUARD -> "wg"
                WarpTransport.MASQUE -> "masque"
                WarpTransport.AUTO -> "auto"
            }
        }
        return AetherCore.Settings(
            protocol = protocol,
            scan = aetherScan(),
            ip = aetherIp(),
            transport = aetherTransport(),
            noize = aetherNoize().ifBlank { if (warpNoise()) "balanced" else "" },
            ech = aetherEch(),
            fragment = warpFragment(),
            peer = customPeer,
            exitLoc = aetherExitLoc(),
            nat64 = aetherNat64(),
            dns = dns,
            keepalive = warpKeepAlive(),
        )
    }

    private fun chain(key: String): ChainMode = runCatching {
        ChainMode.valueOf(str(key, ChainMode.ONLY.name))
    }.getOrDefault(ChainMode.ONLY)

    private fun idList(raw: String): List<String> =
        raw.split(Regex("[,\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }

    // ── Wild Mode attempts ───────────────────────────────────────────────

    enum class PsiWildStrategy {
        USER_SETTINGS, ALL_INPROXY_FRAGMENT, DIRECT_FRAGMENT, QUIC,
        SHADOWSOCKS_CONJURE, MEEK_ALL, ALL_MAX,
        // Pinned protocol-mode sweeps (MahsaNG selector + Wild).
        NORMAL_FAMILY, CONDUIT_FAMILY, CDN_FRONTING_FAMILY
    }

    /** Inproxy (Conduit/WebRTC) client protocols, as V2rayAG's Wild
     *  sweep forces them by name. */
    val INPROXY_PROTOCOLS = listOf(
        "INPROXY-WEBRTC-SSH", "INPROXY-WEBRTC-OSSH",
        "INPROXY-WEBRTC-QUIC-OSSH", "INPROXY-WEBRTC-FRONTED-MEEK-OSSH"
    )

    /** Near-Iran egress first, all-regions last: V2rayAG's Wild region
     *  order (far exits add 100+ ms; meek to a far region took ~48s). */
    val PSI_WILD_REGIONS = listOf("DE", "NL", "GB", "FR", "AT", "CH", "SE", "PL", "")

    private const val K_PSI_WILD_LAST_STRATEGY = "silco_psi_wild_last_strategy"
    private const val K_PSI_WILD_LAST_REGION = "silco_psi_wild_last_region"

    fun psiWildLastWin(): Pair<PsiWildStrategy?, String> =
        runCatching { PsiWildStrategy.valueOf(str(K_PSI_WILD_LAST_STRATEGY)) }
            .getOrNull() to str(K_PSI_WILD_LAST_REGION)

    /** Remembered on proven traffic only; tried first next Wild run. */
    fun setPsiWildLastWin(strategy: PsiWildStrategy, region: String) {
        MmkvManager.encodeSettings(K_PSI_WILD_LAST_STRATEGY, strategy.name)
        MmkvManager.encodeSettings(K_PSI_WILD_LAST_REGION, region)
    }

    /**
     * One Wild Mode attempt: transport family x egress region, with
     * inproxy/fragment/pool combination. [protocols] null lifts
     * LimitTunnelProtocols so engine tactics choose. [region] "" = all
     * regions. A null attempt in [applyPsiphonConfig] means plain user
     * settings.
     */
    data class PsiWildAttempt(
        val strategy: PsiWildStrategy,
        val protocols: List<String>?,
        val inproxy: Boolean,
        val fragment: Boolean,
        val aggressiveFragment: Boolean = false,
        val tunnelPool: Int,
        val workers: Int,
        val timeoutSec: Int,
        val region: String = "",
        /**
         * Tactics are applied after the config file and can replace
         * LimitTunnelProtocols and TunnelPoolSize (v1.0.5 phone log:
         * a direct-settings attempt was forced into Inproxy/WebRTC
         * churn and built three tunnels despite pool 1). Early
         * direct/fronted attempts therefore disable tactics so the
         * named family and pool 1 really hold and connect fast;
         * inproxy attempts and the widest last attempt keep tactics
         * (broker specs / common compartment IDs come from tactics),
         * so the sweep loses no strength.
         */
        val disableTactics: Boolean = false
    )

    /**
     * Ordered Wild sweep, ported from V2rayAG's psiphon_wild.dart:
     * remembered winner first, then the user's own settings, then a
     * diagonal over transport families x near-Iran regions so both axes
     * are covered early, widest (all protocols/tactics, all regions)
     * last. A pinned exit country is the user's word: every attempt
     * stays in it. Each attempt is bounded; the sweep ends only on
     * proven traffic or after the last attempt, never on a claim.
     * Meek stays in the sweep late (all variants in one attempt): the
     * core traffic proof gates it, so a meek tunnel that dies under
     * the TUN cycles on instead of claiming connected.
     */
    fun psiWildAttempts(
        userTimeoutSec: Int = psiTimeoutSec(),
        userPool: Int = psiTunnelPool(),
        userWorkers: Int = psiWorkers(),
        pinnedRegion: String = psiRegion(),
        lastWin: Pair<PsiWildStrategy?, String> = psiWildLastWin(),
        mode: PsiProtocolMode = psiProtocolMode(),
        cdnTransport: PsiCdnTransport = psiCdnTransport(),
        carriers: Set<PsiCdnTransport> = psiCdnCarriers(),
        transport: PsiTransport = psiTransport(),
        customProtocols: String = psiCustomProtocols(),
        inproxyToggle: Boolean = psiInproxy()
    ): List<PsiWildAttempt> {
        val pin = pinnedRegion.trim().uppercase()
        fun region(sweep: String): String = pin.ifEmpty { sweep }
        val direct = PsiTransport.AUTO_DIRECT.protocols
        // Pinned MahsaNG protocol mode: Wild stays aggressive (region
        // diagonal, fragment escalation, bigger pool/workers, widest
        // last) but never leaves the chosen family. A remembered
        // winner from another family is not reused here.
        val modeProtocols = psiModeProtocols(mode, carriers)
        if (modeProtocols != null) {
            val strategy = when (mode) {
                PsiProtocolMode.NORMAL -> PsiWildStrategy.NORMAL_FAMILY
                PsiProtocolMode.CONDUIT -> PsiWildStrategy.CONDUIT_FAMILY
                PsiProtocolMode.CDN_FRONTING -> PsiWildStrategy.CDN_FRONTING_FAMILY
                PsiProtocolMode.AUTO -> PsiWildStrategy.USER_SETTINGS
            }
            val inproxy = mode == PsiProtocolMode.CONDUIT
            // Pool is 1 on every Wild attempt, user-settings first
            // included: a bigger pool kept establishing extra tunnels
            // and churned candidates after connecting. Conduit keeps
            // tactics (broker specs); the other pinned families
            // disable them so tactics cannot leave the chosen family
            // or raise the pool.
            val sweep = mutableListOf(
                PsiWildAttempt(
                    PsiWildStrategy.USER_SETTINGS, protocols = modeProtocols,
                    inproxy = inproxy, fragment = false, tunnelPool = 1,
                    workers = userWorkers.coerceIn(20, 80),
                    timeoutSec = userTimeoutSec.coerceIn(30, 60), region = pin,
                    disableTactics = !inproxy
                )
            )
            PSI_WILD_REGIONS.forEachIndexed { index, sweepRegion ->
                val last = index == PSI_WILD_REGIONS.lastIndex
                sweep += PsiWildAttempt(
                    strategy, protocols = modeProtocols, inproxy = inproxy,
                    fragment = index % 2 == 1 || last,
                    aggressiveFragment = index >= 4,
                    tunnelPool = 1,
                    workers = when {
                        last -> 160
                        index >= 4 -> 120
                        else -> 80
                    },
                    timeoutSec = when {
                        last && inproxy -> 90
                        last -> 75
                        inproxy -> 50
                        else -> 45
                    },
                    region = region(sweepRegion),
                    disableTactics = !inproxy
                )
            }
            val (winStrategy, winRegionRaw) = lastWin
            val winRegion = winRegionRaw.trim().uppercase()
            if (winStrategy != strategy) return sweep
            if (pin.isNotEmpty() && winRegion != pin) return sweep
            val winner = sweep.first { it.strategy == strategy }
                .copy(region = winRegion)
            return listOf(winner) + sweep.filterNot {
                it.strategy == winner.strategy && it.region == winner.region
            }
        }
        // Explicit Conduit/Inproxy choice only: the inproxy toggle,
        // the AUTO_ALL preset, or a custom list naming inproxy.
        // Anything else is Auto: direct OSSH and fronted meek go
        // first and inproxy waits its turn, instead of tactics
        // forcing WebRTC churn on the first attempt (v1.0.5 phone
        // log: ~70s, 153 candidates, three tunnels).
        val custom = idList(customProtocols.uppercase())
            .filter { it in KNOWN_PROTOCOLS }
        val explicitInproxy = inproxyToggle ||
            transport == PsiTransport.AUTO_ALL ||
            (transport == PsiTransport.CUSTOM && custom.any { it.startsWith("INPROXY-") })
        // The user's own preset, named explicitly so tactics cannot
        // widen it into inproxy. Explicit inproxy lifts the limit.
        val userProtocols: List<String>? = when {
            explicitInproxy -> null
            transport == PsiTransport.CUSTOM ->
                custom.ifEmpty { direct }
            else -> transport.protocols ?: direct
        }
        val base = mutableListOf(
            PsiWildAttempt(
                PsiWildStrategy.USER_SETTINGS, protocols = userProtocols,
                inproxy = explicitInproxy,
                fragment = false, tunnelPool = 1,
                workers = userWorkers.coerceIn(20, 80),
                timeoutSec = userTimeoutSec.coerceIn(30, 45),
                region = pin, disableTactics = !explicitInproxy
            ),
            // Fronted + unfronted meek, no inproxy: CDN fronting is
            // the fast lane on filtered networks, ahead of WebRTC.
            PsiWildAttempt(
                PsiWildStrategy.MEEK_ALL,
                protocols = PsiTransport.MEEK_FRONTED.protocols.orEmpty() +
                    PsiTransport.MEEK_UNFRONTED.protocols.orEmpty(),
                inproxy = false, fragment = false,
                tunnelPool = 1, workers = 80, timeoutSec = 40,
                region = region(PSI_WILD_REGIONS[0]), disableTactics = true
            ),
            PsiWildAttempt(
                PsiWildStrategy.DIRECT_FRAGMENT, protocols = direct,
                inproxy = false, fragment = true, aggressiveFragment = true,
                tunnelPool = 1, workers = 80, timeoutSec = 40,
                region = region(PSI_WILD_REGIONS[1]), disableTactics = true
            ),
            PsiWildAttempt(
                PsiWildStrategy.QUIC, protocols = PsiTransport.QUIC.protocols,
                inproxy = false, fragment = false,
                tunnelPool = 1, workers = 60, timeoutSec = 35,
                region = region(PSI_WILD_REGIONS[2]), disableTactics = true
            ),
            PsiWildAttempt(
                PsiWildStrategy.SHADOWSOCKS_CONJURE,
                protocols = listOf("SHADOWSOCKS-OSSH", "CONJURE-OSSH", "TAPDANCE-OSSH"),
                inproxy = false, fragment = true, aggressiveFragment = true,
                tunnelPool = 1, workers = 60, timeoutSec = 35,
                region = region(PSI_WILD_REGIONS[3]), disableTactics = true
            ),
            // First inproxy attempt, only after the direct/fronted
            // families had their chance. Tactics stay on here:
            // broker specs and common compartment IDs come from them.
            PsiWildAttempt(
                PsiWildStrategy.ALL_INPROXY_FRAGMENT,
                protocols = direct.orEmpty() + INPROXY_PROTOCOLS,
                inproxy = true, fragment = true,
                tunnelPool = 1, workers = 60, timeoutSec = 45,
                region = region(PSI_WILD_REGIONS[4])
            ),
            PsiWildAttempt(
                PsiWildStrategy.DIRECT_FRAGMENT, protocols = direct,
                inproxy = false, fragment = true,
                tunnelPool = 1, workers = 80, timeoutSec = 40,
                region = region(PSI_WILD_REGIONS[5]), disableTactics = true
            ),
            PsiWildAttempt(
                PsiWildStrategy.QUIC, protocols = PsiTransport.QUIC.protocols,
                inproxy = false, fragment = true,
                tunnelPool = 1, workers = 60, timeoutSec = 35,
                region = region(PSI_WILD_REGIONS[6]), disableTactics = true
            ),
            // Every meek variant + inproxy, late: slowest family.
            PsiWildAttempt(
                PsiWildStrategy.MEEK_ALL,
                protocols = PsiTransport.MEEK_FRONTED.protocols.orEmpty() +
                    PsiTransport.MEEK_UNFRONTED.protocols.orEmpty() + INPROXY_PROTOCOLS,
                inproxy = true, fragment = true,
                tunnelPool = 1, workers = 80, timeoutSec = 45,
                region = region(PSI_WILD_REGIONS[7])
            ),
            PsiWildAttempt(
                PsiWildStrategy.DIRECT_FRAGMENT, protocols = direct,
                inproxy = false, fragment = true, aggressiveFragment = true,
                tunnelPool = 1, workers = 100, timeoutSec = 50,
                region = region(""), disableTactics = true
            ),
            // Last: no protocol limit, tactics choose incl. inproxy,
            // longest wait, widest region net. Pool stays 1 in the
            // config; tactics on this final fallback may still raise
            // it, which is the price of the widest net.
            PsiWildAttempt(
                PsiWildStrategy.ALL_MAX, protocols = null,
                inproxy = true, fragment = true, aggressiveFragment = true,
                tunnelPool = 1, workers = 160, timeoutSec = 90,
                region = region("")
            )
        )
        if (explicitInproxy) {
            // The user asked for Conduit/Inproxy: it goes right after
            // their own settings instead of waiting behind direct.
            val idx = base.indexOfFirst {
                it.strategy == PsiWildStrategy.ALL_INPROXY_FRAGMENT
            }
            if (idx > 1) base.add(1, base.removeAt(idx))
        }
        // Remembered winner first (same network: most likely to work
        // again), unless it sits outside the user's pinned country.
        // An inproxy winner the user did not explicitly choose waits
        // behind the direct/fronted attempts: it was proven, but
        // replaying WebRTC first is exactly the slow path.
        val (winStrategy, winRegionRaw) = lastWin
        val winRegion = winRegionRaw.trim().uppercase()
        if (winStrategy == null) return base
        if (pin.isNotEmpty() && winRegion != pin) return base
        if (winStrategy == PsiWildStrategy.USER_SETTINGS) {
            // Replay the proven exit region on the settings attempt.
            if (winRegion.isNotEmpty() && pin.isEmpty()) {
                base[0] = base[0].copy(region = winRegion)
            }
            return base
        }
        val template = base.firstOrNull { it.strategy == winStrategy } ?: return base
        val winner = template.copy(region = winRegion)
        val rest = base.filterNot {
            it.strategy == winner.strategy && it.region == winner.region
        }.toMutableList()
        if (winner.inproxy && !explicitInproxy) {
            val firstInproxy = rest.indexOfFirst { it.inproxy }
            rest.add(if (firstInproxy < 0) rest.size else firstInproxy, winner)
            return rest
        }
        return listOf(winner) + rest
    }

    // ── Psiphon config wiring ────────────────────────────────────────────

    /**
     * Applies every Psiphon setting onto the tunnel-core config JSON built
     * by [PsiphonManager.getPsiphonConfig]. Field names are tunnel-core's
     * Config fields (Go JSON matching is case-insensitive).
     */
    fun applyPsiphonConfig(config: JSONObject, attempt: PsiWildAttempt? = null) {
        // A Wild attempt overrides transport/inproxy/fragment/pool/workers/
        // timeout; region, ports, upstream, share and personal inproxy IDs
        // stay the user's on every attempt. USER_SETTINGS is the plain
        // settings attempt, identical to a null attempt.
        val wild = attempt?.takeIf { it.strategy != PsiWildStrategy.USER_SETTINGS }
        config.put("LocalSocksProxyPort", psiSocksPort())
        config.put("LocalHttpProxyPort", psiHttpPort())
        // LAN sharing binds both local proxies on 0.0.0.0; loopback
        // (tunnel-core default) otherwise. Removed, not set to a
        // loopback string, so the engine default decides.
        if (psiLanSharing()) config.put("ListenInterface", "any")
        else config.remove("ListenInterface")
        // Every Wild attempt carries pool 1, USER_SETTINGS included;
        // only a plain non-Wild connect respects the advanced pool
        // setting. The worker cap is a config-only ceiling tactics
        // cannot exceed, so candidate churn stays bounded.
        config.put("TunnelPoolSize", attempt?.tunnelPool ?: psiTunnelPool())
        val workers = attempt?.workers ?: psiWorkers()
        config.put("ConnectionWorkerPoolSize", workers)
        config.put("ConnectionWorkerPoolMaxSize", workers)
        // Tactics can replace the protocol limit and the tunnel pool
        // after the config file. Direct/fronted attempts disable
        // them so the named family and pool 1 really hold; inproxy
        // and widest attempts keep them for broker strength. A plain
        // non-Wild connect follows the same rule from the settings:
        // tactics only when inproxy was explicitly chosen.
        val disableTactics = attempt?.disableTactics ?: run {
            val mode = psiProtocolMode()
            when {
                mode == PsiProtocolMode.CONDUIT -> false
                mode != PsiProtocolMode.AUTO -> true
                psiInproxy() -> false
                psiTransport() == PsiTransport.AUTO_ALL -> false
                psiTransport() == PsiTransport.CUSTOM ->
                    idList(psiCustomProtocols().uppercase())
                        .none { it.startsWith("INPROXY-") }
                else -> true
            }
        }
        config.put("DisableTactics", disableTactics)
        // Even USER_SETTINGS: its capped timeout must match the connect
        // loop's per-attempt deadline.
        config.put("EstablishTunnelTimeoutSeconds", attempt?.timeoutSec ?: psiTimeoutSec())

        // Wild attempt region wins over the stored setting: the sweep
        // resolves pin-vs-sweep when building attempts, so attempt.region
        // is already the user's pinned country or the sweep region.
        val region = (attempt?.region ?: psiRegion()).trim().uppercase()
        if (region.isNotEmpty()) config.put("EgressRegion", region)
        else config.remove("EgressRegion")

        // Inproxy (Conduit) client protocols are added by tactics only when
        // the protocol list is not limited to direct transports, so turning
        // inproxy on lifts the limit; the preset applies again when off.
        // A pinned MahsaNG protocol mode overrides the transport
        // preset and the inproxy toggle; Wild attempts already carry
        // the same family, so both paths agree.
        val modeProtocols = psiModeProtocols(psiProtocolMode(), psiCdnCarriers())
        val protocols: List<String>? = when {
            // A Wild attempt names its family explicitly, the
            // user-settings attempt included, so tactics cannot
            // widen a direct attempt into inproxy.
            attempt != null -> attempt.protocols
            modeProtocols != null -> modeProtocols
            psiInproxy() -> null
            psiTransport() == PsiTransport.CUSTOM ->
                idList(psiCustomProtocols().uppercase())
                    .filter { it in KNOWN_PROTOCOLS }
                    .ifEmpty { PsiTransport.AUTO_DIRECT.protocols }
            else -> psiTransport().protocols
        }
        if (protocols == null) config.remove("LimitTunnelProtocols")
        else config.put("LimitTunnelProtocols", JSONArray(protocols))

        // Personal compartment IDs force inproxy-only client mode,
        // so they apply only on an explicit Conduit/Inproxy choice
        // and only on an attempt that can actually use inproxy.
        // Stored IDs alone never drag a direct attempt into WebRTC.
        val explicitInproxy = psiInproxy() ||
            psiProtocolMode() == PsiProtocolMode.CONDUIT
        val attemptUsesInproxy = attempt == null || attempt.inproxy ||
            protocols == null || protocols.any { it.startsWith("INPROXY-") }
        val personalIds = if (explicitInproxy && attemptUsesInproxy) {
            idList(psiInproxyIds())
        } else emptyList()
        if (personalIds.isNotEmpty()) {
            // Personal compartment IDs force inproxy-only client mode.
            config.put("InproxyClientPersonalCompartmentIDs", JSONArray(personalIds))
        }

        if (psiShare()) {
            config.put("InproxyEnableProxy", true)
            config.put("EmitInproxyProxyActivity", true)
            if (psiShareMaxClients() > 0) config.put("InproxyMaxClients", psiShareMaxClients())
            if (psiShareUpKbps() > 0) {
                config.put("InproxyLimitUpstreamBytesPerSecond", psiShareUpKbps() * 1024 / 8)
            }
            if (psiShareDownKbps() > 0) {
                config.put("InproxyLimitDownstreamBytesPerSecond", psiShareDownKbps() * 1024 / 8)
            }
            val shareIds = idList(psiShareIds())
            if (shareIds.isNotEmpty()) {
                config.put("InproxyProxyPersonalCompartmentIDs", JSONArray(shareIds))
            }
        }

        if (wild?.fragment ?: psiFragment()) {
            // tunnel-core fragmentor: splits the first bytes of each dial.
            // Aggressive Wild attempts fragment smaller and slower than the
            // user's values; other Wild attempts use the user's values when
            // fragment was on, else the defaults behind those settings.
            val aggressive = wild?.aggressiveFragment == true
            val minWrite = if (aggressive) 1 else psiFragMinWrite().coerceAtLeast(1)
            val maxWrite = if (aggressive) 50
                else psiFragMaxWrite().coerceAtLeast(minWrite)
            val minDelayMs = if (aggressive) 1 else psiFragMinDelayMs()
            val maxDelayMs = if (aggressive) 20
                else psiFragMaxDelayMs().coerceAtLeast(minDelayMs)
            config.put("FragmentorProbability", 1.0)
            config.put("FragmentorMinWriteBytes", minWrite)
            config.put("FragmentorMaxWriteBytes", maxWrite)
            config.put("FragmentorMinDelayMicroseconds", minDelayMs * 1000)
            config.put("FragmentorMaxDelayMicroseconds", maxDelayMs * 1000)
        }

        val upstream = psiUpstream().trim()
        if (upstream.isNotEmpty()) config.put("UpstreamProxyUrl", upstream)
    }

    /** Every value applyPsiphonConfig consumes; a live tunnel may only be
     *  reused when this is unchanged, else changed settings would be
     *  silently ignored on reconnect. */
    fun psiConfigFingerprint(): String = listOf(
        psiWild(), psiRegion(), psiTransport().name, psiCustomProtocols(), psiInproxy(),
        psiInproxyIds(), psiShare(), psiShareMaxClients(), psiShareUpKbps(),
        psiShareDownKbps(), psiShareIds(), psiFragment(), psiFragMinWrite(),
        psiFragMaxWrite(), psiFragMinDelayMs(), psiFragMaxDelayMs(),
        psiSocksPort(), psiHttpPort(), psiTimeoutSec(), psiTunnelPool(),
        psiWorkers(), psiUpstream(), psiProtocolMode().name,
        psiCdnTransport().name, psiLanSharing(), psiMode().name,
        psiCdnCarriers().joinToString(",") { it.name }
    ).joinToString("|")

    // ── Chain profiles ───────────────────────────────────────────────────

    private val LANE_REMARKS = setOf(
        SilcoConnect.PSIPHON_REMARKS, SilcoConnect.WARP_REMARKS,
        SilcoConnect.AETHER_REMARKS,
        CHAIN_PSI_BEFORE, CHAIN_WARP_BEFORE, CHAIN_WARP_AFTER
    )

    const val CHAIN_PSI_BEFORE = "SilcoNG Psiphon → Config"
    const val CHAIN_WARP_BEFORE = "SilcoNG WARP → Config"
    const val CHAIN_WARP_AFTER = "Config → SilcoNG WARP"

    /** The user config a chain would wrap: current selection if it is a real
     *  config, else the last remembered target. Null when there is none. */
    fun chainTargetRemarks(targetKey: String): String? {
        val selected = MmkvManager.getSelectServer()
            ?.let { MmkvManager.decodeServerConfig(it) }
        if (selected != null && isChainable(selected)) {
            MmkvManager.encodeSettings(targetKey, selected.remarks)
            return selected.remarks
        }
        val stored = str(targetKey)
        if (stored.isBlank()) return null
        val exists = MmkvManager.decodeAllServerList().any {
            val p = MmkvManager.decodeServerConfig(it)
            p?.remarks == stored && isChainable(p)
        }
        return if (exists) stored else null
    }

    fun psiChainTarget(): String? = chainTargetRemarks(K_PSI_CHAIN_TARGET)
    fun warpChainTarget(): String? = chainTargetRemarks(K_WARP_CHAIN_TARGET)

    private fun isChainable(p: ProfileItem): Boolean =
        p.remarks !in LANE_REMARKS &&
            !p.configType.isComplexType() &&
            !p.server.isNullOrBlank()

    private fun ensureProfile(remarks: String, create: () -> ProfileItem): String {
        val existing = MmkvManager.decodeAllServerList().firstOrNull {
            MmkvManager.decodeServerConfig(it)?.remarks == remarks
        }
        if (existing != null) {
            MmkvManager.encodeServerConfig(existing, create().apply {
                systemProfile = true
                // Keep identity fields of the existing profile.
                val old = MmkvManager.decodeServerConfig(existing)
                if (old != null) {
                    subscriptionId = old.subscriptionId
                    addedTime = old.addedTime
                }
            })
            return existing
        }
        return MmkvManager.encodeServerConfig("", create().apply { systemProfile = true })
    }

    private fun ensureChainProfile(remarks: String, members: List<String>): String =
        ensureProfile(remarks) {
            ProfileItem(configType = EConfigType.PROXYCHAIN).apply {
                this.remarks = remarks
                server = "127.0.0.1"
                serverPort = "1080"
                proxyChainProfileList = members
                description = members.joinToString(" → ")
            }
        }

    /**
     * Selects what the core runs for the Psiphon lane: the Psiphon SOCKS
     * profile alone, or a proxy chain [Psiphon, config] (config dialed
     * through Psiphon, exit = config) when BEFORE is chosen and a real
     * config is available. Psiphon AFTER a config is not offered: the
     * local SOCKS endpoint cannot be dialed through a remote config, and
     * an upstream-proxy loop would form through the single core.
     */
    fun selectPsiphonProfile(socksPort: Int, forceAlone: Boolean = false): Boolean {
        val psiGuid = ensureProfile(SilcoConnect.PSIPHON_REMARKS) {
            ProfileItem(configType = EConfigType.SOCKS).apply {
                remarks = SilcoConnect.PSIPHON_REMARKS
                server = "127.0.0.1"
                serverPort = socksPort.toString()
            }
        }
        val target = if (!forceAlone && psiChain() == ChainMode.BEFORE) psiChainTarget() else null
        if (psiChain() == ChainMode.BEFORE && target == null) {
            LogUtil.w(AppConfig.TAG, "Psiphon chain requested but no chainable config; Psiphon only")
        }
        if (target != null) {
            val chainGuid = ensureChainProfile(
                CHAIN_PSI_BEFORE, listOf(SilcoConnect.PSIPHON_REMARKS, target)
            )
            MmkvManager.setSelectServer(chainGuid)
            LogUtil.i(AppConfig.TAG, "Psiphon chain: Psiphon -> $target")
            return true
        } else {
            MmkvManager.setSelectServer(psiGuid)
            return false
        }
    }

    // ── WARP wiring ──────────────────────────────────────────────────────

    /** Applies endpoint/port/MTU/DNS/noise settings onto the WARP profile. */
    fun applyWarpSettings(guid: String) {
        val p = MmkvManager.decodeServerConfig(guid) ?: return
        when (val endpoint = warpEndpoint()) {
            WARP_ENDPOINT_AUTO -> {
                val registered = str(K_WARP_REG_HOST)
                if (registered.isNotBlank()) p.server = registered
            }
            WARP_ENDPOINT_CUSTOM -> {
                val custom = warpEndpointCustom().trim()
                if (custom.isNotBlank()) {
                    rememberRegisteredHost(p)
                    p.server = custom.substringBefore(":")
                }
            }
            else -> {
                rememberRegisteredHost(p)
                p.server = endpoint
            }
        }
        p.serverPort = warpPort().toString()
        p.mtu = warpMtu()
        p.description = warpRemark()
        p.systemProfile = true
        p.keepAlive = warpKeepAlive()
        p.muxEnabled = warpMux()
        // The stored identity keeps its v6 address and v6 DNS always
        // (V2rayAG parity): IPv4-only is a runtime choice the outbound
        // builder makes per connect, never a destructive edit of the
        // saved profile. Stripping v6 here used to lose it for good.
        val locals = p.localAddress.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val hasV6 = locals.any { it.contains(":") }
        p.localAddress = locals.joinToString(",")
        p.allowedIPs = warpAllowedIps().split(",").map { it.trim() }
            .filter { it.isNotEmpty() && (hasV6 || it != "::/0") }
            .joinToString(",").ifBlank { "0.0.0.0/0" }
        p.remoteDNS = warpDns().split(",").map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",").ifBlank { "1.1.1.1,2606:4700:4700::1111" }
        p.finalMask = if (warpNoise()) warpNoiseMask() else null
        MmkvManager.encodeServerConfig(guid, p)
    }

    private fun rememberRegisteredHost(p: ProfileItem) {
        if (str(K_WARP_REG_HOST).isBlank() && !p.server.isNullOrBlank()) {
            MmkvManager.encodeSettings(K_WARP_REG_HOST, p.server)
        }
    }

    private fun validRange(raw: String, fallback: String, min: Int, max: Int): String {
        val parts = raw.trim().split("-").map { it.trim().toIntOrNull() }
        return if (parts.size == 2 && parts.all { it != null && it in min..max } && parts[0]!! <= parts[1]!!)
            "${parts[0]}-${parts[1]}" else fallback
    }

    /** Xray finalmask UDP noise (MahsaNG-style WARP noise/fragment tuning). */
    fun warpNoiseMask(): String {
        val entry = JSONObject()
            .put("rand", validRange(warpNoiseRand(), "10-20", 0, 200))
            .put("delay", validRange(warpNoiseDelay(), "10-16", 0, 100))
        val noise = JSONArray()
        repeat(warpNoiseCount()) { noise.put(JSONObject(entry.toString())) }
        return JSONObject()
            .put(
                "udp", JSONArray().put(
                    JSONObject()
                        .put("type", "noise")
                        .put("settings", JSONObject().put("noise", noise))
                )
            ).toString()
    }

    /** MASQUE H2 finalmask fragment (MahsaNG tuning); H3 has no TLS
     *  hello to fragment, so callers apply this only to H2 candidates. */
    fun warpFragmentMask(): String = JSONObject()
        .put("tcp", JSONArray().put(JSONObject()
            .put("type", "fragment")
            .put("settings", JSONObject()
                .put("packets", warpFragPackets().ifBlank { "tlshello" })
                .put("lengths", JSONArray().put(validRange(warpFragLength(), "10-20", 1, 500)))
                .put("delays", JSONArray().put(validRange(warpFragInterval(), "10-20", 0, 1000)))
                .put("maxSplit", validRange(warpFragBatch(), "3-6", 1, 100)))))
        .toString()

    internal fun validReserved(raw: String): List<Int>? {
        val parts = raw.split(",").map { it.trim().toIntOrNull() }
        return if (parts.size == 3 && parts.all { it != null && it in 0..255 } &&
            !parts.all { it == 0 }) parts.filterNotNull() else null
    }

    /** Internal WARP setup (MahsaNG): saved keys replace the auto
     *  identity on the locked WARP profile. Returns false on bad input,
     *  nothing written. Keys never leave the phone. */
    fun saveInternalWarp(
        publicKey: String, privateKey: String, presharedKey: String,
        localAddress: String, reserved: String
    ): Boolean {
        fun key32(v: String) = try {
            v.isNotBlank() && android.util.Base64.decode(v, android.util.Base64.DEFAULT).size == 32
        } catch (e: Exception) { false }
        if (!key32(publicKey.trim()) || !key32(privateKey.trim())) return false
        if (presharedKey.isNotBlank() && !key32(presharedKey.trim())) return false
        val res = validReserved(reserved) ?: return false
        val local = localAddress.trim()
        if (!local.contains(".") || !local.contains("/")) return false
        val guid = MmkvManager.decodeAllServerList().firstOrNull {
            MmkvManager.decodeServerConfig(it)?.remarks == SilcoConnect.WARP_REMARKS
        }
        val p = guid?.let { MmkvManager.decodeServerConfig(it) }
            ?: ProfileItem(configType = EConfigType.WIREGUARD)
        p.remarks = SilcoConnect.WARP_REMARKS
        p.systemProfile = true
        p.publicKey = publicKey.trim()
        p.secretKey = privateKey.trim()
        p.preSharedKey = presharedKey.trim().ifBlank { null }
        p.localAddress = local
        p.reserved = res.joinToString(",")
        val id = if (guid != null) {
            MmkvManager.encodeServerConfig(guid, p); guid
        } else MmkvManager.encodeServerConfig("", p)
        applyWarpSettings(id)
        return true
    }

    /**
     * Selects what the core runs for the WARP lane: WARP alone, chain
     * [WARP, config] (exit = config) or [config, WARP] (WARP endpoint
     * dialed through the config, exit = WARP; needs UDP through config).
     */
    /**
     * Selects what the core runs for the Aether WARP lane: the system
     * "SilcoNG WARP" SOCKS profile pointing at Aether's loopback
     * proxy (same shape as the Psiphon lane), wrapped in the chosen
     * chain order when one is set. Recreates the profile after a
     * confirmed delete, like every system lane profile.
     */
    fun selectAetherProfile(socksPort: Int): String {
        // Separate profile from the WireGuard WARP identity:
        // sharing the "SilcoNG WARP" remarks made ensureProfile
        // rewrite the registered WG profile into a SOCKS profile
        // and destroy its keys on every Aether connect.
        val guid = ensureProfile(SilcoConnect.AETHER_REMARKS) {
            ProfileItem(configType = EConfigType.SOCKS).apply {
                remarks = SilcoConnect.AETHER_REMARKS
                description = warpRemark()
                server = "127.0.0.1"
                serverPort = socksPort.toString()
            }
        }
        selectWarpProfile(guid)
        return guid
    }

    fun selectWarpProfile(warpGuid: String) {
        val mode = warpChain()
        val target = if (mode == ChainMode.ONLY) null else warpChainTarget()
        if (target == null) {
            if (mode != ChainMode.ONLY) {
                LogUtil.w(AppConfig.TAG, "WARP chain requested but no chainable config; WARP only")
            }
            MmkvManager.setSelectServer(warpGuid)
            return
        }
        // Chain members name the ACTUAL profile (Aether SOCKS vs
        // WG WARP), resolved by GUID here, not a fixed remarks
        // that could resolve to the other identity's profile.
        val warpRemarks = MmkvManager.decodeServerConfig(warpGuid)?.remarks
            ?: SilcoConnect.WARP_REMARKS
        val (remarks, members) = when (mode) {
            ChainMode.BEFORE -> CHAIN_WARP_BEFORE to listOf(warpRemarks, target)
            ChainMode.AFTER -> CHAIN_WARP_AFTER to listOf(target, warpRemarks)
            ChainMode.ONLY -> return
        }
        val chainGuid = ensureChainProfile(remarks, members)
        MmkvManager.setSelectServer(chainGuid)
        LogUtil.i(AppConfig.TAG, "WARP chain: ${members.joinToString(" -> ")}")
    }

    // ── WARP registration identity / license ─────────────────────────────

    /** Called by SilcoConnect.registerWarp; keeps id/token for license and
     *  account actions, and binds a stored WARP+ license right away
     *  (Cloudflare only honours it reliably before first connection). */
    fun onWarpRegistered(id: String, token: String) {
        MmkvManager.encodeSettings(K_WARP_REG_ID, id)
        MmkvManager.encodeSettings(K_WARP_REG_TOKEN, token)
        MmkvManager.removeSettings(K_WARP_REG_HOST)
        val license = warpLicense().trim()
        if (license.isNotEmpty()) {
            runCatching { applyLicense(license) }
                .onFailure { LogUtil.w(AppConfig.TAG, "WARP license bind failed: ${it.message}") }
        }
    }

    /** Deletes the WARP identity; next connect registers a fresh device. */
    fun resetWarpIdentity() {
        MmkvManager.decodeAllServerList()
            .filter {
                val r = MmkvManager.decodeServerConfig(it)?.remarks
                r == SilcoConnect.WARP_REMARKS || r == SilcoConnect.WARP_MASQUE_REMARKS ||
                    r == SilcoConnect.AETHER_REMARKS
            }
            .forEach { MmkvManager.removeServer(it, force = true) }
        MmkvManager.removeSettings(K_WARP_REG_ID)
        MmkvManager.removeSettings(K_WARP_REG_TOKEN)
        MmkvManager.removeSettings(K_WARP_REG_HOST)
        MmkvManager.removeSettings(K_WARP_ACCOUNT_TYPE)
        MmkvManager.removeSettings(K_WARP_LAST_GOOD)
    }

    enum class LicenseResult { APPLIED, NO_REGISTRATION, FAILED }

    /** PUT /reg/{id}/account {"license": …} (wgcf / 1.1.1.1 app flow). */
    fun applyLicense(license: String): LicenseResult {
        val id = str(K_WARP_REG_ID)
        val token = str(K_WARP_REG_TOKEN)
        if (id.isBlank() || token.isBlank()) return LicenseResult.NO_REGISTRATION
        return try {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val body = JSONObject().put("license", license.trim()).toString()
                .toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url("https://api.cloudflareclient.com/v0a2158/reg/$id/account")
                .header("User-Agent", "okhttp/3.12.1")
                .header("CF-Client-Version", "a-6.10-2158")
                .header("Authorization", "Bearer $token")
                .put(body)
                .build()
            client.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return LicenseResult.FAILED
                val json = JSONObject(res.body?.string().orEmpty())
                val account = json.optJSONObject("result") ?: json
                val type = account.optString("account_type")
                if (type.isNotBlank()) MmkvManager.encodeSettings(K_WARP_ACCOUNT_TYPE, type)
                LicenseResult.APPLIED
            }
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "WARP license apply failed: ${e.message}")
            LicenseResult.FAILED
        }
    }
}
