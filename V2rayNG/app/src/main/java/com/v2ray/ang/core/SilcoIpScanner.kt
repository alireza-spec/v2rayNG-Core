package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.JsonUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.random.Random

/**
 * IP scanner for WireGuard, MASQUE and custom ports, beside the CDN
 * clean-IP scan. Every listed address answered a real probe in that
 * scan: WireGuard/MASQUE are verified through the core with the
 * selected config of that type (real handshake + delay request, the
 * stored config is never mutated), MASQUE without a selected config
 * falls back to a real TLS handshake to the MASQUE endpoint name,
 * and custom ports use a real TCP connect. Bounded concurrency and
 * candidate counts keep a weak phone light; scans are cancellable.
 */
object SilcoIpScanner {

    enum class Kind { WIREGUARD, MASQUE, CUSTOM_PORT }

    data class Hit(val ip: String, val ms: Long, val verified: Boolean)

    // Cloudflare WARP WireGuard endpoint blocks.
    private val WG_RANGES = listOf("162.159.192.0/22", "188.114.96.0/22")

    // Cloudflare MASQUE endpoint blocks.
    private val MASQUE_RANGES = listOf("162.159.198.0/23", "188.114.96.0/22")

    private const val MASQUE_SNI = "cloudflareaccess.com"
    private const val TCP_TIMEOUT_MS = 3_000
    private const val CORE_TIMEOUT_MS = 15_000L

    /** Explicit IPs and CIDRs from pasted text. */
    fun parseTargets(text: String): Pair<List<String>, List<String>> {
        val ips = mutableListOf<String>()
        for (raw in text.split(Regex("[\\s,;]+"))) {
            val token = raw.trim().trim('[', ']')
            if (token.isEmpty() || '/' in token) continue
            if (SilcoCdnFronting.isIpv4(token)) ips += token
        }
        return ips.distinct() to SilcoCdnFronting.parseCidrs(text)
    }

    private fun candidates(
        kind: Kind,
        userText: String,
        count: Int
    ): List<String> {
        val (explicit, userRanges) = parseTargets(userText)
        if (explicit.isNotEmpty()) return explicit.take(200)
        val ranges = userRanges.ifEmpty {
            when (kind) {
                Kind.WIREGUARD -> WG_RANGES
                Kind.MASQUE -> MASQUE_RANGES
                Kind.CUSTOM_PORT -> SilcoCdnFronting.CF_RANGES
            }
        }
        val random = Random(System.nanoTime())
        val picked = LinkedHashSet<String>()
        var guard = 0
        while (picked.size < count && guard++ < count * 40) {
            picked += SilcoCdnFronting.pickWeightedIp(ranges, random)
        }
        return picked.toList()
    }

    /** Selected profile guid when it matches [kind], else null. */
    fun selectedGuidFor(kind: Kind): String? {
        val guid = MmkvManager.getSelectServer() ?: return null
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        val wanted = when (kind) {
            Kind.WIREGUARD -> EConfigType.WIREGUARD
            Kind.MASQUE -> EConfigType.MASQUE
            Kind.CUSTOM_PORT -> return null
        }
        return guid.takeIf { profile.configType == wanted }
    }

    /**
     * Applies [ip] as the server address of the selected config of
     * this kind (port unchanged). False when no matching config is
     * selected; the caller then copies the address instead.
     */
    fun applyToSelected(kind: Kind, ip: String): Boolean {
        val guid = selectedGuidFor(kind) ?: return false
        val profile = MmkvManager.decodeServerConfig(guid) ?: return false
        if (MmkvManager.isShareLockedProfile(profile)) return false
        profile.server = ip
        MmkvManager.encodeServerConfig(guid, profile)
        return true
    }

