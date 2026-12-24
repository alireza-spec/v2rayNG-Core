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
    val WARP_PORTS = listOf(2408, 500, 1701, 4500)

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

    val KNOWN_PROTOCOLS = listOf(
        "SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH",
        "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH",
        "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
        "UNFRONTED-MEEK-SESSION-TICKET-OSSH", "CONJURE-OSSH", "TAPDANCE-OSSH"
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

    private fun str(key: String, def: String = ""): String =
        MmkvManager.decodeSettingsString(key, def) ?: def
    private fun int(key: String, def: Int): Int = MmkvManager.decodeSettingsInt(key, def)
    private fun bool(key: String, def: Boolean = false): Boolean =
        MmkvManager.decodeSettingsBool(key, def)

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
    fun setPsiShareMaxClients(v: Int) = MmkvManager.encodeSettings(K_PSI_SHARE_MAX, v)
    fun psiShareUpKbps(): Int = int(K_PSI_SHARE_UP, 0)
    fun setPsiShareUpKbps(v: Int) = MmkvManager.encodeSettings(K_PSI_SHARE_UP, v)
    fun psiShareDownKbps(): Int = int(K_PSI_SHARE_DOWN, 0)
    fun setPsiShareDownKbps(v: Int) = MmkvManager.encodeSettings(K_PSI_SHARE_DOWN, v)
    fun psiShareIds(): String = str(K_PSI_SHARE_IDS)
    fun setPsiShareIds(v: String) = MmkvManager.encodeSettings(K_PSI_SHARE_IDS, v)
    fun psiFragment(): Boolean = bool(K_PSI_FRAGMENT)
    fun setPsiFragment(v: Boolean) = MmkvManager.encodeSettings(K_PSI_FRAGMENT, v)
    fun psiFragMinWrite(): Int = int(K_PSI_FRAG_MIN_WRITE, 1)
    fun setPsiFragMinWrite(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MIN_WRITE, v)
    fun psiFragMaxWrite(): Int = int(K_PSI_FRAG_MAX_WRITE, 100)
    fun setPsiFragMaxWrite(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MAX_WRITE, v)
    fun psiFragMinDelayMs(): Int = int(K_PSI_FRAG_MIN_DELAY, 0)
    fun setPsiFragMinDelayMs(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MIN_DELAY, v)
    fun psiFragMaxDelayMs(): Int = int(K_PSI_FRAG_MAX_DELAY, 10)
    fun setPsiFragMaxDelayMs(v: Int) = MmkvManager.encodeSettings(K_PSI_FRAG_MAX_DELAY, v)
    fun psiChain(): ChainMode = chain(K_PSI_CHAIN)
    fun setPsiChain(v: ChainMode) = MmkvManager.encodeSettings(K_PSI_CHAIN, v.name)
    fun psiSocksPort(): Int = int(K_PSI_SOCKS_PORT, PsiphonManager.SOCKS_PORT).coerceIn(1, 65535)
    fun setPsiSocksPort(v: Int) = MmkvManager.encodeSettings(K_PSI_SOCKS_PORT, v)
    fun psiHttpPort(): Int = int(K_PSI_HTTP_PORT, PsiphonManager.HTTP_PORT).coerceIn(1, 65535)
    fun setPsiHttpPort(v: Int) = MmkvManager.encodeSettings(K_PSI_HTTP_PORT, v)
    fun psiTimeoutSec(): Int = int(K_PSI_TIMEOUT, 120).coerceIn(10, 600)
    fun setPsiTimeoutSec(v: Int) = MmkvManager.encodeSettings(K_PSI_TIMEOUT, v)
    fun psiTunnelPool(): Int = int(K_PSI_POOL, 3).coerceIn(1, 10)
    fun setPsiTunnelPool(v: Int) = MmkvManager.encodeSettings(K_PSI_POOL, v)
    fun psiWorkers(): Int = int(K_PSI_WORKERS, 60).coerceIn(1, 200)
    fun setPsiWorkers(v: Int) = MmkvManager.encodeSettings(K_PSI_WORKERS, v)
    fun psiUpstream(): String = str(K_PSI_UPSTREAM)
    fun setPsiUpstream(v: String) = MmkvManager.encodeSettings(K_PSI_UPSTREAM, v)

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
    fun setWarpPort(v: Int) = MmkvManager.encodeSettings(K_WARP_PORT, v)
    fun warpMtu(): Int = int(K_WARP_MTU, 1280).coerceIn(576, 1500)
    fun setWarpMtu(v: Int) = MmkvManager.encodeSettings(K_WARP_MTU, v)
    fun warpDns(): String = str(K_WARP_DNS, "1.1.1.1,1.0.0.1")
    fun setWarpDns(v: String) = MmkvManager.encodeSettings(K_WARP_DNS, v)
    fun warpNoise(): Boolean = bool(K_WARP_NOISE)
    fun setWarpNoise(v: Boolean) = MmkvManager.encodeSettings(K_WARP_NOISE, v)
    fun warpNoiseRand(): String = str(K_WARP_NOISE_RAND, "10-20")
    fun setWarpNoiseRand(v: String) = MmkvManager.encodeSettings(K_WARP_NOISE_RAND, v)
    fun warpNoiseDelay(): String = str(K_WARP_NOISE_DELAY, "10-16")
    fun setWarpNoiseDelay(v: String) = MmkvManager.encodeSettings(K_WARP_NOISE_DELAY, v)
    fun warpNoiseCount(): Int = int(K_WARP_NOISE_COUNT, 5).coerceIn(1, 50)
    fun setWarpNoiseCount(v: Int) = MmkvManager.encodeSettings(K_WARP_NOISE_COUNT, v)
    fun warpLicense(): String = str(K_WARP_LICENSE)
    fun setWarpLicense(v: String) = MmkvManager.encodeSettings(K_WARP_LICENSE, v)
    fun warpAccountType(): String = str(K_WARP_ACCOUNT_TYPE)
    fun warpRegistered(): Boolean = str(K_WARP_REG_ID).isNotBlank() ||
        MmkvManager.decodeAllServerList().any {
            val p = MmkvManager.decodeServerConfig(it)
            p?.remarks == SilcoConnect.WARP_REMARKS && !p.secretKey.isNullOrBlank()
        }

    private fun chain(key: String): ChainMode = runCatching {
        ChainMode.valueOf(str(key, ChainMode.ONLY.name))
    }.getOrDefault(ChainMode.ONLY)

    private fun idList(raw: String): List<String> =
        raw.split(Regex("[,\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }

    // ── Psiphon config wiring ────────────────────────────────────────────

    /**
     * Applies every Psiphon setting onto the tunnel-core config JSON built
     * by [PsiphonManager.getPsiphonConfig]. Field names are tunnel-core's
     * Config fields (Go JSON matching is case-insensitive).
     */
    fun applyPsiphonConfig(config: JSONObject) {
        config.put("LocalSocksProxyPort", psiSocksPort())
        config.put("LocalHttpProxyPort", psiHttpPort())
        config.put("TunnelPoolSize", psiTunnelPool())
        config.put("ConnectionWorkerPoolSize", psiWorkers())
        config.put("EstablishTunnelTimeoutSeconds", psiTimeoutSec())

        val region = psiRegion().trim().uppercase()
        if (region.isNotEmpty()) config.put("EgressRegion", region)
        else config.remove("EgressRegion")

        // Inproxy (Conduit) client protocols are added by tactics only when
        // the protocol list is not limited to direct transports, so turning
        // inproxy on lifts the limit; the preset applies again when off.
        val protocols: List<String>? = when {
            psiInproxy() -> null
            psiTransport() == PsiTransport.CUSTOM ->
                idList(psiCustomProtocols().uppercase())
                    .filter { it in KNOWN_PROTOCOLS }
                    .ifEmpty { PsiTransport.AUTO_DIRECT.protocols }
            else -> psiTransport().protocols
        }
        if (protocols == null) config.remove("LimitTunnelProtocols")
        else config.put("LimitTunnelProtocols", JSONArray(protocols))

        val personalIds = idList(psiInproxyIds())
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

        if (psiFragment()) {
            // tunnel-core fragmentor: splits the first bytes of each dial.
            config.put("FragmentorProbability", 1.0)
            config.put("FragmentorMinWriteBytes", psiFragMinWrite().coerceAtLeast(1))
            config.put("FragmentorMaxWriteBytes", psiFragMaxWrite().coerceAtLeast(psiFragMinWrite()))
            config.put("FragmentorMinDelayMicroseconds", psiFragMinDelayMs() * 1000)
            config.put("FragmentorMaxDelayMicroseconds", psiFragMaxDelayMs() * 1000)
        }

        val upstream = psiUpstream().trim()
        if (upstream.isNotEmpty()) config.put("UpstreamProxyUrl", upstream)
    }

    // ── Chain profiles ───────────────────────────────────────────────────

    private val LANE_REMARKS = setOf(
        SilcoConnect.PSIPHON_REMARKS, SilcoConnect.WARP_REMARKS,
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
                // Keep identity fields of the existing profile.
                val old = MmkvManager.decodeServerConfig(existing)
                if (old != null) {
                    subscriptionId = old.subscriptionId
                    addedTime = old.addedTime
                }
            })
            return existing
        }
        return MmkvManager.encodeServerConfig("", create())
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
    fun selectPsiphonProfile(socksPort: Int) {
        val psiGuid = ensureProfile(SilcoConnect.PSIPHON_REMARKS) {
            ProfileItem(configType = EConfigType.SOCKS).apply {
                remarks = SilcoConnect.PSIPHON_REMARKS
                server = "127.0.0.1"
                serverPort = socksPort.toString()
            }
        }
        val target = if (psiChain() == ChainMode.BEFORE) psiChainTarget() else null
        if (target != null) {
            val chainGuid = ensureChainProfile(
                CHAIN_PSI_BEFORE, listOf(SilcoConnect.PSIPHON_REMARKS, target)
            )
            MmkvManager.setSelectServer(chainGuid)
            LogUtil.i(AppConfig.TAG, "Psiphon chain: Psiphon -> $target")
        } else {
            MmkvManager.setSelectServer(psiGuid)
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
        p.remoteDNS = warpDns().trim().ifBlank { null }
        p.finalMask = if (warpNoise()) warpNoiseMask() else null
        MmkvManager.encodeServerConfig(guid, p)
    }

    private fun rememberRegisteredHost(p: ProfileItem) {
        if (str(K_WARP_REG_HOST).isBlank() && !p.server.isNullOrBlank()) {
            MmkvManager.encodeSettings(K_WARP_REG_HOST, p.server)
        }
    }

    /** Xray finalmask UDP noise (MahsaNG-style WARP noise/fragment tuning). */
    fun warpNoiseMask(): String {
        val entry = JSONObject()
            .put("rand", warpNoiseRand().trim().ifBlank { "10-20" })
            .put("delay", warpNoiseDelay().trim().ifBlank { "10-16" })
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

    /**
     * Selects what the core runs for the WARP lane: WARP alone, chain
     * [WARP, config] (exit = config) or [config, WARP] (WARP endpoint
     * dialed through the config, exit = WARP; needs UDP through config).
     */
    fun selectWarpProfile(warpGuid: String) {
        val mode = warpChain()
        val target = if (mode == ChainMode.ONLY) null else warpChainTarget()
        if (target == null) {
            MmkvManager.setSelectServer(warpGuid)
            return
        }
        val (remarks, members) = when (mode) {
            ChainMode.BEFORE -> CHAIN_WARP_BEFORE to listOf(SilcoConnect.WARP_REMARKS, target)
            ChainMode.AFTER -> CHAIN_WARP_AFTER to listOf(target, SilcoConnect.WARP_REMARKS)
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
            .filter { MmkvManager.decodeServerConfig(it)?.remarks == SilcoConnect.WARP_REMARKS }
            .forEach { MmkvManager.removeServer(it) }
        MmkvManager.removeSettings(K_WARP_REG_ID)
        MmkvManager.removeSettings(K_WARP_REG_TOKEN)
        MmkvManager.removeSettings(K_WARP_REG_HOST)
        MmkvManager.removeSettings(K_WARP_ACCOUNT_TYPE)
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
