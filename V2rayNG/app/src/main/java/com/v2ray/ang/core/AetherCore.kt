package com.v2ray.ang.core

import android.content.Context
import android.os.Build
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Aether core (CluvexStudio/Aether v2.5.0, AGPL-3.0): a standalone
 * Cloudflare WARP client that registers its own free identity, scans
 * for a reachable gateway and serves SOCKS5 on loopback only once the
 * tunnel is validated end to end. It ships as libaether.so in the
 * jniLibs source set (legacy packaging keeps it executable) and runs
 * as a child process of the app, so the app UID exclusion in
 * CoreVpnService keeps its gateway traffic out of the VPN it feeds.
 * Identity files live in filesDir/aether (private, never backed up or
 * shared). CLI mapping follows the upstream v2.5.0 flag set, as wired
 * by Veloce (GPL-3.0); see NOTICE.md for attribution.
 */
object AetherCore {

    const val VERSION = "2.5.0"
    val ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64")

    val PROTOCOLS = listOf("auto", "masque", "wg", "gool", "gool-classic", "mim")
    val SCAN_MODES = listOf("turbo", "balanced", "thorough", "verified", "ironclad")
    val IP_MODES = listOf("v4", "v6", "both")
    val TRANSPORTS = listOf("h2", "h3")
    val NOIZE_MODES = listOf("", "off", "light", "firewall", "balanced", "gfw", "aggressive")

    data class Settings(
        /** auto | masque | wg | gool | gool-classic | mim */
        val protocol: String = "auto",
        val scan: String = "balanced",
        val ip: String = "v4",
        /** h2 | h3 (MASQUE-family protocols) */
        val transport: String = "h2",
        /** "" = upstream default */
        val noize: String = "",
        val ech: Boolean = false,
        val fragment: Boolean = false,
        /** "" = auto scan; ip:port (outer,inner for gool-classic/mim) */
        val peer: String = "",
        /** "" | DE,SE | !IR,AZ */
        val exitLoc: String = "",
        /** gool only: auto | off | NL,GB | /96 prefix */
        val nat64: String = "auto",
        /** resolvers inside the tunnel, comma separated IPs */
        val dns: String = "",
        val keepalive: Int = 5,
    ) {
        /**
         * Upstream flag mapping (aether cli.rs at v2.5.0): --protocol
         * takes masque|wg|gool|mim only; classic gool is the separate
         * --gool-classic flag. --ech needs a value (auto). A manual
         * peer is --peer for masque/wg, --gool-peer for modern gool,
         * and the pair flags --wiw-peers/--mim-peers for nested modes.
         * Scan and IP are always passed so Aether never drops into
         * its interactive prompts. [protocol] must be concrete here
         * (never "auto"); the Auto plan resolves it per attempt.
         */
        fun args(port: Int, configPath: String): List<String> {
            val out = mutableListOf(
                "--bind", "127.0.0.1:$port",
                "--config", configPath,
                "--scan", scan,
                "--ip", ip,
            )
            if (protocol == "gool-classic") out += "--gool-classic"
            else {
                out += "--protocol"
                out += protocol
            }
            if (protocol in setOf("masque", "gool", "mim")) {
                out += if (transport == "h2") "--h2" else "--h3"
            }
            if (noize.isNotEmpty()) {
                out += "--noize"
                out += noize
            }
            if (ech) {
                out += "--ech"
                out += "auto"
            }
            if (fragment) out += "--fragment"
            if (peer.isNotBlank()) {
                out += when (protocol) {
                    "gool" -> "--gool-peer"
                    "gool-classic" -> "--wiw-peers"
                    "mim" -> "--mim-peers"
                    else -> "--peer"
                }
                out += peer.trim()
            }
            if (exitLoc.isNotBlank()) {
                out += "--exit-loc"
                out += exitLoc.trim().uppercase()
            }
            if (protocol == "gool" && nat64.isNotBlank()) {
                out += "--nat64"
                out += nat64.trim()
            }
            if (dns.isNotBlank()) {
                out += "--dns"
                out += dns.trim()
            }
            out += "--keepalive"
            out += keepalive.toString()
            return out
        }

        /** Short human label for live status, e.g. "MASQUE H2". */
        fun label(): String = when (protocol) {
            "masque" -> "MASQUE ${transport.uppercase()}"
            "wg" -> "WireGuard"
            "gool" -> "Gool ${transport.uppercase()}"
            "gool-classic" -> "Gool Classic"
            "mim" -> "MASQUE-in-MASQUE ${transport.uppercase()}"
            else -> protocol
        }
    }

