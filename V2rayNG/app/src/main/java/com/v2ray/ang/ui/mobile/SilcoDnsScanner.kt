package com.v2ray.ang.ui.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Real DNS resolver scanner: every number comes from live UDP queries. */
object SilcoDnsScannerLogic {
    // Curated well-known public resolvers (Cloudflare, Google, Quad9, AdGuard,
    // OpenDNS, CleanBrowsing, Yandex, AliDNS, DNS.SB, Mullvad, Control D...).
    val AUTO_RESOLVERS = listOf(
        "1.1.1.1","1.0.0.1","8.8.8.8","8.8.4.4","9.9.9.9","149.112.112.112",
        "94.140.14.14","94.140.15.15","208.67.222.222","208.67.220.220",
        "185.228.168.9","185.228.169.9","77.88.8.8","77.88.8.1",
        "223.5.5.5","223.6.6.6","185.222.222.222","45.11.45.11",
        "194.242.2.2","194.242.2.3","76.76.2.0","76.76.10.0",
        "8.26.56.26","8.20.247.20","156.154.70.1","156.154.71.1",
        "64.6.64.6","64.6.65.6","84.200.69.80","84.200.70.40",
        "91.239.100.100","89.233.43.71","185.121.177.177","169.239.202.202",
        "198.101.242.72","23.253.163.53","178.22.122.100","185.51.200.2",
        "10.202.10.10","10.202.10.11","78.157.42.100","78.157.42.101",
        "185.55.224.24","185.55.225.25","193.110.81.0","185.253.5.0",
        "2.56.220.2","2.56.220.3","5.2.75.75","5.2.75.76",
        "95.85.95.85","2.56.220.4","212.27.40.240","212.27.40.241",
        "80.67.169.12","80.67.169.40","195.10.195.195","185.203.115.10"
    ).distinct()

    const val MAX_TARGETS = 4096

    /** Parse IPs / CIDR ranges, one per line or comma/space separated. */
    fun parseTargets(input: String): List<String> {
        val out = LinkedHashSet<String>()
        for (tok in input.split(Regex("[\\s,;]+"))) {
            val t = tok.trim(); if (t.isEmpty()) continue
            if ('/' in t) {
                val ip = t.substringBefore('/'); val bits = t.substringAfter('/').toIntOrNull() ?: continue
                val base = ipv4ToLong(ip) ?: continue
                if (bits !in 16..32) continue
                val count = 1L shl (32 - bits)
                val network = base and (0xFFFFFFFFL shl (32 - bits))
                var i = 0L
                while (i < count && out.size < MAX_TARGETS) {
                    out += longToIpv4(network + i); i++
                }
            } else if (ipv4ToLong(t) != null) out += t
            if (out.size >= MAX_TARGETS) break
        }
        return out.toList()
    }