    suspend fun scan(
        context: Context,
        kind: Kind,
        port: Int,
        userText: String,
        onProgress: (done: Int, total: Int, hits: List<Hit>) -> Unit
    ): List<Hit> {
        val count = when (kind) {
            Kind.WIREGUARD -> 32
            Kind.MASQUE -> 64
            Kind.CUSTOM_PORT -> 160
        }
        val targets = candidates(kind, userText, count)
        if (targets.isEmpty()) return emptyList()

        // Core-verified template for WG/MASQUE: the selected config's
        // speedtest JSON with only the endpoint address swapped per
        // candidate. The stored profile is never touched.
        val template: String? = when (kind) {
            Kind.CUSTOM_PORT -> null
            else -> selectedGuidFor(kind)?.let { guid ->
                CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
                    .takeIf { it.status }?.content
            }
        }

        val hits = mutableListOf<Hit>()
        var done = 0
        val concurrency = when (kind) {
            Kind.WIREGUARD -> 4
            Kind.MASQUE -> if (template != null) 4 else 16
            Kind.CUSTOM_PORT -> 24
        }
        val semaphore = Semaphore(concurrency)
        coroutineScope {
            targets.map { ip ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val hit = when (kind) {
                            Kind.CUSTOM_PORT -> tcpProbe(ip, port)
                            Kind.WIREGUARD -> template?.let { coreProbe(it, kind, ip) }
                            Kind.MASQUE -> template?.let { coreProbe(it, kind, ip) }
                                ?: tlsProbe(ip, 443)
                        }
                        synchronized(hits) {
                            if (hit != null) hits += hit
                            done++
                            if (done % 4 == 0 || done == targets.size) {
                                onProgress(
                                    done, targets.size,
                                    hits.sortedBy { it.ms }
                                )
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        return hits.sortedBy { it.ms }
    }

    /** Real TCP connect to ip:port; latency or null. */
    private fun tcpProbe(ip: String, port: Int): Hit? {
        if (port !in 1..65535) return null
        val started = System.currentTimeMillis()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), TCP_TIMEOUT_MS)
            }
            Hit(ip, System.currentTimeMillis() - started, verified = true)
        } catch (_: Exception) {
            null
        }
    }

    /** Real TLS handshake to the MASQUE endpoint name on [ip]:443. */
    private fun tlsProbe(ip: String, port: Int): Hit? {
        val started = System.currentTimeMillis()
        var socket: SSLSocket? = null
        return try {
            socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket.connect(InetSocketAddress(ip, port), TCP_TIMEOUT_MS)
            socket.soTimeout = TCP_TIMEOUT_MS
            val params = socket.sslParameters
            params.serverNames = listOf(SNIHostName(MASQUE_SNI))
            socket.sslParameters = params
            socket.startHandshake()
            Hit(ip, System.currentTimeMillis() - started, verified = false)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    /**
     * Real handshake + delay request through the core, using the
     * selected config with its endpoint address swapped to [ip].
     */
    private suspend fun coreProbe(template: String, kind: Kind, ip: String): Hit? {
        val config = swapEndpoint(template, kind, ip) ?: return null
        val ms = withTimeoutOrNull(CORE_TIMEOUT_MS) {
            CoreNativeManager.measureOutboundDelay(
                config, SettingsManager.getDelayTestUrl()
            )
        } ?: return null
        return if (ms > 0) Hit(ip, ms, verified = true) else null
    }

    private fun swapEndpoint(template: String, kind: Kind, ip: String): String? {
        val root = JsonUtil.parseString(template)
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val outbounds = root.getAsJsonArray("outbounds") ?: return null
        var swapped = false
        for (element in outbounds) {
            val outbound = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val protocol = outbound.get("protocol")?.asString?.lowercase()
            val settings = outbound.getAsJsonObject("settings") ?: continue
            when (kind) {
                Kind.WIREGUARD -> if (protocol == "wireguard") {
                    val peers = settings.getAsJsonArray("peers") ?: continue
                    for (peerElement in peers) {
                        val peer = peerElement.takeIf { it.isJsonObject }
                            ?.asJsonObject ?: continue
                        val endpoint = peer.get("endpoint")?.asString ?: continue
                        val port = endpoint.substringAfterLast(':', "")
                        if (port.isEmpty()) continue
                        peer.addProperty("endpoint", "$ip:$port")
                        swapped = true
                    }
                }
                Kind.MASQUE -> if (protocol == "masque") {
                    settings.addProperty("address", ip)
                    swapped = true
                }
                Kind.CUSTOM_PORT -> Unit
            }
        }
        return if (swapped) root.toString() else null
    }
}