    /**
     * Auto plan for a network where raw WireGuard UDP and Xray's
     * internal MASQUE already died (the phone evidence): MASQUE over
     * TCP H2 first with ECH+fragment, then the nested modes that wrap
     * one tunnel inside another, then MASQUE H3, raw WireGuard last.
     * A pinned protocol/transport/peer from the user is respected:
     * the plan is then exactly that one attempt.
     */
    /**
     * [rememberedPeer]/[rememberedProtocol] are the last gateway that
     * carried proven traffic (persisted by the caller). Phone evidence
     * 2026-12-26: a balanced scan probed 2100 candidates and took
     * ~120s before the first gateway answered, while the winner then
     * connected at once. So a remembered gateway is tried first as a
     * pinned peer (no scan), and only its failure falls back to the
     * normal auto-scan plan. A manual peer in [base] always wins over
     * the remembered one, and a pinned protocol only reuses a gateway
     * remembered for that same protocol.
     */
    /** A gateway that carried proven traffic on an earlier connect. */
    data class RememberedGateway(
        val protocol: String,
        val transport: String,
        val peer: String
    )

    fun autoPlan(
        base: Settings,
        rememberedPeer: String = "",
        rememberedProtocol: String = "",
        rememberedTransport: String = ""
    ): List<Settings> = autoPlan(
        base,
        listOf(
            RememberedGateway(
                rememberedProtocol, rememberedTransport, rememberedPeer
            )
        )
    )

