package com.v2ray.ang.core

import android.content.Context
import android.util.Base64
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * SilcoNG connection lanes that live beside the normal v2rayNG flow:
 * Psiphon, WARP (real registration, ported from V2rayAG) and the
 * Silco Emergency subscription. State is shown on the main bottom bar.
 */
object SilcoConnect {

    enum class Lane { NONE, PSIPHON, WARP }

    data class Status(
        val lane: Lane = Lane.NONE,
        val connecting: Boolean = false,
        val connected: Boolean = false,
        val message: String = ""
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    /** Default connection model chosen in the modes dialog; exactly one. */
    enum class Mode { DEFAULT, PSIPHON, WARP }

    private const val KEY_MODE = "silco_connect_mode"
    private val _mode = MutableStateFlow(
        runCatching { Mode.valueOf(MmkvManager.decodeSettingsString(KEY_MODE, Mode.DEFAULT.name) ?: Mode.DEFAULT.name) }
            .getOrDefault(Mode.DEFAULT)
    )
    val mode: StateFlow<Mode> = _mode

    fun setMode(mode: Mode) {
        _mode.value = mode
        MmkvManager.encodeSettings(KEY_MODE, mode.name)
    }

    /** Back to Default; the stored choice is cleared. */
    fun resetMode() {
        _mode.value = Mode.DEFAULT
        MmkvManager.removeSettings(KEY_MODE)
    }

    fun setStatus(status: Status) { _status.value = status }
    fun clear() { _status.value = Status() }

    // ── Psiphon ──────────────────────────────────────────────────────────

    /**
     * Starts Psiphon, waits for the tunnel, proves real traffic through its
     * local proxy, then points the app's own VPN layer at it via a SOCKS
     * profile. [startVpn] must request VPN permission and start the service.
     */
    suspend fun connectPsiphon(context: Context, startVpn: () -> Unit): String {
        _status.value = Status(Lane.PSIPHON, connecting = true, message = "Connecting to Psiphon…")
        PsiphonManager.start(context)
        val deadline = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < deadline) {
            when (val s = PsiphonManager.state.value) {
                is PsiphonManager.State.Connected -> {
                    val probe = probeThroughProxy()
                    if (probe != null) {
                        selectProfile(
                            EConfigType.SOCKS, PSIPHON_REMARKS,
                            "127.0.0.1", PsiphonManager.SOCKS_PORT.toString()
                        )
                        withContext(Dispatchers.Main) { startVpn() }
                        val msg = "اتصال سایفون برقرار شد — ${probe.flag} ${probe.country} — پینگ ${probe.pingMs}ms"
                        _status.value = Status(Lane.PSIPHON, connected = true, message = msg)
                        return msg
                    }
                    delay(3_000)
                }
                is PsiphonManager.State.Failed -> {
                    _status.value = Status(Lane.PSIPHON, message = "سایفون وصل نشد: ${s.message}")
                    return _status.value.message
                }
                else -> delay(1_000)
            }
        }
        _status.value = Status(Lane.PSIPHON, message = "سایفون وصل نشد؛ دوباره تلاش کن.")
        return _status.value.message
    }

    fun disconnectPsiphon(context: Context) {
        LauncherManager.stopService(context)
        PsiphonManager.stop()
        clear()
    }

    data class Probe(val pingMs: Long, val country: String, val flag: String)

