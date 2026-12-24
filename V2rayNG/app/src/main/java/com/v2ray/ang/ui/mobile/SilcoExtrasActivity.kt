package com.v2ray.ang.ui.mobile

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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
        val intent = VpnService.prepare(this)
        if (intent == null) LauncherManager.startService(this) else vpnPermission.launch(intent)
    }

    @Composable
    override fun ScreenContent() {
        val scope = rememberCoroutineScope()
        var status by remember { mutableStateOf("") }
        val section = intent?.getStringExtra(EXTRA_SECTION) ?: SECTION_TOOLS
        var cdnMirror by remember { mutableStateOf(MmkvManager.decodeSettingsBool(KEY_CDN_MIRROR, true)) }
        var srcEnabled by remember { mutableStateOf(BUILTIN_SUBS.indices.map { MmkvManager.decodeSettingsBool(KEY_CDN_SRC + it, true) }) }
        var autoOpen by remember { mutableStateOf(MmkvManager.decodeSettingsBool(KEY_AUTO_OPEN, false)) }
        var pingTimeout by remember { mutableStateOf(MmkvManager.decodeSettingsInt(KEY_PING_TIMEOUT, 1200)) }
        var pingSamples by remember { mutableStateOf(MmkvManager.decodeSettingsInt(KEY_PING_SAMPLES, 1)) }
        val busy = remember { mutableStateOf(false) }

        fun run(block: suspend () -> String) {
            if (busy.value) return
            busy.value = true
            scope.launch {
                status = withContext(Dispatchers.IO) {
                    runCatching { block() }.getOrElse { "خطا: ${it.message}" }
                }
                busy.value = false
            }
        }

        Scaffold(topBar = { AppTopBar(title = stringResource(when (section) { SECTION_WARP -> R.string.silco_warp_title; SECTION_CDN -> R.string.silco_cdn_title; else -> R.string.silco_extras_title }), onBackClick = { finish() }) }) { pad ->
            Column(
                Modifier.fillMaxSize().padding(pad).padding(16.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                GlassCard {
                    Text(stringResource(R.string.silco_auto_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.silco_auto_desc))
                    Button(onClick = {
                        status = "در حال گرفتن سرورها و تست پینگ…"
                        run { autoConnect { startVpn() } }
                    }, enabled = !busy.value, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.silco_auto_connect))
                    }
                }
                GlassCard {
                    Text(stringResource(R.string.silco_warp_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.silco_warp_desc))
                    Button(onClick = { run { warpConnect { startVpn() } } },
                        enabled = !busy.value, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.silco_warp_connect))
                    }
                }
                GlassCard {
                    Text(stringResource(R.string.silco_cdn_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.silco_cdn_desc))
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Text(stringResource(R.string.silco_cdn_mirror))
                        Switch(checked = cdnMirror, onCheckedChange = {
                            cdnMirror = it; MmkvManager.encodeSettings(KEY_CDN_MIRROR, it)
                        })
                    }
                    BUILTIN_SUBS.forEachIndexed { i, (name, _) ->
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Text(name)
                            Switch(checked = srcEnabled[i], onCheckedChange = { v ->
                                srcEnabled = srcEnabled.toMutableList().also { it[i] = v }
                                MmkvManager.encodeSettings(KEY_CDN_SRC + i, v)
                            })
                        }
                    }
                }
                GlassCard {
                    Text(stringResource(R.string.silco_psiphon_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.silco_psiphon_desc))
                }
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
        seedSubscriptions()
        AngConfigManager.updateConfigViaSubAll()
        val guids = MmkvManager.decodeAllServerList().take(400)
        if (guids.isEmpty()) return "سروری از منابع آماده نیامد؛ اینترنت را بررسی کن و دوباره بزن."
        val results = withContext(Dispatchers.IO) {
            guids.chunked(40).flatMap { chunk ->
                chunk.map { guid ->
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
                }.awaitAll()
            }
        }
        val best = results.filter { it.second > 0 }.minByOrNull { it.second }
            ?: return "هیچ سروری جواب نداد؛ دوباره تلاش کن."
        MmkvManager.setSelectServer(best.first)
        MmkvManager.encodeSettings(KEY_LAST_GUID, best.first)
        MmkvManager.encodeSettings(KEY_LAST_PING, best.second)
        val name = MmkvManager.decodeServerConfig(best.first)?.remarks.orEmpty()
        withContext(Dispatchers.Main) { start() }
        return "وصل شد به بهترین سرور: $name — پینگ واقعی ${best.second}ms"
    }

    private fun seedSubscriptions() {
        val existing = MmkvManager.decodeSubscriptions().map { it.subscription.url }.toSet()
        val mirror = MmkvManager.decodeSettingsBool(KEY_CDN_MIRROR, true)
        BUILTIN_SUBS.forEachIndexed { i, (name, mirrorUrl) ->
            if (!MmkvManager.decodeSettingsBool(KEY_CDN_SRC + i, true)) return@forEachIndexed
            val url = if (mirror) mirrorUrl else RAW_SUBS[i]
            if (url !in existing) {
                MmkvManager.encodeSubscription(
                    Utils.getUuid(),
                    SubscriptionItem(remarks = name, url = url, enabled = true, autoUpdate = true)
                )
            }
        }
    }

    private suspend fun warpConnect(start: () -> Unit): String {
        val existing = MmkvManager.decodeAllServerList().firstOrNull {
            MmkvManager.decodeServerConfig(it)?.remarks == WARP_REMARKS
        }
        val guid = existing ?: run {
            val profile = ProfileItem(configType = EConfigType.MASQUE).apply {
                remarks = WARP_REMARKS
                server = "engage.cloudflareclient.com"
                serverPort = "443"
                network = "masque"
                host = "engage.cloudflareclient.com"
            }
            MmkvManager.encodeServerConfig("", profile)
        }
        MmkvManager.setSelectServer(guid)
        MmkvManager.encodeSettings(KEY_LAST_GUID, guid)
        withContext(Dispatchers.Main) { start() }
        return "حالت WARP (MASQUE) فعال شد."
    }

    private fun ipInfo(): String {
        val info = SpeedtestManager.getRemoteIPInfo()
        return if (info?.ipAddress != null) "آی‌پی: ${info.ipAddress} — کشور: ${info.country ?: "نامشخص"}"
        else "آی‌پی گرفته نشد؛ اول وصل شو بعد دوباره بزن."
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
        return "سرعت دانلود: ${"%.1f".format(mbps)} Mbps"
    }

    private fun manualPing(): String {
        val guid = MmkvManager.getSelectServer() ?: return "سروری انتخاب نشده."
        val p = MmkvManager.decodeServerConfig(guid) ?: return "سرور پیدا نشد."
        val delay = SpeedtestManager.socketConnectTime(
            p.server.orEmpty(), p.serverPort?.toIntOrNull() ?: 443, 2000
        )
        if (delay > 0) {
            MmkvManager.encodeServerTestDelayMillis(guid, delay)
            MmkvManager.encodeSettings(KEY_LAST_PING, delay)
            return "پینگ ${p.remarks}: ${delay}ms"
        }
        return "پینگ ${p.remarks}: جواب نداد"
    }

    private suspend fun lastConnection(start: () -> Unit): String {
        val guid = MmkvManager.decodeSettingsString(KEY_LAST_GUID)
            ?: MmkvManager.getSelectServer() ?: return "اتصال قبلی ثبت نشده."
        val p = MmkvManager.decodeServerConfig(guid) ?: return "سرور قبلی دیگر نیست."
        val ping = MmkvManager.decodeSettingsLong(KEY_LAST_PING, -1)
        MmkvManager.setSelectServer(guid)
        withContext(Dispatchers.Main) { start() }
        return "اتصال قبلی برگشت: ${p.remarks}" + if (ping > 0) " — آخرین پینگ ${ping}ms" else ""
    }

    companion object {
        private const val KEY_LAST_GUID = "silco_last_guid"
        private const val KEY_LAST_PING = "silco_last_ping"
        private const val WARP_REMARKS = "SilcoNG WARP"
        const val EXTRA_SECTION = "silco_section"
        const val SECTION_TOOLS = "tools"
        const val SECTION_WARP = "warp"
        const val SECTION_CDN = "cdn"
        private const val KEY_CDN_MIRROR = "silco_cdn_mirror"
        private const val KEY_CDN_SRC = "silco_cdn_src_"
        const val KEY_AUTO_OPEN = "silco_auto_open"
        private const val KEY_PING_TIMEOUT = "silco_ping_timeout"
        private const val KEY_PING_SAMPLES = "silco_ping_samples"
        private val RAW_SUBS = listOf(
            "https://raw.githubusercontent.com/morpheusadam/free-vpn/main/best.txt",
            "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscription/v2ray/super-sub.txt",
            "https://raw.githubusercontent.com/ebrasha/free-v2ray-public-list/main/vless_configs.txt"
        )
        // jsDelivr mirrors: raw.githubusercontent.com is filtered in Iran.
        private val BUILTIN_SUBS = listOf(
            "SilcoNG آماده ۱" to "https://cdn.jsdelivr.net/gh/morpheusadam/free-vpn@main/best.txt",
            "SilcoNG آماده ۲" to "https://cdn.jsdelivr.net/gh/MatinGhanbari/v2ray-configs@main/subscription/v2ray/super-sub.txt",
            "SilcoNG آماده ۳" to "https://cdn.jsdelivr.net/gh/ebrasha/free-v2ray-public-list@main/vless_configs.txt"
        )
    }
}