    /**
     * Multi-gateway form: up to three proven gateways are retried
     * pinned (no scan) newest first, so one dead cached gateway no
     * longer forces a full rescan when an older winner still works.
     * Each pinned retry is short-budgeted by [attemptTimeoutMs].
     */
    fun autoPlan(
        base: Settings,
        rememberedGateways: List<RememberedGateway>
    ): List<Settings> {
        val remembered = rememberedGateways.mapNotNull { gateway ->
            val peer = gateway.peer.trim()
            peer.takeIf {
                base.peer.isBlank() && gateway.protocol in PROTOCOLS &&
                    gateway.protocol != "auto" &&
                    (base.protocol == "auto" ||
                        base.protocol == gateway.protocol) &&
                    it.split(",").map { hop -> hop.trim() }.let { hops ->
                        (hops.size == if (
                            gateway.protocol in setOf("gool-classic", "mim")
                        ) 2 else 1) && hops.all { hop -> validPeer(hop) }
                    }
            }?.let { gateway.copy(peer = it) }
        }.distinctBy { it.protocol to it.peer }.take(3)
        if (base.protocol != "auto") {
            // Remembered gateways first, then the same pinned
            // protocol with a fresh scan if they are dead now.
            // The pinned scan mode is the user's word, untouched.
            return (remembered.map { gateway ->
                base.copy(
                    peer = gateway.peer, ech = false,
                    transport = gateway.transport.takeIf { it in TRANSPORTS }
                        ?: base.transport
                )
            } + base).distinct()
        }
        val plan = mutableListOf<Settings>()
        // ECH off on the fast path: the winner proved itself
        // ECH-off, and ECH-on provisioning can die on filtered
        // DNS before the gateway is even dialed.
        remembered.forEach { gateway ->
            plan += base.copy(
                protocol = gateway.protocol,
                transport = gateway.transport.takeIf { it in TRANSPORTS }
                    ?: base.transport,
                peer = gateway.peer,
                ech = false
            )
        }
        fun add(s: Settings) {
            val concrete = s.copy(protocol = s.protocol)
            if (concrete !in plan) plan += concrete
        }
        // Manual peer pins the endpoint family it was scanned for;
        // nested pair peers only fit the nested modes.
        val pairPeer = base.peer.contains(",")
        // Phone evidence 2026-12-26: with ECH on, Aether could not
        // fetch the ECH key (udp://1.1.1.1:53 silent on the filtered
        // network) and every mode died before provisioning. So the
        // first attempt keeps the user's ECH choice, and every later
        // attempt runs ECH-off: provisioning must not depend on a
        // DNS query the filter can kill.
        // The fragment switch is the user's word (default on in
        // settings): Auto never forces it back on behind their back.
        // Default balanced scan probed 2100 candidates over 7 ports
        // for its full ~120s budget and found nothing, then every
        // next protocol rescanned the same pool the same way (phone
        // log 2027-01-01). Auto therefore scans in widening steps:
        // a quick turbo pass first (a reachable gateway usually
        // answers there in seconds, weak net included), then the
        // full balanced scan once, then the other protocols on
        // turbo only -- protocol diversity without repeating the
        // 2100-candidate sweep per protocol. A heavier scan mode
        // the user picked (thorough/verified/ironclad) and a manual
        // peer are respected exactly, never downgraded.
        val steppedScan = base.peer.isBlank() && base.scan == "balanced"
        val quickScan = if (steppedScan) "turbo" else base.scan
        if (!pairPeer) {
            add(base.copy(protocol = "masque", transport = "h2", scan = quickScan))
            add(base.copy(protocol = "masque", transport = "h2", ech = false))
            add(
                base.copy(
                    protocol = "gool", transport = "h2", ech = false,
                    scan = quickScan
                )
            )
        }
        add(
            base.copy(
                protocol = "mim", transport = "h2", ech = false,
                scan = quickScan
            )
        )
        if (!pairPeer) {
            add(
                base.copy(
                    protocol = "masque", transport = "h3", ech = false,
                    scan = quickScan
                )
            )
            add(base.copy(protocol = "wg", ech = false, scan = quickScan))
        } else {
            add(base.copy(protocol = "gool-classic", ech = false))
        }
        return plan
    }

    /**
     * Whole-connect budget for one Aether plan. The old per-attempt
     * 150s scan budget multiplied by every protocol in the plan
     * (plus auto-reconnect rounds) meant many minutes of rescans
     * on a dead network. Auto/balanced is capped at 270s of start
     * attempts; a heavier scan mode the user picked gets 360s.
     */
    fun totalBudgetMs(base: Settings): Long = when (base.scan) {
        "thorough", "verified", "ironclad" -> 360_000L
        else -> 270_000L
    }

    /**
     * Start budget for one attempt, before the whole-connect cap
     * in [totalBudgetMs] is applied by the caller. A remembered
     * gateway that carried traffic connects in seconds or is dead:
     * 18s is generous on a weak net and stops a dead cached
     * gateway holding the connect for a minute. A manual peer is
     * the user's own endpoint and keeps 45s. Scans are budgeted
     * by mode: turbo quick, balanced near its internal ~120s
     * scan budget, heavier modes longer.
     */
    fun attemptTimeoutMs(settings: Settings, rememberedAttempt: Boolean): Long =
        when {
            rememberedAttempt -> 18_000L
            settings.peer.isNotBlank() -> 45_000L
            else -> when (settings.scan) {
                "turbo" -> 40_000L
                "balanced" -> 130_000L
                "thorough" -> 150_000L
                else -> 180_000L
            }
        }

    // ── Validation (nothing reaches argv unless it matches upstream) ──

