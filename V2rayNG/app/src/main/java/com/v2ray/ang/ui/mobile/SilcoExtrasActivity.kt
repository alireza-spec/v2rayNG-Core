package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.size
import com.v2ray.ang.util.QRCodeDecoder
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.core.PsiphonManager
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.DataChangeBus
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

/** SilcoNG extras: one-tap auto connect, WARP mode, tools. Core/engine untouched. */
class SilcoExtrasActivity : BaseComponentActivity() {

    private val vpnPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { if (it.resultCode == RESULT_OK) LauncherManager.startService(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    private fun startVpn() {
        runCatching {
            val intent = VpnService.prepare(this)
            if (intent == null) LauncherManager.startService(this) else vpnPermission.launch(intent)
        }
    }

    @Composable
    override fun ScreenContent() {
        val scope = rememberCoroutineScope()
        var status by remember { mutableStateOf("") }
        val section = intent?.getStringExtra(EXTRA_SECTION) ?: SECTION_TOOLS
        var autoOpen by remember { mutableStateOf(MmkvManager.decodeSettingsBool(KEY_AUTO_OPEN, false)) }
        var pingTimeout by remember { mutableStateOf(MmkvManager.decodeSettingsInt(KEY_PING_TIMEOUT, 1200)) }
        var pingSamples by remember { mutableStateOf(MmkvManager.decodeSettingsInt(KEY_PING_SAMPLES, 1)) }
        val busy = remember { mutableStateOf(false) }
        var toolInput by remember { mutableStateOf("") }
        var emergencyCount by remember { mutableIntStateOf(0) }
        val dataChange by DataChangeBus.changes.collectAsState()
        LaunchedEffect(dataChange.revision) {
            emergencyCount = withContext(Dispatchers.IO) {
                MmkvManager.decodeSubscriptions()
                    .firstOrNull { it.subscription.remarks == SilcoConnect.EMERGENCY_NAME }
                    ?.let { MmkvManager.decodeServerList(it.guid).size } ?: 0
            }
        }
        var qrBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

        fun run(block: suspend () -> String) {
            if (busy.value) return
            busy.value = true
            scope.launch {
                try {
                    status = withContext(Dispatchers.IO) {
                        // Overall cap (Psiphon legitimately waits up to ~3 min):
                        // no action may leave the screen busy/testing forever.
                        kotlinx.coroutines.withTimeoutOrNull(240_000L) {
                            runCatching { block() }.getOrElse { getString(R.string.silco_error_detail, it.message) }
                        } ?: getString(R.string.silco_error_detail, "timeout")
                    }
                } finally {
                    busy.value = false
                }
            }
        }

        Scaffold(topBar = { AppTopBar(title = stringResource(when (section) { SECTION_WARP -> R.string.silco_warp_title; SECTION_PSIPHON -> R.string.silco_psiphon_title; SECTION_EMERGENCY -> R.string.silco_emergency_title; else -> R.string.silco_extras_title }), onBackClick = { finish() }) }) { pad ->
            Column(
                Modifier.fillMaxSize().padding(pad).padding(16.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (section == SECTION_TOOLS) {
    GlassCard {
                        Text(stringResource(R.string.silco_auto_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.silco_auto_desc))
                        Button(onClick = {
                            status = getString(R.string.silco_auto_fetching)
                            run { autoConnect { startVpn() } }
                        }, enabled = !busy.value, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_auto_connect))
                        }
                    }
                }
                if (section == SECTION_WARP) {
    GlassCard {
                        Text(stringResource(R.string.silco_warp_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.silco_warp_desc))
                        Button(onClick = { run { SilcoConnect.connectWarp(this@SilcoExtrasActivity) { startVpn() } } },
                            enabled = !busy.value, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_warp_connect))
                        }
                        OutlinedButton(onClick = {
                            SilcoConnect.disconnectWarp(this@SilcoExtrasActivity)
                            status = getString(R.string.silco_psiphon_disconnected_msg)
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_disconnect))
                        }
                    }
                    WarpSettingsSection { status = it }
                }
                if (section == SECTION_PSIPHON) {
    GlassCard {
                        Text(stringResource(R.string.silco_psiphon_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.silco_psiphon_desc))
                        val psiState by PsiphonManager.state.collectAsState()
                        val silcoStatus by SilcoConnect.status.collectAsState()
                        Text(when {
                            // Only the proof-gated SilcoConnect claim counts as
                            // connected; a bare Psiphon tunnel carries no
                            // device traffic until the VPN core is proven.
                            silcoStatus.lane == SilcoConnect.Lane.PSIPHON && silcoStatus.connected ->
                                stringResource(R.string.silco_psiphon_connected)
                            psiState is PsiphonManager.State.Connected ->
                                stringResource(R.string.silco_psiphon_connecting)
                            psiState == PsiphonManager.State.Connecting -> stringResource(R.string.silco_psiphon_connecting)
                            else -> stringResource(R.string.silco_psiphon_disconnected)
                        })
                        Button(onClick = {
                            status = getString(R.string.silco_psiphon_connecting)
                            run { SilcoConnect.connectPsiphon(this@SilcoExtrasActivity) { startVpn() } }
                        }, enabled = !busy.value, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_psiphon_connect))
                        }
                        OutlinedButton(onClick = {
                            SilcoConnect.disconnectPsiphon(this@SilcoExtrasActivity)
                            status = getString(R.string.silco_psiphon_disconnected_msg)
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_disconnect))
                        }
                    }
                    PsiphonSettingsSection()
                }
                if (section == SECTION_TOOLS) {
    GlassCard {
                        Text(stringResource(R.string.silco_tools_title), style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { run { ipInfo() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_ip)) }
                        OutlinedButton(onClick = { run { speedTest() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_speed)) }
                        OutlinedButton(onClick = { run { manualPing() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_ping)) }
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Text(stringResource(R.string.silco_auto_open))
                            Switch(checked = autoOpen, onCheckedChange = {
                                autoOpen = it; MmkvManager.encodeSettings(KEY_AUTO_OPEN, it)
                            })
                        }
                        Text(stringResource(R.string.silco_delay_settings) + ": ${pingTimeout}ms × $pingSamples")
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            OutlinedButton(onClick = {
                                pingTimeout = when (pingTimeout) { 600 -> 1200; 1200 -> 2000; 2000 -> 3000; else -> 600 }
                                MmkvManager.encodeSettings(KEY_PING_TIMEOUT, pingTimeout)
                            }) { Text(stringResource(R.string.silco_delay_timeout)) }
                            OutlinedButton(onClick = {
                                pingSamples = if (pingSamples >= 3) 1 else pingSamples + 1
                                MmkvManager.encodeSettings(KEY_PING_SAMPLES, pingSamples)
                            }) { Text(stringResource(R.string.silco_delay_samples)) }
                        }
                        OutlinedButton(onClick = { run { lastConnection { startVpn() } } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_last)) }
                        OutlinedButton(onClick = { run { ipScanner() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_ipscan)) }
                        OutlinedButton(onClick = { run { dnsLatency() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_dns)) }
                        OutlinedTextField(value = toolInput, onValueChange = { toolInput = it },
                            label = { Text(stringResource(R.string.silco_tool_input)) },
                            modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = { run { base64Tool(toolInput, true) } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_b64enc)) }
                        OutlinedButton(onClick = { run { base64Tool(toolInput, false) } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_b64dec)) }
                        OutlinedButton(onClick = {
                            qrBitmap = runCatching { QRCodeDecoder.createQRCode(toolInput, 512) }.getOrNull()
                            status = if (qrBitmap != null) getString(R.string.silco_qr_created) else getString(R.string.silco_text_empty)
                        }, enabled = !busy.value, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_tool_qr))
                        }
                        qrBitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(220.dp)) }
                        OutlinedButton(onClick = { run { portCheck(toolInput) } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_port)) }
                        OutlinedButton(onClick = { run { domainCheck() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_domain)) }
                        OutlinedButton(onClick = { run { hostFinder() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_host)) }
                        OutlinedButton(onClick = { run { leakTest() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_leak)) }
                        OutlinedButton(onClick = { run { vlessModifier(toolInput) } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_vlessmod)) }
                        OutlinedButton(onClick = { run { extractConfigs(toolInput) } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_extract)) }
                        OutlinedButton(onClick = { run { downloadFile(toolInput) } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_download)) }
                        OutlinedButton(onClick = { run { locationFinder(toolInput) } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_location)) }
                        OutlinedButton(onClick = { run { selfTest() } }, enabled = !busy.value,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.silco_tool_selftest)) }
                        OutlinedButton(onClick = {
                            startActivity(Intent(this@SilcoExtrasActivity, LogcatActivity::class.java))
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_logs_open))
                        }
                    }
                }
                if (section == SECTION_EMERGENCY) {
                    GlassCard {
                        Text(stringResource(R.string.silco_emergency_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.silco_emergency_desc))
                        Text(stringResource(R.string.silco_emergency_count, emergencyCount))
                        Button(onClick = {
                            status = getString(R.string.silco_emergency_fetching)
                            run { SilcoConnect.syncEmergency(this@SilcoExtrasActivity) }
                        }, enabled = !busy.value, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_emergency_sync))
                        }
                        OutlinedButton(onClick = {
                            startActivity(Intent(this@SilcoExtrasActivity, LogcatActivity::class.java))
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.silco_logs_open))
                        }
                    }
                }
                if (status.isNotEmpty()) {
                    GlassCard { Text(status) }
                }
            }
        }
    }

    @Composable
    private fun GlassCard(content: @Composable () -> Unit) {
        Column(
            Modifier.fillMaxWidth().padding(bottom = 12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                .padding(16.dp)
        ) { content() }
    }

    private suspend fun autoConnect(start: () -> Unit): String {
        LogUtil.i(AppConfig.TAG, "SilcoExtras: one-tap auto connect started")
        SilcoConnect.cleanupReadySubs()
        SilcoConnect.syncEmergency(this)
        val guids = MmkvManager.decodeAllServerList().take(400)
        if (guids.isEmpty()) return getString(R.string.silco_auto_no_emergency)
        // Bounded ping phase: socketConnectTime resolves DNS inside
        // InetSocketAddress with no timeout, so one dead hostname used to
        // hang the whole test forever ("testing stuck"). Collect whatever
        // finished by the deadline instead of awaiting every chunk.
        val results = withContext(Dispatchers.IO) {
            val deferreds = guids.map { guid ->
                async {
                    val p = MmkvManager.decodeServerConfig(guid)
                    val host = p?.server.orEmpty()
                    val port = p?.serverPort?.toIntOrNull() ?: 443
                    val delay = if (host.isBlank()) -1
                    else {
                        val timeout = MmkvManager.decodeSettingsInt(KEY_PING_TIMEOUT, 1200)
                        val samples = MmkvManager.decodeSettingsInt(KEY_PING_SAMPLES, 1).coerceIn(1, 3)
                        val vals = (1..samples).map { SpeedtestManager.socketConnectTime(host, port, timeout) }.filter { it > 0 }.sorted()
                        if (vals.isEmpty()) -1 else vals[vals.size / 2]
                    }
                    if (delay > 0) MmkvManager.encodeServerTestDelayMillis(guid, delay)
                    guid to delay
                }
            }
            val deadline = System.currentTimeMillis() + 45_000
            while (System.currentTimeMillis() < deadline && deferreds.any { !it.isCompleted }) {
                kotlinx.coroutines.delay(500)
            }
            deferreds.filter { it.isCompleted && !it.isCancelled }
                .mapNotNull { runCatching { it.await() }.getOrNull() }
        }
        val candidates = results.filter { it.second > 0 }.sortedBy { it.second }.take(3)
        if (candidates.isEmpty()) return getString(R.string.silco_auto_no_answer)
        // TCP-open is not traffic: claim connected only after the VPN core
        // proves a real request through the chosen server. Fall through to
        // the next candidate when one proves dead.
        for ((guid, _) in candidates) {
            MmkvManager.setSelectServer(guid)
            val corePing = SilcoConnect.startCoreAndProve(this, start, timeoutMs = 30_000)
            if (corePing != null) {
                MmkvManager.encodeSettings(KEY_LAST_GUID, guid)
                MmkvManager.encodeSettings(KEY_LAST_PING, corePing)
                val name = MmkvManager.decodeServerConfig(guid)?.remarks.orEmpty()
                return getString(R.string.silco_auto_connected, name, corePing)
            }
        }
        return getString(R.string.silco_auto_no_answer)
    }


    private fun ipInfo(): String {
        val info = SpeedtestManager.getRemoteIPInfo()
        return if (info?.ipAddress != null) getString(
            R.string.silco_ip_info, info.ipAddress,
            info.country ?: getString(R.string.silco_unknown)
        ) else getString(R.string.silco_ip_failed)
    }

    private fun speedTest(): String {
        val url = "https://speed.cloudflare.com/__down?bytes=5000000"
        val start = System.currentTimeMillis()
        var bytes = 0L
        URL(url).openStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                bytes += n
            }
        }
        val secs = (System.currentTimeMillis() - start) / 1000.0
        val mbps = if (secs > 0) bytes * 8 / secs / 1_000_000 else 0.0
        return getString(R.string.silco_speed_result, "%.1f".format(mbps))
    }

    private fun manualPing(): String {
        val guid = MmkvManager.getSelectServer() ?: return getString(R.string.silco_no_server_selected)
        val p = MmkvManager.decodeServerConfig(guid) ?: return getString(R.string.silco_server_not_found)
        val delay = SpeedtestManager.socketConnectTime(
            p.server.orEmpty(), p.serverPort?.toIntOrNull() ?: 443, 2000
        )
        if (delay > 0) {
            MmkvManager.encodeServerTestDelayMillis(guid, delay)
            MmkvManager.encodeSettings(KEY_LAST_PING, delay)
            return getString(R.string.silco_ping_result, p.remarks, delay)
        }
        return getString(R.string.silco_ping_no_answer, p.remarks)
    }

    private suspend fun lastConnection(start: () -> Unit): String {
        val guid = MmkvManager.decodeSettingsString(KEY_LAST_GUID)
            ?: MmkvManager.getSelectServer() ?: return getString(R.string.silco_last_none)
        val p = MmkvManager.decodeServerConfig(guid) ?: return getString(R.string.silco_last_gone)
        MmkvManager.setSelectServer(guid)
        // No claim without through-core proof (same gate as every lane).
        val corePing = SilcoConnect.startCoreAndProve(this, start, timeoutMs = 30_000)
            ?: return getString(R.string.silco_auto_no_answer)
        MmkvManager.encodeSettings(KEY_LAST_PING, corePing)
        return getString(R.string.silco_last_restored, p.remarks) +
            getString(R.string.silco_last_ping_suffix, corePing)
    }


    /** MahsaNG-style clean-IP scanner: real TCP connect time to Cloudflare ranges. */
    private fun ipScanner(): String {
        val candidates = listOf(
            "104.16.0.1", "104.17.0.1", "104.18.0.1", "104.19.0.1", "104.20.0.1",
            "104.21.0.1", "104.22.0.1", "104.24.0.1", "104.25.0.1", "104.26.0.1",
            "104.27.0.1", "172.64.0.1", "172.65.0.1", "172.66.0.1", "172.67.0.1",
            "162.159.0.1", "162.159.1.1", "188.114.96.1", "188.114.97.1", "190.93.244.1"
        )
        val results = candidates.map { ip ->
            ip to SpeedtestManager.socketConnectTime(ip, 443, 1500)
        }.filter { it.second > 0 }.sortedBy { it.second }.take(5)
        if (results.isEmpty()) return getString(R.string.silco_ipscan_none)
        return getString(R.string.silco_ipscan_best, results.joinToString("\n") { "${it.first} — ${it.second}ms" })
    }

    /** MahsaNG-style DNS latency test: real UDP query time per resolver. */
    private fun dnsLatency(): String {
        val resolvers = listOf("1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "94.140.14.14")
        val results = resolvers.map { dns ->
            val t0 = System.currentTimeMillis()
            val ok = try {
                java.net.DatagramSocket().use { socket ->
                    socket.soTimeout = 2000
                    val query = byteArrayOf(
                        0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                        0x07, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(),
                        'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
                        0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
                        0x00, 0x00, 0x01, 0x00, 0x01
                    )
                    socket.send(java.net.DatagramPacket(query, query.size, java.net.InetAddress.getByName(dns), 53))
                    val buf = ByteArray(512)
                    socket.receive(java.net.DatagramPacket(buf, buf.size))
                    true
                }
            } catch (e: Exception) { false }
            dns to if (ok) System.currentTimeMillis() - t0 else -1L
        }.filter { it.second > 0 }.sortedBy { it.second }
        if (results.isEmpty()) return getString(R.string.silco_dns_none)
        return getString(R.string.silco_dns_latency, results.joinToString("\n") { "${it.first} — ${it.second}ms" })
    }


    private fun base64Tool(input: String, encode: Boolean): String {
        val text = input.trim(); if (text.isEmpty()) return getString(R.string.silco_text_empty)
        return if (encode) android.util.Base64.encodeToString(text.toByteArray(), android.util.Base64.NO_WRAP)
        else runCatching { String(android.util.Base64.decode(text, android.util.Base64.DEFAULT)) }
            .getOrElse { getString(R.string.silco_decode_failed, it.message) }
    }

    private fun portCheck(input: String): String {
        val host = input.trim().ifEmpty { "1.1.1.1" }
        val ports = listOf(80, 443, 53, 8080, 8443, 2053, 2083, 2087, 2096, 8880)
        val open = ports.filter { SpeedtestManager.socketConnectTime(host, it, 1200) > 0 }
        return if (open.isEmpty()) getString(R.string.silco_port_none, host)
        else getString(R.string.silco_port_open, host, open.joinToString())
    }

    private fun domainCheck(): String {
        val sites = listOf("google.com", "youtube.com", "telegram.org", "instagram.com", "github.com", "cloudflare.com")
        return sites.joinToString("\n") { site ->
            val ms = SpeedtestManager.socketConnectTime(site, 443, 2000)
            if (ms > 0) getString(R.string.silco_domain_reachable, site, ms)
            else getString(R.string.silco_domain_unreachable, site)
        }
    }

    private fun hostFinder(): String {
        val hosts = listOf("speed.cloudflare.com", "www.cloudflare.com", "cdn.cloudflare.net", "workers.dev", "pages.dev")
        return hosts.joinToString("\n") { host ->
            val ms = SpeedtestManager.socketConnectTime(host, 443, 2000)
            if (ms > 0) getString(R.string.silco_host_answered, host, ms)
            else getString(R.string.silco_host_no_answer, host)
        }
    }

    private fun leakTest(): String = ipInfo() + "\n" + dnsLatency()

    private fun vlessModifier(input: String): String {
        val lines = input.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val config = lines.firstOrNull { it.startsWith("vless://") || it.startsWith("trojan://") }
            ?: return getString(R.string.silco_vless_hint)
        val ips = lines.drop(1)
        if (ips.isEmpty()) return getString(R.string.silco_vless_ips_hint)
        return ips.joinToString("\n") { ip ->
            config.replace(Regex("@[^:/]+"), "@$ip")
        }
    }

    private fun extractConfigs(input: String): String {
        val found = Regex("(vless|vmess|ss|trojan|hysteria2|hy2)://[^\\s\"'<>]+")
            .findAll(input).map { it.value }.distinct().toList()
        if (found.isEmpty()) return getString(R.string.silco_extract_none)
        val (count, _) = com.v2ray.ang.handler.AngConfigManager
            .importBatchConfig(found.joinToString("\n"), "", true)
        LogUtil.i(AppConfig.TAG, "SilcoExtras: extracted ${found.size} configs, imported $count")
        DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
        return getString(R.string.silco_extract_done, found.size, count)
    }

    private fun downloadFile(input: String): String {
        val url = input.trim(); if (!url.startsWith("http")) return getString(R.string.silco_download_hint)
        val name = url.substringAfterLast('/').substringBefore('?').ifEmpty { "silco-download" }
        val dir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS)
        val file = java.io.File(dir, name)
        val client = okhttp3.OkHttpClient()
        client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { res ->
            if (!res.isSuccessful) return getString(R.string.silco_download_failed, res.code)
            file.outputStream().use { out -> res.body?.byteStream()?.copyTo(out) }
        }
        return getString(R.string.silco_download_done, file.absolutePath, file.length() / 1024)
    }

    private fun locationFinder(input: String): String {
        val ip = input.trim(); if (ip.isEmpty()) return ipInfo()
        val client = okhttp3.OkHttpClient()
        val body = client.newCall(okhttp3.Request.Builder()
            .url("http://ip-api.com/json/$ip?fields=country,city,isp,query").build())
            .execute().use { it.body?.string().orEmpty() }
        return body.ifEmpty { getString(R.string.silco_location_none) }
    }

    private fun selfTest(): String {
        val checks = mutableListOf<String>()
        checks += getString(R.string.silco_selftest_core, runCatching {
            if (com.v2ray.ang.core.CoreNativeManager.initCoreEnv(this)) {
                getString(R.string.silco_selftest_ready)
            } else {
                getString(R.string.silco_selftest_error, "native core unavailable")
            }
        }.getOrElse { getString(R.string.silco_selftest_error, it.message) })
        checks += "DNS: " + dnsLatency().lines().firstOrNull().orEmpty()
        checks += getString(
            R.string.silco_selftest_internet,
            if (SpeedtestManager.socketConnectTime("1.1.1.1", 443, 2000) > 0)
                getString(R.string.silco_selftest_connected)
            else getString(R.string.silco_selftest_disconnected)
        )
        return checks.joinToString("\n")
    }

    companion object {
        private const val KEY_LAST_GUID = "silco_last_guid"
        private const val KEY_LAST_PING = "silco_last_ping"
        private const val WARP_REMARKS = "SilcoNG WARP"
        const val EXTRA_SECTION = "silco_section"
        const val SECTION_TOOLS = "tools"
        const val SECTION_WARP = "warp"
        const val SECTION_PSIPHON = "psiphon"
        const val SECTION_EMERGENCY = "emergency"
        const val KEY_AUTO_OPEN = "silco_auto_open"
        private const val KEY_PING_TIMEOUT = "silco_ping_timeout"
        private const val KEY_PING_SAMPLES = "silco_ping_samples"
    }
}