    /** Real traffic through the Psiphon local HTTP proxy: ping + exit country. */
    fun probeThroughProxy(): Probe? {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", PsiphonManager.HTTP_PORT)))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        return try {
            val t0 = System.currentTimeMillis()
            client.newCall(Request.Builder().url("http://cp.cloudflare.com/generate_204").build())
                .execute().use { if (!it.isSuccessful && it.code != 204) return null }
            val ping = System.currentTimeMillis() - t0
            var country = "نامشخص"
            var flag = ""
            runCatching {
                client.newCall(Request.Builder().url("http://ip-api.com/json/?fields=country,countryCode").build())
                    .execute().use { res ->
                        val json = JSONObject(res.body?.string().orEmpty())
                        country = json.optString("country", country)
                        val code = json.optString("countryCode")
                        if (code.length == 2) {
                            flag = code.uppercase().map { c ->
                                String(Character.toChars(0x1F1E6 + (c - 'A')))
                            }.joinToString("")
                        }
                    }
            }
            Probe(ping, country, flag)
        } catch (e: Exception) {
            null
        }
    }

    // ── WARP ─────────────────────────────────────────────────────────────

    suspend fun connectWarp(startVpn: () -> Unit): String {
        _status.value = Status(Lane.WARP, connecting = true, message = "در حال اتصال به وارپ…")
        removeKeylessWarpProfiles()
        val existing = MmkvManager.decodeAllServerList().firstOrNull {
            val p = MmkvManager.decodeServerConfig(it)
            p?.remarks == WARP_REMARKS && !p.secretKey.isNullOrBlank()
        }
        val guid = existing ?: run {
            val account = registerWarp()
                ?: run {
                    _status.value = Status(Lane.WARP, message = "ثبت‌نام وارپ نشد؛ اینترنت را بررسی کن و دوباره بزن.")
                    return _status.value.message
                }
            val profile = ProfileItem(configType = EConfigType.WIREGUARD).apply {
                remarks = WARP_REMARKS
                server = account.endpointHost
                serverPort = "2408"
                secretKey = account.privateKey
                publicKey = account.peerPublicKey
                localAddress = listOfNotNull(
                    account.addressV4.takeIf { it.isNotBlank() }?.plus("/32"),
                    account.addressV6.takeIf { it.isNotBlank() }?.plus("/128")
                ).joinToString(",")
                reserved = account.reserved.joinToString(",")
                mtu = 1280
            }
            MmkvManager.encodeServerConfig("", profile)
        }
        MmkvManager.setSelectServer(guid)
        withContext(Dispatchers.Main) { startVpn() }
        // Prove real traffic through the core's local SOCKS inbound before
        // claiming connected; a keyless/broken profile never passes this.
        val deadline = System.currentTimeMillis() + 45_000
        while (System.currentTimeMillis() < deadline) {
            val ping = probeThroughCoreSocks()
            if (ping != null) {
                val msg = "اتصال وارپ برقرار شد — پینگ ${ping}ms"
                _status.value = Status(Lane.WARP, connected = true, message = msg)
                return msg
            }
            delay(2_000)
        }
        val msg = "وارپ وصل نشد؛ دوباره تلاش کن."
        _status.value = Status(Lane.WARP, message = msg)
        return msg
    }

    /** Real request through the running core (SOCKS inbound) = tunnel proof. */
    private fun probeThroughCoreSocks(): Long? {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SettingsManager.getSocksPort())))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        return try {
            val t0 = System.currentTimeMillis()
            client.newCall(Request.Builder().url("http://cp.cloudflare.com/generate_204").build())
                .execute().use { if (it.code != 204 && !it.isSuccessful) return null }
            System.currentTimeMillis() - t0
        } catch (e: Exception) {
            null
        }
    }

    fun disconnectWarp(context: Context) {
        LauncherManager.stopService(context)
        clear()
    }

    private data class WarpAccount(
        val privateKey: String,
        val peerPublicKey: String,
        val endpointHost: String,
        val addressV4: String,
        val addressV6: String,
        val reserved: List<Int>
    )

    private val warpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun warpApi(method: String, path: String, body: JSONObject?, token: String = ""): JSONObject? {
        val builder = Request.Builder()
            .url("https://api.cloudflareclient.com$path")
            .header("User-Agent", "okhttp/3.12.1")
            .header("CF-Client-Version", "a-6.10-2158")
        if (token.isNotEmpty()) builder.header("Authorization", "Bearer $token")
        val reqBody = body?.toString()?.toRequestBody("application/json".toMediaType())
        when (method) {
            "POST" -> builder.post(reqBody!!)
            "PATCH" -> builder.patch(reqBody!!)
            else -> builder.get()
        }
        return try {
            warpClient.newCall(builder.build()).execute().use { res ->
                if (!res.isSuccessful) return null
                val json = JSONObject(res.body?.string().orEmpty())
                json.optJSONObject("result") ?: json
            }
        } catch (e: Exception) {
            null
        }
    }

    /** wgcf-style free WARP registration, ported from V2rayAG warp.dart. */
    private fun registerWarp(): WarpAccount? {
        val priv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = ((priv[31].toInt() and 127) or 64).toByte()
        val pub = x25519PublicKey(priv)
        val created = warpApi(
            "POST", "/v0a2158/reg", JSONObject()
                .put("key", Base64.encodeToString(pub, Base64.NO_WRAP))
                .put("install_id", "")
                .put("fcm_token", "")
                .put("tos", Instant.now().toString())
                .put("model", "PC")
                .put("serial_number", UUID.randomUUID().toString())
                .put("locale", "en_US")
        ) ?: return null
        val id = created.optString("id")
        val token = created.optString("token")
        if (id.isEmpty() || token.isEmpty()) return null
        val enabled = warpApi("PATCH", "/v0a2158/reg/$id", JSONObject().put("warp_enabled", true), token)
            ?: return null
        val fin = warpApi("GET", "/v0a2158/reg/$id", null, token) ?: enabled
        if (fin.optBoolean("warp_enabled") != true && enabled.optBoolean("warp_enabled") != true) return null
        return try {
            val cfg = fin.getJSONObject("config")
            val peer = cfg.getJSONArray("peers").getJSONObject(0)
            val endpoint = peer.getJSONObject("endpoint")
            val addrs = cfg.getJSONObject("interface").getJSONObject("addresses")
            val reserved = try {
                val cid = Base64.decode(cfg.optString("client_id"), Base64.DEFAULT)
                if (cid.size >= 3) listOf(cid[0].toInt() and 0xff, cid[1].toInt() and 0xff, cid[2].toInt() and 0xff)
                else listOf(0, 0, 0)
            } catch (e: Exception) { listOf(0, 0, 0) }
            val host = endpoint.optString("host").ifBlank { "engage.cloudflareclient.com" }
                .substringBefore(":")
            WarpAccount(
                privateKey = Base64.encodeToString(priv, Base64.NO_WRAP),
                peerPublicKey = peer.optString("public_key"),
                endpointHost = host,
                addressV4 = addrs.optString("v4").substringBefore("/"),
                addressV6 = addrs.optString("v6").substringBefore("/"),
                reserved = reserved
            ).takeIf { it.peerPublicKey.isNotBlank() && it.addressV4.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    /** RFC 7748 X25519 public key, pure Kotlin port of V2rayAG's. */
    private fun x25519PublicKey(privateKey: ByteArray): ByteArray {
        val k = privateKey.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val p = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val a24 = BigInteger.valueOf(121665)
        fun decode(b: ByteArray): BigInteger {
            var v = BigInteger.ZERO
            for (i in 31 downTo 0) v = v.shiftLeft(8) + BigInteger.valueOf(b[i].toLong() and 0xff)
            return v
        }
        val u = ByteArray(32).also { it[0] = 9 }
        val x1 = decode(u) and (BigInteger.ONE.shiftLeft(255) - BigInteger.ONE)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0
        val scalar = decode(k)
        for (t in 254 downTo 0) {
            val bit = if (scalar.testBit(t)) 1 else 0
            swap = swap xor bit
            if (swap == 1) {
                var tmp = x2; x2 = x3; x3 = tmp
                tmp = z2; z2 = z3; z3 = tmp
            }
            swap = bit
            val a = (x2 + z2).mod(p)
            val aa = (a * a).mod(p)
            val b = (x2 - z2).mod(p)
            val bb = (b * b).mod(p)
            val e = (aa - bb).mod(p)
            val c = (x3 + z3).mod(p)
            val d = (x3 - z3).mod(p)
            val da = (d * a).mod(p)
            val cb = (c * b).mod(p)
            x3 = ((da + cb) * (da + cb)).mod(p)
            z3 = (x1 * ((da - cb) * (da - cb)).mod(p)).mod(p)
            x2 = (aa * bb).mod(p)
            z2 = (e * ((aa + a24 * e).mod(p))).mod(p)
        }
        if (swap == 1) {
            var tmp = x2; x2 = x3; x3 = tmp
            tmp = z2; z2 = z3; z3 = tmp
        }
        var result = (x2 * z2.modPow(p - BigInteger.TWO, p)).mod(p)
        val out = ByteArray(32)
        for (i in 0 until 32) {
            out[i] = (result and BigInteger.valueOf(0xff)).toByte()
            result = result.shiftRight(8)
        }
        return out
    }

    // ── Emergency subscription ───────────────────────────────────────────

    /** Mother subscription in Alireza's sub repo; the app reads it live. */
    const val EMERGENCY_NAME = "Silco Emergency"
    const val EMERGENCY_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/sub.txt"
    const val EMERGENCY_SOURCES_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/sources.txt"
    const val EMERGENCY_REGISTRY_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/emergency-registry.txt"

    /** Superscript digits for the Emergency sub number: 1 -> ¹, 100 -> ¹⁰⁰. */
    fun superscript(number: Int): String {
        val digits = charArrayOf('⁰', '¹', '²', '³', '⁴', '⁵', '⁶', '⁷', '⁸', '⁹')
        return number.toString().map { digits[it - '0'] }.joinToString("")
    }

    /**
     * Emergency config naming (Alireza's rule): keep only the initial part
     * of the server name, drop a trailing provider suffix such as
     * "-refgift_290795587_1798114098", then append the bracket with the
     * sub's permanent number, e.g. "Tun PRO 🇩🇪 (SilcoNG Emergency ¹)".
     * Nothing else in the config changes.
     */
    fun emergencyRemarks(original: String, subNumber: Int): String {
        var name = original.trim()
        name = name.replace(Regex("""\s*\(SilcoNG Emergency [⁰¹²³⁴⁵⁶⁷⁸⁹]+\)\s*$"""), "")
        name = name.replace(Regex("""-[A-Za-z]+_\d+_\d+\s*$"""), "").trim()
        if (name.isBlank()) name = original.trim()
        return "$name (SilcoNG Emergency ${superscript(subNumber)})"
    }

    /**
     * Permanent sub numbers live in emergency-registry.txt in the sub repo
     * ("<number>\t<url>" per line). A link keeps its number forever; new
     * subs continue after the highest number, never restart at 1. Links
     * missing from the registry continue after the highest known number
     * in mother-file order.
     */
    fun emergencyNumbers(links: List<String>, registryText: String?): Map<String, Int> {
        val registered = mutableMapOf<String, Int>()
        registryText?.lines()?.forEach { line ->
            val parts = line.trim().split(Regex("""\s+"""), limit = 2)
            val number = parts.getOrNull(0)?.toIntOrNull()
            val url = parts.getOrNull(1)?.trim()
            if (number != null && !url.isNullOrBlank()) registered[url] = number
        }
        var next = (registered.values.maxOrNull() ?: 0) + 1
        return links.associateWith { link -> registered[link] ?: next++ }
    }

    private fun renameEmergencyConfigs(guid: String, before: Set<String>, subNumber: Int) {
        MmkvManager.decodeServerList(guid)
            .filter { it !in before }
            .forEach { serverGuid ->
                val profile = MmkvManager.decodeServerConfig(serverGuid) ?: return@forEach
                profile.remarks = emergencyRemarks(profile.remarks, subNumber)
                MmkvManager.encodeServerConfig(serverGuid, profile)
            }
    }

    /**
     * The mother subscription contains many subscription links. Every link
     * is opened and all of its configs are collected under the single
     * "Silco Emergency" subscription (10 links x 10 configs = 100 configs).
     * The mother URL stays visible in the app's subscription settings, and
     * re-syncing re-reads the repo, so repo changes flow into the app.
     */
    fun syncEmergency(): String {
        val existing = MmkvManager.decodeSubscriptions()
            .firstOrNull { it.subscription.remarks == EMERGENCY_NAME }
        val guid = existing?.guid ?: Utils.getUuid()
        MmkvManager.encodeSubscription(
            guid,
            SubscriptionItem(
                remarks = EMERGENCY_NAME,
                url = EMERGENCY_URL,
                enabled = true,
                autoUpdate = true
            )
        )
        // Mother file lists the subscription links; sub.txt is the merged
        // fallback the repo workflow rebuilds every 6 hours.
        val mother = fetchText(EMERGENCY_SOURCES_URL) ?: fetchText(EMERGENCY_URL)
            ?: return "ساب مادر گرفته نشد؛ اینترنت را بررسی کن و دوباره بزن."
        val links = urlRegex.findAll(mother).map { it.value.trimEnd('.', ',', ')') }
            .filter { it != EMERGENCY_URL }.distinct().toList()
        val numbers = emergencyNumbers(links, fetchText(EMERGENCY_REGISTRY_URL))
        var total = 0
        var first = true
        // Configs written directly in the mother file, if any.
        val direct = mother.lines().filter { line ->
            listOf("vless://", "vmess://", "ss://", "trojan://", "hysteria2://", "hy2://")
                .any { line.trim().startsWith(it) }
        }
        if (direct.isNotEmpty()) {
            val before = MmkvManager.decodeServerList(guid).toSet()
            total += AngConfigManager.importBatchConfig(direct.joinToString("\n"), guid, false).first
            renameEmergencyConfigs(guid, before, numbers.values.minOrNull() ?: 1)
            first = false
        }
        for (link in links) {
            val text = fetchText(link) ?: continue
            val before = if (first) emptySet() else MmkvManager.decodeServerList(guid).toSet()
            total += AngConfigManager.importBatchConfig(text, guid, !first).first
            renameEmergencyConfigs(guid, before, numbers[link] ?: 1)
            first = false
        }
        if (first) {
            // Mother had no links and no direct configs: plain sub update.
            val cache = MmkvManager.decodeSubscriptions().firstOrNull { it.guid == guid }
            if (cache != null) AngConfigManager.updateConfigViaSub(cache)
            total = MmkvManager.decodeServerList(guid).size
        }
        val count = MmkvManager.decodeServerList(guid).size
        return if (count > 0) "سرورهای اضطراری آماده‌اند: $count کانفیگ از ${links.size} ساب"
        else "کانفیگی از ساب اضطراری نیامد؛ اینترنت را بررسی کن و دوباره بزن."
    }

    private fun fetchText(url: String): String? = try {
        warpClient.newCall(
            Request.Builder().url(url).header("User-Agent", "SilcoNG").build()
        ).execute().use { res -> if (res.isSuccessful) res.body?.string() else null }
    } catch (e: Exception) {
        null
    }

    /** Removes the retired SilcoNG ready subscriptions; Emergency replaces them. */
    fun cleanupReadySubs() {
        val names = setOf("SilcoNG آماده ۱", "SilcoNG آماده ۲", "SilcoNG آماده ۳")
        val urls = setOf(
            "https://cdn.jsdelivr.net/gh/morpheusadam/free-vpn@main/best.txt",
            "https://cdn.jsdelivr.net/gh/MatinGhanbari/v2ray-configs@main/subscription/v2ray/super-sub.txt",
            "https://cdn.jsdelivr.net/gh/ebrasha/free-v2ray-public-list@main/vless_configs.txt",
            "https://raw.githubusercontent.com/morpheusadam/free-vpn/main/best.txt",
            "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscription/v2ray/super-sub.txt",
            "https://raw.githubusercontent.com/ebrasha/free-v2ray-public-list/main/vless_configs.txt"
        )
        MmkvManager.decodeSubscriptions()
            .filter { it.subscription.remarks in names || it.subscription.url in urls }
            .forEach { MmkvManager.removeSubscription(it.guid) }
        removeKeylessWarpProfiles()
    }

    /** v1.0.0 left a keyless MASQUE "SilcoNG WARP" profile that could never
     *  connect; delete it so only the real registered WireGuard one remains. */
    fun removeKeylessWarpProfiles() {
        MmkvManager.decodeAllServerList()
            .filter { guid ->
                val profile = MmkvManager.decodeServerConfig(guid)
                profile?.remarks == WARP_REMARKS &&
                    (profile.configType != EConfigType.WIREGUARD || profile.secretKey.isNullOrBlank())
            }
            .forEach { MmkvManager.removeServer(it) }
    }

    // ── Subscription import helpers ──────────────────────────────────────

    private val urlRegex = Regex("""https?://[^\s"'<>]+""")

    /** Detects subscription links in pasted text; one sub per link. */
    fun importSubscriptionLinks(text: String): Int {
        val links = urlRegex.findAll(text).map { it.value.trimEnd('.', ',', ')') }
            .distinct().toList()
        var added = 0
        val existing = MmkvManager.decodeSubscriptions().map { it.subscription.url }.toSet()
        for (link in links) {
            if (link in existing) continue
            val name = try {
                java.net.URI(link).host ?: link
            } catch (e: Exception) { link }
            MmkvManager.encodeSubscription(
                Utils.getUuid(),
                SubscriptionItem(remarks = name, url = link, enabled = true, autoUpdate = true)
            )
            added++
        }
        if (added > 0) AngConfigManager.updateConfigViaSubAll()
        return added
    }

    fun createSubscriptionProfile(name: String, url: String): Boolean {
        if (name.isBlank() || !url.startsWith("http")) return false
        MmkvManager.encodeSubscription(
            Utils.getUuid(),
            SubscriptionItem(remarks = name.trim(), url = url.trim(), enabled = true, autoUpdate = true)
        )
        AngConfigManager.updateConfigViaSubAll()
        return true
    }

    private fun selectProfile(type: EConfigType, remarks: String, server: String, port: String) {
        val existing = MmkvManager.decodeAllServerList().firstOrNull {
            MmkvManager.decodeServerConfig(it)?.remarks == remarks
        }
        val guid = existing ?: MmkvManager.encodeServerConfig(
            "",
            ProfileItem(configType = type).apply {
                this.remarks = remarks
                this.server = server
                this.serverPort = port
            }
        )
        MmkvManager.setSelectServer(guid)
    }

    const val PSIPHON_REMARKS = "SilcoNG Psiphon"
    const val WARP_REMARKS = "SilcoNG WARP"
}