    private fun ipv4(v: String): Boolean {
        val parts = v.split(".")
        return parts.size == 4 && parts.all {
            it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) &&
                (it.length == 1 || it[0] != '0') && it.toInt() <= 255
        }
    }

    private fun ipv6(v: String): Boolean {
        if (v.isEmpty() || '%' in v) return false
        var body = v
        var tail = 0
        if ('.' in body) {
            val cut = body.lastIndexOf(':')
            if (cut < 0 || !ipv4(body.substring(cut + 1))) return false
            body = body.substring(0, cut)
            tail = 2
            if (body.endsWith(":")) body += ":"
        }
        val halves = body.split("::")
        if (halves.size > 2) return false
        fun groups(s: String): Int? {
            if (s.isEmpty()) return 0
            val parts = s.split(":")
            return if (parts.all {
                it.length in 1..4 &&
                    it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }
            }) parts.size else null
        }
        val left = groups(halves[0]) ?: return false
        if (halves.size == 1) return left + tail == 8
        val right = groups(halves[1]) ?: return false
        return left + right + tail < 8
    }

    fun isIp(v: String): Boolean = ipv4(v) || ipv6(v)

    fun validPeer(value: String): Boolean {
        val host: String
        val port: String
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close < 0 || value.getOrNull(close + 1) != ':') return false
            host = value.substring(1, close)
            port = value.substring(close + 2)
        } else {
            val cut = value.lastIndexOf(':')
            if (cut < 0) return false
            host = value.substring(0, cut)
            port = value.substring(cut + 1)
        }
        val number = port.toIntOrNull() ?: return false
        return isIp(host) && port.all(Char::isDigit) && number in 1..65535
    }

    /** "" when valid, else a short reason key for the log/UI. */
    fun validate(s: Settings): String {
        if (s.protocol !in PROTOCOLS) return "protocol"
        if (s.scan !in SCAN_MODES) return "scan"
        if (s.ip !in IP_MODES) return "ip"
        if (s.transport !in TRANSPORTS) return "transport"
        if (s.noize !in NOIZE_MODES) return "noize"
        val peer = s.peer.trim()
        if (peer.isNotEmpty()) {
            val hops = peer.split(",").map { it.trim() }
            val pair = s.protocol in setOf("gool-classic", "mim", "auto")
            if (hops.size > if (pair) 2 else 1) return "peer"
            if (hops.any { !validPeer(it) }) return "peer"
            if (hops.size == 2 && hops[0] == hops[1]) return "peer"
        }
        val exit = s.exitLoc.trim().uppercase()
        if (exit.isNotEmpty() && !Regex("^!?[A-Z]{2}(,[A-Z]{2})*$").matches(exit)) {
            return "exitLoc"
        }
        val nat = s.nat64.trim()
        if (nat.isNotEmpty() &&
            !Regex("^(auto|off)$", RegexOption.IGNORE_CASE).matches(nat) &&
            !Regex("^[A-Za-z]{2}(,[A-Za-z]{2})*$").matches(nat) &&
            !(nat.endsWith("/96") && ipv6(nat.dropLast(3)))
        ) return "nat64"
        val dns = s.dns.trim()
        if (dns.isNotEmpty() && dns.split(",").map { it.trim() }.any { !isIp(it) }) {
            return "dns"
        }
        if (s.keepalive !in 0..3600) return "keepalive"
        return ""
    }

    // ── Endpoint scan parsing (upstream log lines at v2.5.0) ──

    private fun endpointToken(text: String): String? {
        val token = text.trimStart().split(Regex("\\s+")).firstOrNull()
            ?.trim('(', ')', ',', ';') ?: return null
        return token.takeIf { validPeer(it) }
    }

    /** Last matching line wins (exit-location rescans name a new one). */
    fun scannedEndpoint(protocol: String, lines: List<String>): String? {
        var found: String? = null
        for (line in lines) {
            val hit = when (protocol) {
                "masque" ->
                    line.substringAfter("selected MASQUE gateway ", "")
                        .takeIf { it.isNotEmpty() }?.let(::endpointToken)
                        ?: line.substringAfter("using cloudflare edge ", "")
                            .takeIf { it.isNotEmpty() }?.let(::endpointToken)
                "wg" ->
                    line.substringAfter("selected WireGuard endpoint ", "")
                        .takeIf { it.isNotEmpty() }?.let(::endpointToken)
                        ?: line.substringAfter("using cloudflare edge ", "")
                            .takeIf { it.isNotEmpty() }?.let(::endpointToken)
                "gool" ->
                    line.substringAfter("gool ready: masque ", "")
                        .substringAfter(" carries wireguard ", "")
                        .takeIf { it.isNotEmpty() }?.let(::endpointToken)
                "gool-classic" ->
                    line.substringAfter("using cloudflare edge ", "")
                        .takeIf { " (outer) and " in it }?.let {
                            val outer = endpointToken(it.substringBefore(" (outer) and "))
                            val inner = endpointToken(it.substringAfter(" (outer) and "))
                            if (outer != null && inner != null) "$outer,$inner" else null
                        }
                "mim" ->
                    line.substringAfter("masque-in-masque ready: ", "")
                        .takeIf { " (outer) and " in it }?.let {
                            val outer = endpointToken(it.substringBefore(" (outer) and "))
                            val inner = endpointToken(it.substringAfter(" (outer) and "))
                            if (outer != null && inner != null) "$outer,$inner" else null
                        }
                else -> null
            }
            if (hit != null) found = hit
        }
        return found
    }

    /** Identity files each --register kind writes beside aether.toml. */
    fun keyFiles(kind: String): List<String>? = when (kind) {
        "wg" -> listOf("aether.toml")
        "masque" -> listOf("aether-masque.toml")
        "gool" -> listOf("aether-masque.toml", "aether-masque-gool.toml")
        "gool-classic" -> listOf("aether.toml", "aether-secondary.toml")
        "mim" -> listOf("aether-masque.toml", "aether-masque-secondary.toml")
        "all" -> listOf(
            "aether.toml", "aether-secondary.toml", "aether-masque.toml",
            "aether-masque-secondary.toml", "aether-masque-gool.toml",
        )
        else -> null
    }

    /** Strip anything secret-shaped from a core log line before it is
     *  shown or stored: keys, tokens and long base64 blobs. */
    fun sanitizeLogLine(line: String): String = line
        .replace(Regex("(?i)(private[_-]?key|secret|token|password)(\\s*[:=]\\s*)\\S+"), "$1$2•••")
        .replace(Regex("[A-Za-z0-9+/]{40,}={0,2}"), "•••")
        .take(300)

    // ── Availability ──

    fun cpuSupported(abis: List<String>): Boolean = abis.any { it in ABIS }

    fun binary(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, "libaether.so")

    fun available(context: Context): Boolean =
        cpuSupported(Build.SUPPORTED_ABIS.toList()) && binary(context).isFile

    /** Why Aether cannot run here, or "" (honest, no fake fallback claim). */
    fun unavailableReason(context: Context): String = when {
        !cpuSupported(Build.SUPPORTED_ABIS.toList()) -> "abi"
        !binary(context).isFile -> "binary"
        else -> ""
    }

    fun identityDir(context: Context): File =
        File(context.filesDir, "aether").apply { mkdirs() }

    // ── Child process session ──

    class Session internal constructor(
        private val process: Process,
        val port: Int,
        val settings: Settings,
        private val onLine: (String) -> Unit,
    ) {
        private val tail = ArrayDeque<String>()

        init {
            for (stream in listOf(process.inputStream, process.errorStream)) {
                Thread {
                    runCatching {
                        stream.bufferedReader().forEachLine { raw ->
                            val line = sanitizeLogLine(raw)
                            synchronized(tail) {
                                if (tail.size >= 100) tail.removeFirst()
                                tail.addLast(line)
                            }
                            runCatching { onLine(line) }
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }

        fun alive(): Boolean = try {
            process.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }

        fun exitCode(): Int? = try {
            process.exitValue()
        } catch (_: IllegalThreadStateException) {
            null
        }

        fun lines(): List<String> = synchronized(tail) { tail.toList() }

        fun lastLog(): String = lines().takeLast(3).joinToString(" · ")

        fun stop() {
            if (alive()) {
                process.destroy()
                val deadline = System.currentTimeMillis() + 1000
                while (alive() && System.currentTimeMillis() < deadline) Thread.sleep(40)
                if (alive() && Build.VERSION.SDK_INT >= 26) {
                    runCatching {
                        Process::class.java.getMethod("destroyForcibly").invoke(process)
                    }
                }
            }
            // Bounded: API < 26 has no destroyForcibly, and a
            // child ignoring SIGTERM must not hang disconnect
            // (often called on the main thread) forever.
            val waitDeadline = System.currentTimeMillis() + 2_000
            while (alive() && System.currentTimeMillis() < waitDeadline) {
                Thread.sleep(40)
            }
        }
    }

    class Cancelled : Exception("cancelled")

    @Volatile private var session: Session? = null
    @Volatile private var opSession: Session? = null
    // Serializes session swap only (never held across the blocking
    // start wait, so cancel()/stop() always land): two concurrent
    // starts used to both spawn, the overwritten session leaking
    // a live child process nobody could stop.
    private val sessionLock = Any()
    // Serializes identity-file swap against process spawn, so a
    // register finishing mid-connect cannot swap keys under a
    // starting tunnel (and vice versa).
    private val identityLock = Any()
    private val cancelFlag = AtomicBoolean(false)
    private val opCancelFlag = AtomicBoolean(false)

    /** Called (off the main thread) when a connected tunnel dies. */
    @Volatile var onTunnelDied: ((String) -> Unit)? = null

    /**
     * Log tail of the last failed start attempt. A scan that
     * selected a gateway but timed out before the tunnel validated
     * still names that gateway here, so the caller can retry it
     * pinned for a few seconds instead of rescanning from zero.
     */
    @Volatile var lastFailedLines: List<String> = emptyList()
        private set

    val runningPort: Int? get() = session?.takeIf { it.alive() }?.port
    val isRunning: Boolean get() = session?.alive() == true

    private fun builder(context: Context, args: List<String>, dir: File): ProcessBuilder {
        val bin = binary(context)
        check(bin.isFile) { "Aether binary missing" }
        bin.setExecutable(true, false)
        val pb = ProcessBuilder(listOf(bin.absolutePath) + args)
            .directory(dir)
            .redirectErrorStream(false)
        // Clean environment: no inherited proxy variables (our own VPN
        // may be up) and no AETHER_* overrides of the chosen settings.
        val env = pb.environment()
        env.keys.filter { key ->
            val name = key.uppercase()
            name.startsWith("AETHER_") || name in setOf(
                "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY",
                "SOCKS_PROXY", "NO_PROXY", "RUST_LOG",
            )
        }.forEach { env.remove(it) }
        env["TMPDIR"] = context.cacheDir.absolutePath
        return pb
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /** SOCKS5 greeting: Aether opens the proxy only after the tunnel
     *  validated end to end, so an answer means traffic can flow. */
    fun socksReady(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 800)
            socket.soTimeout = 800
            socket.getOutputStream().write(byteArrayOf(5, 1, 0))
            socket.getOutputStream().flush()
            val reply = ByteArray(2)
            var read = 0
            while (read < 2) {
                val n = socket.getInputStream().read(reply, read, 2 - read)
                if (n < 0) break
                read += n
            }
            read == 2 && reply[0] == 5.toByte() && reply[1] == 0.toByte()
        }
    } catch (_: Exception) {
        false
    }

    /**
     * Starts one Aether attempt and blocks until its SOCKS5 answers,
     * the process dies, [timeoutMs] passes, or [cancel] lands.
     * Throws [Cancelled] on cancel, IllegalStateException with a safe
     * log tail otherwise. The session stays registered for [stop].
     */
    fun start(
        context: Context,
        settings: Settings,
        timeoutMs: Long,
        onLine: (String) -> Unit = {},
        onlyIfIdle: Boolean = false,
    ): Session {
        val problem = validate(settings)
        check(problem.isEmpty()) { "Invalid Aether settings: $problem" }
        check(settings.protocol != "auto") { "Aether protocol must be concrete" }
        val unavailable = unavailableReason(context)
        check(unavailable.isEmpty()) { "Aether unavailable: $unavailable" }
        val dir = identityDir(context)
        val port = freePort()
        val args = settings.args(port, File(dir, "aether.toml").absolutePath)
        val started = synchronized(identityLock) {
          synchronized(sessionLock) {
            // Scan/register path: the caller's isRunning check and
            // this start were not atomic, so a fresh WARP connect
            // landing between them was killed by the scan.
            check(!onlyIfIdle || session?.alive() != true) {
                "Disconnect WARP before scanning"
            }
            val previous = session
            session = null
            previous?.stop()
            cancelFlag.set(false)
            val process = try {
                builder(context, args, dir).start()
            } catch (e: Exception) {
                throw IllegalStateException("Aether core could not start", e)
            }
            Session(process, port, settings, onLine).also { session = it }
          }
        }
        val t0 = System.currentTimeMillis()
        try {
            while (true) {
                if (cancelFlag.get() || session !== started) throw Cancelled()
                if (!started.alive()) {
                    error("Aether stopped during startup: ${started.lastLog()}")
                }
                if (socksReady(port)) {
                    // Superseded while probing: never hand back a
                    // session another start already replaced.
                    if (session !== started) throw Cancelled()
                    watchDeath(started)
                    return started
                }
                if (System.currentTimeMillis() - t0 > timeoutMs) {
                    error("Aether found no working gateway in time: ${started.lastLog()}")
                }
                Thread.sleep(250)
            }
        } catch (e: Throwable) {
            lastFailedLines = started.lines()
            synchronized(sessionLock) {
                if (session === started) session = null
            }
            started.stop()
            throw e
        }
    }

    private fun watchDeath(watched: Session) {
        Thread {
            while (watched.alive()) Thread.sleep(500)
            val died = synchronized(sessionLock) {
                if (session === watched) {
                    session = null
                    true
                } else false
            }
            if (died) {
                runCatching { onTunnelDied?.invoke(watched.lastLog()) }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Cancel a connecting attempt and kill the child at once. */
    fun cancel() {
        cancelFlag.set(true)
        val current = synchronized(sessionLock) {
            val c = session
            session = null
            c
        }
        current?.stop()
    }

    /** Cancel only if [target] is still the live session: a stale
     *  attempt finishing after a lane switch must not kill the
     *  new attempt's tunnel. */
    fun cancelIf(target: Session) {
        val current = synchronized(sessionLock) {
            if (session === target) {
                session = null
                target
            } else null
        }
        current?.stop()
    }

    fun stop() {
        val current = synchronized(sessionLock) {
            val c = session
            session = null
            c
        }
        current?.stop()
    }

    /**
     * Endpoint scan: run the core with the profile settings and no
     * manual peer, let it validate a gateway, read the endpoint it
     * selected from its log, then stop it. Blocks; call off-main.
     */
    fun scanEndpoint(
        context: Context,
        settings: Settings,
        timeoutMs: Long = 180_000,
        onLine: (String) -> Unit = {},
    ): String {
        check(!isRunning) { "Disconnect WARP before scanning" }
        val concrete = if (settings.protocol == "auto") {
            // Manual endpoint scan is a single attempt with no
            // fallback: use the user's full scan mode, not the
            // connect plan's quick turbo first step.
            autoPlan(settings).firstOrNull { it.scan == settings.scan }
                ?: autoPlan(settings).first()
        } else settings
        val started = start(
            context, concrete.copy(peer = ""), timeoutMs, onLine,
            onlyIfIdle = true
        )
        try {
            var endpoint: String? = null
            val deadline = System.currentTimeMillis() + 2000
            while (endpoint == null && System.currentTimeMillis() < deadline) {
                endpoint = scannedEndpoint(concrete.protocol, started.lines())
                if (endpoint == null) Thread.sleep(100)
            }
            return endpoint ?: error("Aether scan did not report an endpoint")
        } finally {
            // Only our own scan session: stop() here killed a fresh
            // WARP session that started while the scan finished.
            cancelIf(started)
        }
    }

    /**
     * Fresh identity registration (--register kind) in a scratch dir;
     * files replace the live identity only after full success, so a
     * failed/cancelled run leaves the keys in use untouched.
     */
    fun registerKeys(
        context: Context,
        kind: String,
        fragment: Boolean,
        ech: Boolean,
        timeoutMs: Long = 180_000,
    ) {
        val files = keyFiles(kind) ?: error("Invalid Aether key kind")
        check(!isRunning) { "Disconnect WARP before generating keys" }
        val unavailable = unavailableReason(context)
        check(unavailable.isEmpty()) { "Aether unavailable: $unavailable" }
        val dir = identityDir(context)
        val scratch = File(
            context.filesDir,
            "aether-keys-" + android.os.Process.myPid() + "-" + System.nanoTime(),
        ).apply { mkdirs() }
        opCancelFlag.set(false)
        try {
            val args = mutableListOf(
                "--register", kind,
                "--config", File(scratch, "aether.toml").absolutePath,
            )
            if (fragment) args += "--fragment"
            if (ech) {
                args += "--ech"
                args += "auto"
            }
            val process = builder(context, args, scratch).start()
            val op = Session(process, 0, Settings(protocol = "wg")) {}
            opSession = op
            try {
                val t0 = System.currentTimeMillis()
                while (op.alive()) {
                    if (opCancelFlag.get()) throw Cancelled()
                    if (System.currentTimeMillis() - t0 > timeoutMs) {
                        error("WARP key generation timed out")
                    }
                    Thread.sleep(200)
                }
                if (opCancelFlag.get()) throw Cancelled()
                if (op.exitCode() != 0) error("WARP key generation failed")
                if (files.any { !File(scratch, it).isFile }) {
                    error("WARP key generation failed")
                }
            } finally {
                opSession = null
                op.stop()
            }
            synchronized(identityLock) {
                // A connect may have started while registration
                // ran; swapping keys under it breaks its identity.
                check(!isRunning) { "Disconnect WARP before generating keys" }
                check(swapIdentityFiles(dir, scratch, files)) {
                    "WARP key generation failed"
                }
            }
        } finally {
            scratch.deleteRecursively()
        }
    }

    fun cancelOp() {
        opCancelFlag.set(true)
        val current = opSession
        opSession = null
        current?.stop()
        // No cancel() here: cancelling a key-generation/scan op
        // must never kill a live/fresh WARP tunnel session.
    }

    /**
     * All-or-nothing identity swap: every new file lands via a
     * temp file + rename in the target dir (never copyTo, which
     * truncates the live file in place), old files are backed up
     * first, and any failure restores the complete old identity
     * instead of leaving a mixed old/new key set.
     */
    internal fun swapIdentityFiles(
        dir: File, scratch: File, files: List<String>
    ): Boolean {
        val stamp = System.nanoTime().toString()
        val backups = mutableMapOf<String, File?>()
        val placed = mutableListOf<String>()
        return try {
            for (file in files) {
                val target = File(dir, file)
                backups[file] = if (target.isFile) {
                    File(dir, "$file.bak-$stamp").also {
                        check(target.renameTo(it)) { "backup failed" }
                    }
                } else null
            }
            for (file in files) {
                val tmp = File(dir, "$file.new-$stamp")
                File(scratch, file).copyTo(tmp, overwrite = true)
                check(tmp.renameTo(File(dir, file))) { "place failed" }
                placed += file
            }
            backups.values.forEach { it?.delete() }
            true
        } catch (e: Exception) {
            // Roll back: remove placed new files, restore backups.
            placed.forEach { runCatching { File(dir, it).delete() } }
            backups.forEach { (file, backup) ->
                if (backup != null) {
                    runCatching {
                        File(dir, file).delete()
                        backup.renameTo(File(dir, file))
                    }
                }
            }
            files.forEach {
                runCatching { File(dir, "$it.new-$stamp").delete() }
            }
            false
        }
    }
}
