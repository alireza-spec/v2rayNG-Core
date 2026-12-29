package com.v2ray.ang.ui.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.core.SilcoCdnFronting
import com.v2ray.ang.core.SilcoIpScanner
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * CDN Fronting screen (drawer entry, same grouped-card style as the
 * WARP/Psiphon sections): enable + clean IP / front host, the front
 * domain list with real TLS scan results, the clean-IP scan, and the
 * honest Psiphon note. Every value is written through
 * [SilcoCdnFronting] and consumed on the next config build; scans run
 * on IO, are cancellable, and their last results are persisted.
 */
@Composable
fun SilcoCdnSection(
    onStatus: (String) -> Unit,
    onOpenPsiphon: () -> Unit,
    embedded: Boolean = false
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var enabled by remember { mutableStateOf(SilcoCdnFronting.enabled()) }
    var cleanIp by remember { mutableStateOf(SilcoCdnFronting.cleanIp()) }
    var frontHost by remember { mutableStateOf(SilcoCdnFronting.frontHost()) }
    var eligible by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var cdnType by remember { mutableStateOf(SilcoCdnFronting.cdnType()) }
    var transport by remember { mutableStateOf(SilcoCdnFronting.transport()) }
    var sniMode by remember { mutableStateOf(SilcoCdnFronting.sniMode()) }
    var tlsProfile by remember { mutableStateOf(SilcoCdnFronting.tlsProfile()) }
    var alpnMode by remember { mutableStateOf(SilcoCdnFronting.alpnMode()) }
    var skipCert by remember { mutableStateOf(SilcoCdnFronting.skipCert()) }
    var builtIn by remember { mutableStateOf(SilcoCdnFronting.builtInConfigs()) }
    var customRanges by remember { mutableStateOf(SilcoCdnFronting.customRanges()) }
    var userIps by remember { mutableStateOf(SilcoCdnFronting.userIps()) }
    var addIpsText by remember { mutableStateOf("") }
    var exportProfiles by remember {
        mutableStateOf<List<Pair<String, com.v2ray.ang.dto.entities.ProfileItem>>>(emptyList())
    }
    var exportGuid by remember { mutableStateOf<String?>(null) }
    var aesPassword by remember { mutableStateOf("") }
    var aesImportText by remember { mutableStateOf("") }

    var hosts by remember { mutableStateOf(SilcoCdnFronting.allHosts()) }
    var hostResults by remember { mutableStateOf(SilcoCdnFronting.hostResults()) }
    var hostScanJob by remember { mutableStateOf<Job?>(null) }
    var hostProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var addHostsText by remember { mutableStateOf("") }

    var ipHits by remember { mutableStateOf(SilcoCdnFronting.ipResults()) }
    var ipScanJob by remember { mutableStateOf<Job?>(null) }
    var ipProgress by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) }

    var scanKind by remember { mutableStateOf(SilcoIpScanner.Kind.WIREGUARD) }
    var scanPort by remember { mutableStateOf("443") }
    var scanTargets by remember { mutableStateOf("") }
    var scanHits by remember { mutableStateOf<List<SilcoIpScanner.Hit>>(emptyList()) }
    // Kind the shown hits were scanned with: applying a hit must
    // target that kind, not whatever the picker shows by tap time.
    var scanHitsKind by remember { mutableStateOf(SilcoIpScanner.Kind.WIREGUARD) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var scanProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    LaunchedEffect(transport) {
        eligible = withContext(Dispatchers.IO) { SilcoCdnFronting.eligibleCount() }
        exportProfiles = withContext(Dispatchers.IO) {
            SilcoCdnFronting.eligibleProfiles()
        }
        if (exportProfiles.none { it.first == exportGuid }) {
            exportGuid = exportProfiles.firstOrNull()?.first
        }
    }

    val ipValid = SilcoCdnFronting.isValidCleanIp(cleanIp)
    val hostValid = SilcoCdnFronting.isValidFrontHost(frontHost)
    val dirty = cleanIp.trim() != SilcoCdnFronting.cleanIp() ||
        frontHost.trim().lowercase() != SilcoCdnFronting.frontHost()

    // Working domains first (fastest first), then untested, then dead.
    val sortedHosts = remember(hosts, hostResults) {
        hosts.sortedWith(
            compareBy<String> { host ->
                val ms = hostResults[host]
                when {
                    ms != null && ms > 0 -> 0
                    ms == null -> 1
                    else -> 2
                }
            }.thenBy { hostResults[it]?.takeIf { ms -> ms > 0 } ?: Long.MAX_VALUE }
                .thenBy { it }
        )
    }
    val workingHosts = hostResults.filterValues { it > 0 }

    Column(
        Modifier.fillMaxWidth().padding(
            horizontal = if (embedded) 0.dp else 16.dp,
            vertical = if (embedded) 0.dp else 12.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ── Enable + values ──────────────────────────────────────────
        CdnCard(
            title = stringResource(R.string.silco_cdn_title),
            iconRes = R.drawable.ic_cdn_24dp
        ) {
            Text(
                stringResource(R.string.silco_cdn_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.fillMaxWidth(),
                Arrangement.SpaceBetween,
                Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.silco_cdn_enable),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        SilcoCdnFronting.setEnabled(it)
                    }
                )
            }
            eligible?.let { (can, total) ->
                Text(
                    stringResource(R.string.silco_cdn_eligible, can, total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            CdnPickerRow(
                label = stringResource(R.string.silco_cdn_type),
                value = cdnType,
                options = SilcoCdnFronting.CdnType.entries,
                optionLabel = {
                    stringResource(
                        when (it) {
                            SilcoCdnFronting.CdnType.CLOUDFLARE ->
                                R.string.silco_cdn_type_cloudflare
                            SilcoCdnFronting.CdnType.AKAMAI ->
                                R.string.silco_cdn_type_akamai
                            SilcoCdnFronting.CdnType.FASTLY ->
                                R.string.silco_cdn_type_fastly
                            SilcoCdnFronting.CdnType.CLOUDFRONT ->
                                R.string.silco_cdn_type_cloudfront
                            SilcoCdnFronting.CdnType.CUSTOM ->
                                R.string.silco_cdn_type_custom
                        }
                    )
                },
                onPick = {
                    cdnType = it
                    SilcoCdnFronting.setCdnType(it)
                    hosts = SilcoCdnFronting.allHosts(it)
                }
            )
            if (cdnType == SilcoCdnFronting.CdnType.CUSTOM) {
                OutlinedTextField(
                    value = customRanges,
                    onValueChange = {
                        customRanges = it
                        SilcoCdnFronting.setCustomRanges(it)
                    },
                    label = { Text(stringResource(R.string.silco_cdn_custom_ranges)) },
                    supportingText = {
                        Text(
                            stringResource(
                                R.string.silco_cdn_custom_ranges_hint,
                                SilcoCdnFronting.parseCidrs(customRanges).size
                            )
                        )
                    },
                    minLines = 2,
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        capitalization = KeyboardCapitalization.None
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            CdnPickerRow(
                label = stringResource(R.string.silco_cdn_transport),
                value = transport,
                options = SilcoCdnFronting.CdnTransport.entries,
                optionLabel = {
                    stringResource(
                        when (it) {
                            SilcoCdnFronting.CdnTransport.TLS ->
                                R.string.silco_cdn_transport_tls
                            SilcoCdnFronting.CdnTransport.HTTP ->
                                R.string.silco_cdn_transport_http
                        }
                    )
                },
                onPick = {
                    transport = it
                    SilcoCdnFronting.setTransport(it)
                }
            )
            Text(
                stringResource(R.string.silco_cdn_transport_quic_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (transport == SilcoCdnFronting.CdnTransport.TLS) {
                CdnPickerRow(
                    label = stringResource(R.string.silco_cdn_sni_mode),
                    value = sniMode,
                    options = SilcoCdnFronting.SniMode.entries,
                    optionLabel = {
                        stringResource(
                            when (it) {
                                SilcoCdnFronting.SniMode.PRESERVE ->
                                    R.string.silco_cdn_sni_preserve
                                SilcoCdnFronting.SniMode.FRONT_HOST ->
                                    R.string.silco_cdn_sni_front
                                SilcoCdnFronting.SniMode.NO_SNI ->
                                    R.string.silco_cdn_sni_none
                            }
                        )
                    },
                    onPick = {
                        sniMode = it
                        SilcoCdnFronting.setSniMode(it)
                    }
                )
                if (sniMode == SilcoCdnFronting.SniMode.NO_SNI) {
                    Text(
                        stringResource(R.string.silco_cdn_sni_none_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                CdnPickerRow(
                    label = stringResource(R.string.silco_cdn_tls_profile),
                    value = tlsProfile,
                    options = SilcoCdnFronting.TlsProfile.entries,
                    optionLabel = {
                        stringResource(
                            when (it) {
                                SilcoCdnFronting.TlsProfile.DEFAULT ->
                                    R.string.silco_cdn_tls_default
                                SilcoCdnFronting.TlsProfile.CHROME ->
                                    R.string.silco_cdn_tls_chrome
                                SilcoCdnFronting.TlsProfile.FIREFOX ->
                                    R.string.silco_cdn_tls_firefox
                                SilcoCdnFronting.TlsProfile.SAFARI ->
                                    R.string.silco_cdn_tls_safari
                                SilcoCdnFronting.TlsProfile.IOS ->
                                    R.string.silco_cdn_tls_ios
                                SilcoCdnFronting.TlsProfile.ANDROID ->
                                    R.string.silco_cdn_tls_android
                                SilcoCdnFronting.TlsProfile.EDGE ->
                                    R.string.silco_cdn_tls_edge
                                SilcoCdnFronting.TlsProfile.RANDOM ->
                                    R.string.silco_cdn_tls_random
                            }
                        )
                    },
                    onPick = {
                        tlsProfile = it
                        SilcoCdnFronting.setTlsProfile(it)
                    }
                )
                CdnPickerRow(
                    label = stringResource(R.string.silco_cdn_alpn),
                    value = alpnMode,
                    options = SilcoCdnFronting.AlpnMode.entries,
                    optionLabel = {
                        stringResource(
                            when (it) {
                                SilcoCdnFronting.AlpnMode.DEFAULT ->
                                    R.string.silco_cdn_alpn_default
                                SilcoCdnFronting.AlpnMode.H2 ->
                                    R.string.silco_cdn_alpn_h2
                                SilcoCdnFronting.AlpnMode.HTTP11 ->
                                    R.string.silco_cdn_alpn_http11
                                SilcoCdnFronting.AlpnMode.H2_HTTP11 ->
                                    R.string.silco_cdn_alpn_h2_http11
                            }
                        )
                    },
                    onPick = {
                        alpnMode = it
                        SilcoCdnFronting.setAlpnMode(it)
                    }
                )
                Row(
                    Modifier.fillMaxWidth(),
                    Arrangement.SpaceBetween,
                    Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.silco_cdn_skip_cert),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = skipCert,
                        onCheckedChange = {
                            skipCert = it
                            SilcoCdnFronting.setSkipCert(it)
                        }
                    )
                }
                if (skipCert) {
                    Text(
                        stringResource(R.string.silco_cdn_skip_cert_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                Arrangement.SpaceBetween,
                Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.silco_cdn_builtin),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = builtIn,
                    onCheckedChange = {
                        builtIn = it
                        SilcoCdnFronting.setBuiltInConfigs(it)
                        hosts = SilcoCdnFronting.allHosts()
                    }
                )
            }
            Text(
                stringResource(R.string.silco_cdn_builtin_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = cleanIp,
                onValueChange = { cleanIp = it },
                label = { Text(stringResource(R.string.silco_cdn_clean_ip)) },
                supportingText = {
                    Text(
                        if (ipValid) stringResource(R.string.silco_cdn_clean_ip_hint)
                        else stringResource(R.string.silco_cdn_invalid_ip)
                    )
                },
                isError = !ipValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = frontHost,
                onValueChange = { frontHost = it },
                label = { Text(stringResource(R.string.silco_cdn_front_host)) },
                supportingText = {
                    Text(
                        if (hostValid) stringResource(R.string.silco_cdn_front_host_hint)
                        else stringResource(R.string.silco_cdn_invalid_host)
                    )
                },
                isError = !hostValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    SilcoCdnFronting.setCleanIp(cleanIp)
                    SilcoCdnFronting.setFrontHost(frontHost)
                    cleanIp = SilcoCdnFronting.cleanIp()
                    frontHost = SilcoCdnFronting.frontHost()
                    onStatus(context.getString(R.string.silco_cdn_saved))
                },
                enabled = ipValid && hostValid && dirty,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.silco_cdn_save)) }
            Text(
                stringResource(R.string.silco_cdn_apply_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ── Front domains ────────────────────────────────────────────
        CdnCard(
            title = stringResource(R.string.silco_cdn_hosts_title),
            iconRes = R.drawable.ic_globe_24dp
        ) {
            Text(
                stringResource(R.string.silco_cdn_hosts_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (workingHosts.isNotEmpty()) {
                val best = workingHosts.minByOrNull { it.value }!!
                Text(
                    stringResource(
                        R.string.silco_cdn_hosts_summary,
                        workingHosts.size, hosts.size, best.key, best.value
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            } else if (hostResults.isNotEmpty() && hostScanJob == null) {
                Text(
                    stringResource(R.string.silco_cdn_hosts_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (hostScanJob == null) {
                Button(
                    onClick = {
                        hostProgress = 0 to hosts.size
                        hostScanJob = scope.launch {
                            try {
                                val results = SilcoCdnFronting.scanFrontHosts(
                                    hosts, cdnType, transport
                                ) { done, total, partial ->
                                    hostProgress = done to total
                                    hostResults = partial
                                }
                                hostResults = results
                                SilcoCdnFronting.saveHostResults(results)
                                val ok = results.filterValues { it > 0 }
                                if (ok.isNotEmpty()) {
                                    // V2rayAG picks the fastest working host
                                    // as the front host after a scan.
                                    val best = ok.minByOrNull { it.value }!!.key
                                    SilcoCdnFronting.setFrontHost(best)
                                    frontHost = best
                                }
                            } catch (e: CancellationException) {
                                // Keep and persist whatever already landed.
                                SilcoCdnFronting.saveHostResults(hostResults)
                                throw e
                            } finally {
                                hostScanJob = null
                                hostProgress = null
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.silco_cdn_scan_hosts)) }
            } else {
                ScanProgressRow(
                    text = hostProgress?.let {
                        stringResource(R.string.silco_cdn_scanning, it.first, it.second)
                    } ?: "",
                    onStop = { hostScanJob?.cancel() }
                )
            }
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 360.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            ) {
                items(sortedHosts, key = { it }) { host ->
                    val ms = hostResults[host]
                    val selected = frontHost.trim().lowercase() == host
                    Row(
                        Modifier.fillMaxWidth()
                            .background(
                                if (selected) MaterialTheme.colorScheme.secondaryContainer
                                else Color.Transparent
                            )
                            .clickable {
                                SilcoCdnFronting.setFrontHost(host)
                                frontHost = host
                                onStatus(context.getString(R.string.silco_cdn_selected_front, host))
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selected) {
                            Icon(
                                painterResource(R.drawable.ic_action_done),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            host,
                            style = if (selected) MaterialTheme.typography.titleSmall
                            else MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            when {
                                ms != null && ms > 0 ->
                                    stringResource(R.string.silco_cdn_host_ms, ms)
                                ms != null -> stringResource(R.string.silco_cdn_host_fail)
                                else -> stringResource(R.string.silco_cdn_host_untested)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                ms != null && ms > 0 -> MaterialTheme.colorScheme.secondary
                                ms != null -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
            OutlinedTextField(
                value = addHostsText,
                onValueChange = { addHostsText = it },
                label = { Text(stringResource(R.string.silco_cdn_add_hosts)) },
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val added = SilcoCdnFronting.addUserHosts(addHostsText)
                        hosts = SilcoCdnFronting.allHosts()
                        addHostsText = ""
                        onStatus(context.getString(R.string.silco_cdn_added, added))
                    },
                    enabled = addHostsText.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.silco_cdn_add)) }
                OutlinedButton(
                    onClick = {
                        SilcoCdnFronting.setFrontHost("")
                        frontHost = ""
                    },
                    enabled = frontHost.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.silco_cdn_clear_front)) }
            }
        }

        // ── Clean IPs ────────────────────────────────────────────────
        CdnCard(
            title = stringResource(R.string.silco_cdn_ips_title),
            iconRes = R.drawable.ic_scan_24dp
        ) {
            Text(
                stringResource(R.string.silco_cdn_ips_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (ipScanJob == null) {
                Button(
                    onClick = {
                        ipProgress = Triple(1, 0, 200)
                        ipScanJob = scope.launch {
                            try {
                                val hits = SilcoCdnFronting.scanCleanIps(
                                    type = cdnType, transport = transport
                                ) { stage, done, total, ranked ->
                                    ipProgress = Triple(stage, done, total)
                                    if (ranked.isNotEmpty()) ipHits = ranked
                                }
                                ipHits = hits
                                SilcoCdnFronting.saveIpResults(hits)
                                if (hits.isEmpty()) onStatus(context.getString(R.string.silco_cdn_ips_none))
                            } catch (e: CancellationException) {
                                if (ipHits.isNotEmpty()) {
                                    SilcoCdnFronting.saveIpResults(ipHits)
                                }
                                throw e
                            } finally {
                                ipScanJob = null
                                ipProgress = null
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.silco_cdn_scan_ips)) }
            } else {
                ScanProgressRow(
                    text = ipProgress?.let { (stage, done, total) ->
                        stringResource(
                            when (stage) {
                                1 -> R.string.silco_cdn_scan_stage1
                                2 -> R.string.silco_cdn_scan_stage2
                                else -> R.string.silco_cdn_scan_stage3
                            },
                            done, total
                        )
                    } ?: "",
                    onStop = { ipScanJob?.cancel() }
                )
            }
            if (ipHits.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                ) {
                    ipHits.take(12).forEach { hit ->
                        val selected = cleanIp.trim() == hit.ip
                        val answered = stringResource(
                            R.string.silco_cdn_ip_answered, hit.ok, hit.tries
                        )
                        Row(
                            Modifier.fillMaxWidth()
                                .background(
                                    if (selected) MaterialTheme.colorScheme.secondaryContainer
                                    else Color.Transparent
                                )
                                .clickable {
                                    SilcoCdnFronting.setCleanIp(hit.ip)
                                    cleanIp = hit.ip
                                    onStatus(context.getString(R.string.silco_cdn_selected_ip, hit.ip))
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (selected) {
                                Icon(
                                    painterResource(R.drawable.ic_action_done),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    hit.ip,
                                    style = if (selected) MaterialTheme.typography.titleSmall
                                    else MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    buildString {
                                        append(hit.cdn)
                                        if (hit.colo.isNotEmpty()) append(" ").append(hit.colo)
                                        append(" · ")
                                        append(answered)
                                        hit.mbps?.let {
                                            append(" · ")
                                            append("%.1f Mbps".format(it))
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                stringResource(R.string.silco_cdn_host_ms, hit.ms),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = {
                    SilcoCdnFronting.setCleanIp("")
                    cleanIp = ""
                },
                enabled = cleanIp.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.silco_cdn_clear_ip)) }
            Text(
                stringResource(R.string.silco_cdn_saved_ips),
                style = MaterialTheme.typography.titleSmall
            )
            if (userIps.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                ) {
                    userIps.forEach { ip ->
                        val selected = cleanIp.trim() == ip
                        Row(
                            Modifier.fillMaxWidth()
                                .background(
                                    if (selected) MaterialTheme.colorScheme.secondaryContainer
                                    else Color.Transparent
                                )
                                .clickable {
                                    SilcoCdnFronting.setCleanIp(ip)
                                    cleanIp = ip
                                    onStatus(
                                        context.getString(
                                            R.string.silco_cdn_selected_ip, ip
                                        )
                                    )
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                ip,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            if (selected) {
                                Icon(
                                    painterResource(R.drawable.ic_action_done),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = addIpsText,
                onValueChange = { addIpsText = it },
                label = { Text(stringResource(R.string.silco_cdn_add_ips)) },
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val added = SilcoCdnFronting.addUserIps(addIpsText)
                        userIps = SilcoCdnFronting.userIps()
                        addIpsText = ""
                        onStatus(context.getString(R.string.silco_cdn_added_ips, added))
                    },
                    enabled = addIpsText.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.silco_cdn_add)) }
                OutlinedButton(
                    onClick = {
                        SilcoCdnFronting.clearUserIps()
                        userIps = emptyList()
                    },
                    enabled = userIps.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.silco_cdn_clear_saved_ips)) }
            }
        }

        // ── IP scanner: WireGuard / MASQUE / custom port ─────────────
        CdnCard(
            title = stringResource(R.string.silco_scan_title),
            iconRes = R.drawable.ic_scan_24dp
        ) {
            Text(
                stringResource(R.string.silco_scan_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            CdnPickerRow(
                label = stringResource(R.string.silco_scan_kind),
                value = scanKind,
                options = SilcoIpScanner.Kind.entries,
                optionLabel = {
                    stringResource(
                        when (it) {
                            SilcoIpScanner.Kind.WIREGUARD -> R.string.silco_scan_wg
                            SilcoIpScanner.Kind.MASQUE -> R.string.silco_scan_masque
                            SilcoIpScanner.Kind.CUSTOM_PORT -> R.string.silco_scan_custom
                        }
                    )
                },
                onPick = { scanKind = it; scanHits = emptyList() }
            )
            // Custom port must be 1..65535: 0 / 99999 / empty used
            // to silently scan 443 or an invalid port.
            val scanPortValid = scanKind != SilcoIpScanner.Kind.CUSTOM_PORT ||
                (scanPort.toIntOrNull() ?: 0) in 1..65535
            if (scanKind == SilcoIpScanner.Kind.CUSTOM_PORT) {
                OutlinedTextField(
                    value = scanPort,
                    enabled = scanJob == null,
                    onValueChange = { scanPort = it.filter { c -> c.isDigit() }.take(5) },
                    label = { Text(stringResource(R.string.silco_scan_port)) },
                    isError = !scanPortValid,
                    supportingText = if (!scanPortValid) {
                        {
                            Text(
                                stringResource(
                                    R.string.silco_tool_invalid_port,
                                    scanPort.ifBlank { "0" }
                                )
                            )
                        }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = scanTargets,
                enabled = scanJob == null,
                onValueChange = { scanTargets = it },
                label = { Text(stringResource(R.string.silco_scan_targets)) },
                supportingText = { Text(stringResource(R.string.silco_scan_targets_hint)) },
                minLines = 1,
                maxLines = 3,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            if (scanKind != SilcoIpScanner.Kind.CUSTOM_PORT &&
                SilcoIpScanner.selectedGuidFor(scanKind) == null
            ) {
                Text(
                    stringResource(
                        if (scanKind == SilcoIpScanner.Kind.WIREGUARD)
                            R.string.silco_scan_need_wg
                        else R.string.silco_scan_masque_tls_note
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            if (scanJob == null) {
                Button(
                    onClick = {
                        val port = scanPort.toIntOrNull() ?: 0
                        if (scanKind == SilcoIpScanner.Kind.CUSTOM_PORT &&
                            port !in 1..65535
                        ) {
                            onStatus(
                                context.getString(
                                    R.string.silco_tool_invalid_port,
                                    scanPort.ifBlank { "0" }
                                )
                            )
                            return@Button
                        }
                        scanHits = emptyList()
                        val kindAtStart = scanKind
                        val targetsAtStart = scanTargets
                        scanHitsKind = kindAtStart
                        scanJob = scope.launch {
                            var scanFailed = false
                            try {
                                val hits = SilcoIpScanner.scan(
                                    context, kindAtStart, port, targetsAtStart,
                                    onError = {
                                        scanFailed = true
                                        onStatus(context.getString(it.stringRes))
                                    }
                                ) { done, total, ranked ->
                                    scanProgress = done to total
                                    scanHits = ranked
                                }
                                scanHits = hits
                                // An error already explained itself; the
                                // generic "none" must not overwrite it.
                                if (hits.isEmpty() && !scanFailed) {
                                    onStatus(context.getString(R.string.silco_scan_none))
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } finally {
                                scanJob = null
                                scanProgress = null
                            }
                        }
                    },
                    enabled = scanPortValid &&
                        (scanKind != SilcoIpScanner.Kind.WIREGUARD ||
                            SilcoIpScanner.selectedGuidFor(scanKind) != null),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.silco_scan_run)) }
            } else {
                ScanProgressRow(
                    text = scanProgress?.let { (done, total) ->
                        stringResource(R.string.silco_cdn_scanning, done, total)
                    } ?: "",
                    onStop = { scanJob?.cancel() }
                )
            }
            if (scanHits.isNotEmpty()) {
                Text(
                    stringResource(R.string.silco_scan_tap_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                ) {
                    scanHits.take(15).forEach { hit ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    if (SilcoIpScanner.applyToSelected(scanHitsKind, hit.ip)) {
                                        onStatus(
                                            context.getString(
                                                R.string.silco_scan_applied, hit.ip
                                            )
                                        )
                                    } else {
                                        Utils.setClipboard(context, hit.copyText)
                                        onStatus(
                                            context.getString(R.string.silco_tool_copied)
                                        )
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(hit.ip, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    stringResource(
                                        if (hit.verified) R.string.silco_scan_verified
                                        else R.string.silco_scan_tls_only
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                stringResource(R.string.silco_cdn_host_ms, hit.ms),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }
        }

        // ── Export Raw / AES, add to list ────────────────────────────
        CdnCard(
            title = stringResource(R.string.silco_cdn_export_title),
            iconRes = R.drawable.ic_share_24dp
        ) {
            Text(
                stringResource(R.string.silco_cdn_export_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val exportProfile = exportProfiles.firstOrNull { it.first == exportGuid }?.second
            if (exportProfiles.isEmpty()) {
                Text(
                    stringResource(R.string.silco_cdn_export_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                CdnPickerRow(
                    label = stringResource(R.string.silco_cdn_export_config),
                    value = exportGuid.orEmpty(),
                    options = exportProfiles.map { it.first },
                    optionLabel = { guid ->
                        exportProfiles.firstOrNull { it.first == guid }
                            ?.second?.remarks.orEmpty()
                    },
                    onPick = { exportGuid = it }
                )
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val uri = exportProfile?.let { SilcoCdnFronting.exportUri(it) }
                        if (uri != null) {
                            Utils.setClipboard(context, uri)
                            onStatus(context.getString(R.string.silco_cdn_export_copied))
                        } else {
                            onStatus(context.getString(R.string.silco_cdn_export_failed))
                        }
                    },
                    enabled = exportProfile != null,
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.silco_cdn_export_raw)) }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val added = withContext(Dispatchers.IO) {
                                exportProfile?.let {
                                    SilcoCdnFronting.addFrontedToList(it)
                                }
                            }
                            onStatus(
                                context.getString(
                                    if (!added.isNullOrEmpty()) R.string.silco_cdn_export_added
                                    else R.string.silco_cdn_export_failed
                                )
                            )
                        }
                    },
                    enabled = exportProfile != null,
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.silco_cdn_export_add_list)) }
            }
            OutlinedTextField(
                value = aesPassword,
                onValueChange = { aesPassword = it },
                label = { Text(stringResource(R.string.silco_cdn_aes_password)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                onClick = {
                    val uri = exportProfile?.let { SilcoCdnFronting.exportUri(it) }
                    if (uri != null && aesPassword.isNotEmpty()) {
                        scope.launch {
                            val payload = withContext(Dispatchers.IO) {
                                SilcoCdnFronting.aesEncrypt(uri, aesPassword)
                            }
                            Utils.setClipboard(context, payload)
                            onStatus(context.getString(R.string.silco_cdn_aes_copied))
                        }
                    } else {
                        onStatus(context.getString(R.string.silco_cdn_aes_need_password))
                    }
                },
                enabled = exportProfile != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.silco_cdn_export_aes)) }
            Text(
                stringResource(R.string.silco_cdn_aes_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = aesImportText,
                onValueChange = { aesImportText = it },
                label = { Text(stringResource(R.string.silco_cdn_aes_import)) },
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val count = withContext(Dispatchers.IO) {
                            val plain = SilcoCdnFronting.aesDecrypt(
                                aesImportText, aesPassword
                            )
                            if (plain == null) 0
                            else AngConfigManager.importBatchConfig(plain, "", true).first
                        }
                        if (count > 0) {
                            aesImportText = ""
                            onStatus(context.getString(R.string.silco_cdn_aes_imported))
                        } else {
                            onStatus(context.getString(R.string.silco_cdn_aes_import_failed))
                        }
                    }
                },
                enabled = aesImportText.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.silco_cdn_aes_import_button)) }
        }

        // ── Psiphon (honest note) ────────────────────────────────────
        if (!embedded) CdnCard(
            title = stringResource(R.string.silco_cdn_psiphon_title),
            iconRes = R.drawable.ic_psiphon_logo
        ) {
            Text(
                stringResource(R.string.silco_cdn_psiphon_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onOpenPsiphon,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.silco_cdn_open_psiphon)) }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/** Label + value button opening a list picker (same shape as the
 *  Psiphon/WARP settings picker). */
@Composable
private fun <T> CdnPickerRow(
    label: String,
    value: T,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    onPick: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        Arrangement.SpaceBetween,
        Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f)
        )
        OutlinedButton(onClick = { open = true }) {
            Text(optionLabel(value))
        }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(options) { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { onPick(option); open = false }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                optionLabel(option),
                                style = if (option == value) {
                                    MaterialTheme.typography.titleMedium
                                } else {
                                    MaterialTheme.typography.bodyLarge
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) {
                    Text(stringResource(R.string.silco_cancel))
                }
            }
        )
    }
}

@Composable
private fun CdnCard(title: String, iconRes: Int, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                RoundedCornerShape(20.dp)
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        content()
    }
}

@Composable
private fun ScanProgressRow(text: String, onStop: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onStop) {
            Text(stringResource(R.string.silco_cdn_stop))
        }
    }
}