    fun ipv4ToLong(ip: String): Long? {
        val p = ip.split('.'); if (p.size != 4) return null
        var v = 0L
        for (s in p) {
            // Canonical octets only: "+1" / "01" are not the address
            // the user typed and must not scan a different target.
            if (s.isEmpty() || s.length > 3 || !s.all { it.isDigit() } ||
                (s.length > 1 && s[0] == '0')
            ) return null
            val n = s.toInt()
            if (n !in 0..255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    /** Tokens [parseTargets] would silently drop. */
    fun invalidTokens(input: String): List<String> =
        input.split(Regex("[\\s,;]+")).map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { tok ->
                if ('/' in tok) {
                    val bits = tok.substringAfter('/').toIntOrNull()
                    ipv4ToLong(tok.substringBefore('/')) == null ||
                        bits == null || bits !in 16..32 ||
                        tok.count { it == '/' } != 1
                } else ipv4ToLong(tok) == null
            }
    fun longToIpv4(v: Long) = listOf(24,16,8,0).joinToString(".") { ((v shr it) and 0xFF).toString() }

    /** One real UDP DNS query; -1 unless a valid matching answer returns. */
    fun queryMs(dns: String, timeoutMs: Int = 1500): Long {
        val t0 = System.currentTimeMillis()
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(InetAddress.getByName(dns), 53)
                val id = kotlin.random.Random.nextInt(0, 65536)
                val q = byteArrayOf((id shr 8).toByte(), id.toByte(), 0x01, 0, 0, 1, 0, 0, 0, 0, 0, 0,
                    7, 'e'.code.toByte(),'x'.code.toByte(),'a'.code.toByte(),'m'.code.toByte(),
                    'p'.code.toByte(),'l'.code.toByte(),'e'.code.toByte(),
                    3, 'c'.code.toByte(),'o'.code.toByte(),'m'.code.toByte(), 0, 0, 1, 0, 1)
                socket.send(DatagramPacket(q, q.size))
                val buf = ByteArray(512); val pkt = DatagramPacket(buf, buf.size)
                socket.receive(pkt)
                // A NOERROR reply with zero answers proves nothing:
                // QDCOUNT must echo our one question and ANCOUNT
                // must carry at least one record.
                val ok = pkt.length >= q.size && buf[0] == q[0] && buf[1] == q[1] &&
                    (buf[2].toInt() and 0x80) != 0 && (buf[2].toInt() and 0x02) == 0 &&
                    (buf[3].toInt() and 0x0F) == 0 &&
                    buf[4].toInt() == 0 && buf[5].toInt() == 1 &&
                    ((buf[6].toInt() and 0xFF) shl 8 or (buf[7].toInt() and 0xFF)) > 0 &&
                    (12 until q.size).all { buf[it] == q[it] }
                if (ok) (System.currentTimeMillis() - t0).coerceAtLeast(1) else -1L
            }
        } catch (e: Exception) { -1L }
    }
}

@Composable
fun SilcoDnsScannerSection(onStatus: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var custom by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsedSec by remember { mutableLongStateOf(0L) }
    val healthy = remember { mutableStateListOf<Pair<String, Long>>() }
    val copiedMsg = stringResource(R.string.silco_tool_copied)

    val invalidTargetsMsg = stringResource(R.string.silco_scan_invalid_targets)

    fun start() {
        if (job?.isActive == true) return
        if (custom.isNotBlank() &&
            SilcoDnsScannerLogic.invalidTokens(custom).isNotEmpty()
        ) {
            onStatus(invalidTargetsMsg)
            return
        }
        val targets = if (custom.isBlank()) SilcoDnsScannerLogic.AUTO_RESOLVERS
                      else SilcoDnsScannerLogic.parseTargets(custom)
        if (targets.isEmpty()) {
            onStatus(invalidTargetsMsg)
            return
        }
        healthy.clear(); done = 0; total = targets.size
        startedAt = System.currentTimeMillis(); elapsedSec = 0; running = true
        job = scope.launch {
            val ticker = launch { while (isActive) { elapsedSec = (System.currentTimeMillis() - startedAt) / 1000; delay(250) } }
            try {
                val sem = Semaphore(32)
                targets.map { ip ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val ms = SilcoDnsScannerLogic.queryMs(ip)
                            withContext(Dispatchers.Main) {
                                done++
                                if (ms > 0) { healthy += ip to ms; healthy.sortBy { it.second } }
                            }
                        }
                    }
                }.awaitAll()
            } finally {
                // Stop only cancels: blocking UDP receives wind down
                // on their own, and Start stays unavailable until
                // they have, so two scans never share the counters.
                ticker.cancel()
                elapsedSec = (System.currentTimeMillis() - startedAt) / 1000
                running = false
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.silco_dns_scanner), fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.silco_dns_scanner_desc), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(custom, { custom = it }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.silco_dns_scanner_custom)) },
            placeholder = { Text(stringResource(R.string.silco_dns_scanner_custom_hint)) },
            enabled = !running, minLines = 2, maxLines = 4)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clipboard.getText()?.text?.let { custom = it } }, enabled = !running) {
                Text(stringResource(R.string.silco_dns_scanner_paste))
            }
            if (running) Button(onClick = { job?.cancel() }) {
                Text(stringResource(R.string.silco_dns_scanner_stop))
            } else Button(onClick = { start() }) {
                Text(stringResource(R.string.silco_dns_scanner_start))
            }
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(healthy.joinToString("\n") { it.first })); onStatus(copiedMsg)
            }, enabled = healthy.isNotEmpty()) { Text(stringResource(R.string.silco_dns_scanner_copy_all)) }
        }
        if (total > 0) {
            val pct = if (total == 0) 0 else done * 100 / total
            val speed = if (elapsedSec > 0) done.toDouble() / elapsedSec else 0.0
            val remaining = if (speed > 0) ((total - done) / speed).toLong() else -1L
            val hit = if (done > 0) healthy.size * 100.0 / done else 0.0
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, Modifier.fillMaxWidth())
            Text(stringResource(R.string.silco_dns_scanner_stats, pct, done, total, healthy.size,
                elapsedSec, if (remaining < 0) "–" else "~$remaining",
                String.format(com.v2ray.ang.util.Utils.appLocale(), "%.1f", speed), String.format(com.v2ray.ang.util.Utils.appLocale(), "%.2f", hit)),
                style = MaterialTheme.typography.bodySmall)
        }
        healthy.take(30).forEach { (ip, ms) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(ip, Modifier.weight(1f))
                Text(stringResource(R.string.silco_tool_ms, ms), color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = { clipboard.setText(AnnotatedString(ip)); onStatus(copiedMsg) }) {
                    Text(stringResource(R.string.silco_dns_scanner_copy))
                }
            }
        }
    }
}
