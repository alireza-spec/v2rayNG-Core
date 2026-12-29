package com.v2ray.ang.ui.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.core.PsiphonManager
import com.v2ray.ang.core.SilcoLaneSettings
import com.v2ray.ang.ui.mobile.compose.FlagImage
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Rich Psiphon / WARP settings sections, shown inside their SilcoExtras
 * screens. Every control writes MMKV through [SilcoLaneSettings] and is
 * consumed on the next connect.
 */

/**
 * One settings section as a collapsible card, grouped like the Tools
 * ToolGroup: bold header row, rotating chevron, animated expand. Every
 * section starts closed; all controls stay inside, nothing is dropped.
 */
@Composable
private fun SectionCard(
    title: String,
    initiallyExpanded: Boolean = false,
    content: @Composable () -> Unit
) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    val chevron by animateFloatAsState(
        if (expanded) 180f else 0f, label = "laneSectionChevron"
    )
    Column(
        Modifier.fillMaxWidth().padding(bottom = 12.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                RoundedCornerShape(20.dp)
            )
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            Icon(
                painterResource(R.drawable.ic_expand_more_24dp),
                contentDescription = null,
                modifier = Modifier.size(24.dp).rotate(chevron),
                tint = MaterialTheme.colorScheme.secondary
            )
        }
        AnimatedVisibility(expanded) {
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) { content() }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        // Label takes only the space the switch leaves, ellipsised, so a
        // long label can never run under or push out the switch.
        Text(
            label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp)
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Button showing the current value; tapping opens a list picker. */
@Composable
private fun <T> PickerRow(
    label: String,
    value: T,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    flagCode: ((T) -> String?)? = null,
    onPick: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        // Label and button share the row by weight/cap, both ellipsised on
        // one line: a long value (region, transport) shrinks inside its
        // button instead of overlapping the label or widening the row.
        Text(
            label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp)
        )
        OutlinedButton(
            onClick = { open = true },
            modifier = Modifier.widthIn(max = 190.dp)
        ) {
            flagCode?.invoke(value)?.let { FlagImage(it); Spacer(Modifier.width(8.dp)) }
            Text(
                optionLabel(value),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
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
                            flagCode?.invoke(option)?.let { FlagImage(it, 20.dp); Spacer(Modifier.width(10.dp)) }
                            Text(
                                optionLabel(option),
                                style = if (option == value) MaterialTheme.typography.titleMedium
                                else MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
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
private fun NumberField(label: String, initial: Int, onValue: (Int) -> Unit) {
    var text by remember(initial) { mutableStateOf(initial.toString()) }
    // Collapsing the section removes the field without a focus-loss
    // event; commit a valid typed value on dispose so it is not lost.
    DisposableEffect(Unit) {
        onDispose { text.toIntOrNull()?.let { if (it != initial) onValue(it) } }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.filter { c -> c.isDigit() }.take(6) },
        modifier = Modifier.fillMaxWidth()
            .onFocusChanged { focus ->
                if (!focus.isFocused) {
                    // Commit once, on leaving the field: per-keystroke
                    // commits persisted partial values (port "1" on the
                    // way to "10818") and clearing kept the old value
                    // with no sign. Empty reverts to the stored value.
                    val parsed = text.toIntOrNull()
                    if (parsed != null) onValue(parsed) else text = initial.toString()
                }
            },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true
    )
}

@Composable
private fun TextSettingField(
    label: String,
    initial: String,
    password: Boolean = false,
    onValue: (String) -> Unit
) {
    var text by remember(initial) { mutableStateOf(initial) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onValue(it) },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation()
        else androidx.compose.ui.text.input.VisualTransformation.None,
        modifier = Modifier.fillMaxWidth()
    )
}

// ── Psiphon ──────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PsiphonSettingsSection(onStatus: (String) -> Unit = {}) {
    var wild by remember { mutableStateOf(SilcoLaneSettings.psiWild()) }
    var psiMode by remember { mutableStateOf(SilcoLaneSettings.psiMode()) }
    var protocolMode by remember { mutableStateOf(SilcoLaneSettings.psiProtocolMode()) }
    var cdnCarriers by remember { mutableStateOf(SilcoLaneSettings.psiCdnCarriers()) }
    var lanSharing by remember { mutableStateOf(SilcoLaneSettings.psiLanSharing()) }
    var region by remember { mutableStateOf(SilcoLaneSettings.psiRegion()) }
    var chain by remember { mutableStateOf(SilcoLaneSettings.psiChain()) }
    var transport by remember { mutableStateOf(SilcoLaneSettings.psiTransport()) }
    var inproxy by remember { mutableStateOf(SilcoLaneSettings.psiInproxy()) }
    var share by remember { mutableStateOf(SilcoLaneSettings.psiShare()) }
    var fragment by remember { mutableStateOf(SilcoLaneSettings.psiFragment()) }
    val liveRegions by PsiphonManager.regions.collectAsState()

    // One Column flow: siblings must stack vertically, never
    // overlap (the Save button sat on the CDN card in v1.0.5).
    Column(Modifier.fillMaxWidth()) {
    Note(stringResource(R.string.silco_set_apply_note))

    SectionCard(
        stringResource(R.string.silco_set_section_connection),
        initiallyExpanded = false
    ) {
        // MahsaNG order: mode, country, protocol, aggressive.
        Text(
            stringResource(R.string.silco_psi_mode_label),
            style = MaterialTheme.typography.titleSmall
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SilcoLaneSettings.PsiMode.entries.forEach { mode ->
                FilterChip(
                    selected = psiMode == mode,
                    onClick = {
                        psiMode = mode
                        SilcoLaneSettings.setPsiMode(mode)
                        chain = SilcoLaneSettings.psiChain()
                    },
                    label = {
                        Text(
                            stringResource(
                                when (mode) {
                                    SilcoLaneSettings.PsiMode.VPN ->
                                        R.string.silco_psi_mode_vpn
                                    SilcoLaneSettings.PsiMode.PROXY ->
                                        R.string.silco_psi_mode_proxy
                                    SilcoLaneSettings.PsiMode.CHAIN ->
                                        R.string.silco_psi_mode_chain
                                }
                            ),
                            maxLines = 1
                        )
                    }
                )
            }
        }
        Note(
            stringResource(
                when (psiMode) {
                    SilcoLaneSettings.PsiMode.VPN -> R.string.silco_psi_mode_vpn_desc
                    SilcoLaneSettings.PsiMode.PROXY -> R.string.silco_psi_mode_proxy_desc
                    SilcoLaneSettings.PsiMode.CHAIN -> R.string.silco_psi_mode_chain_desc
                }
            )
        )
        Text(
            stringResource(R.string.silco_psi_protocol_mode),
            style = MaterialTheme.typography.titleSmall
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SilcoLaneSettings.PsiProtocolMode.entries.forEach { mode ->
                FilterChip(
                    selected = protocolMode == mode,
                    onClick = {
                        protocolMode = mode
                        SilcoLaneSettings.setPsiProtocolMode(mode)
                    },
                    label = {
                        Text(
                            stringResource(
                                when (mode) {
                                    SilcoLaneSettings.PsiProtocolMode.AUTO ->
                                        R.string.silco_psi_mode_auto
                                    SilcoLaneSettings.PsiProtocolMode.NORMAL ->
                                        R.string.silco_psi_mode_normal
                                    SilcoLaneSettings.PsiProtocolMode.CONDUIT ->
                                        R.string.silco_psi_mode_conduit
                                    SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING ->
                                        R.string.silco_psi_mode_cdn_fronting
                                }
                            ),
                            maxLines = 1
                        )
                    }
                )
            }
        }
        SwitchRow(stringResource(R.string.silco_psi_aggressive), wild) {
            wild = it; SilcoLaneSettings.setPsiWild(it)
        }
        Note(stringResource(R.string.silco_psi_wild_desc))
        Note(
            stringResource(
                when (protocolMode) {
                    SilcoLaneSettings.PsiProtocolMode.AUTO ->
                        R.string.silco_psi_mode_auto_desc
                    SilcoLaneSettings.PsiProtocolMode.NORMAL ->
                        R.string.silco_psi_mode_normal_desc
                    SilcoLaneSettings.PsiProtocolMode.CONDUIT ->
                        R.string.silco_psi_mode_conduit_desc
                    SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING ->
                        R.string.silco_psi_mode_cdn_fronting_desc
                }
            )
        )
        if (protocolMode == SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING) {
            Text(
                stringResource(R.string.silco_psi_cdn_protocols),
                style = MaterialTheme.typography.titleSmall
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SilcoLaneSettings.PsiCdnTransport.TLS,
                    SilcoLaneSettings.PsiCdnTransport.HTTP,
                    SilcoLaneSettings.PsiCdnTransport.QUIC
                ).forEach { carrier ->
                    FilterChip(
                        selected = carrier in cdnCarriers,
                        onClick = {
                            val next = if (carrier in cdnCarriers) {
                                cdnCarriers - carrier
                            } else cdnCarriers + carrier
                            if (next.isNotEmpty()) {
                                cdnCarriers = next
                                SilcoLaneSettings.setPsiCdnCarriers(next)
                            }
                        },
                        label = {
                            Text(
                                stringResource(
                                    when (carrier) {
                                        SilcoLaneSettings.PsiCdnTransport.HTTP ->
                                            R.string.silco_psi_cdn_transport_http
                                        SilcoLaneSettings.PsiCdnTransport.QUIC ->
                                            R.string.silco_psi_cdn_transport_quic
                                        else ->
                                            R.string.silco_psi_cdn_transport_tls
                                    }
                                ),
                                maxLines = 1
                            )
                        }
                    )
                }
            }
            Note(stringResource(R.string.silco_psi_cdn_carriers_desc))
        }
        val regionOptions = remember(liveRegions) {
            val known = SilcoLaneSettings.REGIONS.map { it.first }
            listOf("") + (liveRegions.filter { it !in known } + known)
        }
        PickerRow(
            label = stringResource(R.string.silco_psi_region),
            value = region,
            options = regionOptions,
            optionLabel = { code ->
                when {
                    code.isEmpty() -> stringResource(R.string.silco_psi_region_auto)
                    code in liveRegions ->
                        "${SilcoLaneSettings.regionName(code)} ($code) • " +
                            stringResource(R.string.silco_psi_region_available)
                    else -> "${SilcoLaneSettings.regionName(code)} ($code)"
                }
            },
            flagCode = { it.ifEmpty { null } },
            onPick = { region = it; SilcoLaneSettings.setPsiRegion(it) }
        )
        PickerRow(
            label = stringResource(R.string.silco_psi_chain),
            value = chain,
            options = listOf(
                SilcoLaneSettings.ChainMode.ONLY,
                SilcoLaneSettings.ChainMode.BEFORE
            ),
            optionLabel = {
                stringResource(
                    when (it) {
                        SilcoLaneSettings.ChainMode.BEFORE -> R.string.silco_psi_chain_before
                        else -> R.string.silco_psi_chain_only
                    }
                )
            },
            onPick = { chain = it; SilcoLaneSettings.setPsiChain(it) }
        )
        if (chain == SilcoLaneSettings.ChainMode.BEFORE) {
            Note(stringResource(R.string.silco_psi_chain_before_desc))
            val target = remember(chain) { SilcoLaneSettings.psiChainTarget() }
            Note(
                if (target != null) stringResource(R.string.silco_chain_target, target)
                else stringResource(R.string.silco_chain_target_none)
            )
        }
        Note(stringResource(R.string.silco_psi_chain_after_note))
    }

    SectionCard(stringResource(R.string.silco_set_section_transport)) {
        if (protocolMode != SilcoLaneSettings.PsiProtocolMode.AUTO) {
            // Pinned family overrides the preset; showing a live
            // picker here would promise control it does not have.
            Note(stringResource(R.string.silco_psi_transport_pinned_note))
        }
        PickerRow(
            label = stringResource(R.string.silco_psi_transport),
            value = transport,
            options = SilcoLaneSettings.PsiTransport.entries,
            optionLabel = {
                stringResource(
                    when (it) {
                        SilcoLaneSettings.PsiTransport.AUTO_DIRECT -> R.string.silco_psi_transport_auto_direct
                        SilcoLaneSettings.PsiTransport.AUTO_ALL -> R.string.silco_psi_transport_auto_all
                        SilcoLaneSettings.PsiTransport.DIRECT -> R.string.silco_psi_transport_direct
                        SilcoLaneSettings.PsiTransport.QUIC -> R.string.silco_psi_transport_quic
                        SilcoLaneSettings.PsiTransport.MEEK_FRONTED -> R.string.silco_psi_transport_meek_fronted
                        SilcoLaneSettings.PsiTransport.MEEK_UNFRONTED -> R.string.silco_psi_transport_meek_unfronted
                        SilcoLaneSettings.PsiTransport.SHADOWSOCKS -> R.string.silco_psi_transport_shadowsocks
                        SilcoLaneSettings.PsiTransport.CONJURE -> R.string.silco_psi_transport_conjure
                        SilcoLaneSettings.PsiTransport.CUSTOM -> R.string.silco_psi_transport_custom
                    }
                )
            },
            onPick = { transport = it; SilcoLaneSettings.setPsiTransport(it) }
        )
        if (transport == SilcoLaneSettings.PsiTransport.CUSTOM) {
            TextSettingField(
                stringResource(R.string.silco_psi_custom_protocols),
                SilcoLaneSettings.psiCustomProtocols()
            ) { SilcoLaneSettings.setPsiCustomProtocols(it) }
            Note(SilcoLaneSettings.KNOWN_PROTOCOLS.joinToString(", "))
        }
    }

    SectionCard(stringResource(R.string.silco_set_section_inproxy)) {
        SwitchRow(stringResource(R.string.silco_psi_inproxy), inproxy) {
            inproxy = it; SilcoLaneSettings.setPsiInproxy(it)
        }
        Note(stringResource(R.string.silco_psi_inproxy_desc))
        if (inproxy ||
            protocolMode == SilcoLaneSettings.PsiProtocolMode.CONDUIT
        ) {
            TextSettingField(
                stringResource(R.string.silco_psi_inproxy_ids),
                SilcoLaneSettings.psiInproxyIds()
            ) { SilcoLaneSettings.setPsiInproxyIds(it) }
            Note(stringResource(R.string.silco_psi_inproxy_ids_desc))
        }
        SwitchRow(stringResource(R.string.silco_psi_share), share) {
            share = it; SilcoLaneSettings.setPsiShare(it)
        }
        Note(stringResource(R.string.silco_psi_share_desc))
        if (share) {
            NumberField(stringResource(R.string.silco_psi_share_max), SilcoLaneSettings.psiShareMaxClients()) {
                SilcoLaneSettings.setPsiShareMaxClients(it)
            }
            NumberField(stringResource(R.string.silco_psi_share_up), SilcoLaneSettings.psiShareUpKbps()) {
                SilcoLaneSettings.setPsiShareUpKbps(it)
            }
            NumberField(stringResource(R.string.silco_psi_share_down), SilcoLaneSettings.psiShareDownKbps()) {
                SilcoLaneSettings.setPsiShareDownKbps(it)
            }
            TextSettingField(
                stringResource(R.string.silco_psi_share_ids),
                SilcoLaneSettings.psiShareIds()
            ) { SilcoLaneSettings.setPsiShareIds(it) }
        }
    }

    SectionCard(stringResource(R.string.silco_set_section_fragment)) {
        SwitchRow(stringResource(R.string.silco_psi_fragment), fragment) {
            fragment = it; SilcoLaneSettings.setPsiFragment(it)
        }
        Note(stringResource(R.string.silco_psi_fragment_desc))
        if (fragment) {
            NumberField(stringResource(R.string.silco_psi_frag_min_write), SilcoLaneSettings.psiFragMinWrite()) {
                SilcoLaneSettings.setPsiFragMinWrite(it)
            }
            NumberField(stringResource(R.string.silco_psi_frag_max_write), SilcoLaneSettings.psiFragMaxWrite()) {
                SilcoLaneSettings.setPsiFragMaxWrite(it)
            }
            NumberField(stringResource(R.string.silco_psi_frag_min_delay), SilcoLaneSettings.psiFragMinDelayMs()) {
                SilcoLaneSettings.setPsiFragMinDelayMs(it)
            }
            NumberField(stringResource(R.string.silco_psi_frag_max_delay), SilcoLaneSettings.psiFragMaxDelayMs()) {
                SilcoLaneSettings.setPsiFragMaxDelayMs(it)
            }
        }
    }

    SectionCard(
        stringResource(R.string.silco_set_section_ports),
        initiallyExpanded = false
    ) {
        NumberField(stringResource(R.string.silco_psi_socks_port), SilcoLaneSettings.psiSocksPort()) {
            SilcoLaneSettings.setPsiSocksPort(it)
        }
        NumberField(stringResource(R.string.silco_psi_http_port), SilcoLaneSettings.psiHttpPort()) {
            SilcoLaneSettings.setPsiHttpPort(it)
        }
        TextSettingField(stringResource(R.string.silco_psi_dns), SilcoLaneSettings.psiDns()) {
            SilcoLaneSettings.setPsiDns(it)
        }
        SwitchRow(stringResource(R.string.silco_psi_lan), lanSharing) {
            lanSharing = it; SilcoLaneSettings.setPsiLanSharing(it)
        }
        Note(stringResource(R.string.silco_psi_lan_desc))
        if (lanSharing) {
            val lanIp = remember {
                runCatching {
                    java.net.NetworkInterface.getNetworkInterfaces().toList()
                        .filter { it.isUp && !it.isLoopback }
                        .flatMap { it.inetAddresses.toList() }
                        .firstOrNull { it is java.net.Inet4Address }
                        ?.hostAddress
                }.getOrNull()
            }
            Note(
                if (lanIp != null) {
                    stringResource(
                        R.string.silco_psi_lan_endpoint, lanIp,
                        SilcoLaneSettings.psiSocksPort(),
                        SilcoLaneSettings.psiHttpPort()
                    )
                } else {
                    stringResource(R.string.silco_psi_lan_no_ip)
                }
            )
        }
    }

    SectionCard(stringResource(R.string.silco_set_section_advanced)) {
        NumberField(stringResource(R.string.silco_psi_timeout), SilcoLaneSettings.psiTimeoutSec()) {
            SilcoLaneSettings.setPsiTimeoutSec(it)
        }
        NumberField(stringResource(R.string.silco_psi_pool), SilcoLaneSettings.psiTunnelPool()) {
            SilcoLaneSettings.setPsiTunnelPool(it)
        }
        NumberField(stringResource(R.string.silco_psi_workers), SilcoLaneSettings.psiWorkers()) {
            SilcoLaneSettings.setPsiWorkers(it)
        }
        TextSettingField(stringResource(R.string.silco_psi_upstream), SilcoLaneSettings.psiUpstream()) {
            SilcoLaneSettings.setPsiUpstream(it)
        }
        Note(stringResource(R.string.silco_psi_upstream_desc))
    }

    // CDN Fronting brought into Psiphon Settings (MahsaNG layout):
    // type incl. Akamai/Fastly/CloudFront/Cloudflare/Custom, clean IPs
    // (max 64) + scanner, skip cert, built-in configs, no-SNI, SNI
    // name, TLS profile incl. auto (random), Raw/AES export + import.
    // CDN Fronting is the heaviest tree on this screen (host/IP
    // lists, scans, export). Compose it only when opened, like
    // every other section, instead of on first entry.
    SectionCard(stringResource(R.string.silco_cdn_title)) {
        SilcoCdnSection(onStatus = onStatus, onOpenPsiphon = {}, embedded = true)
    }

    val savedText = stringResource(R.string.silco_psi_settings_saved)
    val invalidPortsText = stringResource(R.string.silco_psi_ports_invalid)
    Button(
        onClick = {
            val socks = SilcoLaneSettings.psiSocksPort()
            val http = SilcoLaneSettings.psiHttpPort()
            onStatus(
                if (socks == http) invalidPortsText else savedText
            )
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFFD32F2F),
            contentColor = Color.White
        ),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp)
            .heightIn(min = 52.dp)
    ) {
        Text(
            stringResource(R.string.silco_psi_save_settings),
            maxLines = 2
        )
    }
    }

}

// ── WARP ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WarpSettingsSection(onStatus: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var chain by remember { mutableStateOf(SilcoLaneSettings.warpChain()) }
    var transport by remember { mutableStateOf(SilcoLaneSettings.warpTransport()) }
    var masqueMode by remember { mutableStateOf(SilcoLaneSettings.warpMasqueMode()) }
    var endpoint by remember { mutableStateOf(SilcoLaneSettings.warpEndpoint()) }
    var port by remember { mutableStateOf(SilcoLaneSettings.warpPort()) }
    var masquePort by remember { mutableStateOf(SilcoLaneSettings.warpMasquePort()) }
    var tlsProfile by remember { mutableStateOf(SilcoLaneSettings.warpTlsProfile()) }
    var ipMode by remember { mutableStateOf(SilcoLaneSettings.warpIpMode()) }
    var noise by remember { mutableStateOf(SilcoLaneSettings.warpNoise()) }
    var fragment by remember { mutableStateOf(SilcoLaneSettings.warpFragment()) }
    var lan by remember { mutableStateOf(SilcoLaneSettings.warpLanSharing()) }
    var aetherProtocol by remember { mutableStateOf(SilcoLaneSettings.aetherProtocol()) }
    var aetherScan by remember { mutableStateOf(SilcoLaneSettings.aetherScan()) }
    var aetherIp by remember { mutableStateOf(SilcoLaneSettings.aetherIp()) }
    var aetherTransport by remember { mutableStateOf(SilcoLaneSettings.aetherTransport()) }
    var aetherNoize by remember { mutableStateOf(SilcoLaneSettings.aetherNoize()) }
    var aetherEch by remember { mutableStateOf(SilcoLaneSettings.aetherEch()) }
    var aetherPeer by remember { mutableStateOf(SilcoLaneSettings.aetherPeer()) }
    var aetherBusy by remember { mutableStateOf(false) }
    var registered by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var scanResult by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var pubKey by remember { mutableStateOf("") }
    var privKey by remember { mutableStateOf("") }
    var psk by remember { mutableStateOf("") }
    var localAddr by remember { mutableStateOf("") }
    var reserved by remember { mutableStateOf("") }
    // warpRegistered()/warpProfile() decode every stored profile
    // JSON until the WARP one matches -- with a big list that is
    // the slow open. Load once on IO, fill the fields when ready.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            SilcoLaneSettings.warpRegistered() to SilcoLaneSettings.warpProfile()
        }
        registered = loaded.first
        loaded.second?.let { profile ->
            if (pubKey.isBlank()) pubKey = profile.publicKey.orEmpty()
            if (privKey.isBlank()) privKey = profile.secretKey.orEmpty()
            if (psk.isBlank()) psk = profile.preSharedKey.orEmpty()
            if (localAddr.isBlank()) localAddr = profile.localAddress.orEmpty()
            if (reserved.isBlank()) reserved = profile.reserved.orEmpty()
        }
    }

    val appliedText = stringResource(R.string.silco_warp_license_applied)
    val savedText = stringResource(R.string.silco_warp_license_saved)
    val failedText = stringResource(R.string.silco_warp_license_failed)
    val resetText = stringResource(R.string.silco_warp_reset_done)
    val settingsSavedText = stringResource(R.string.silco_warp_settings_saved)
    val internalSavedText = stringResource(R.string.silco_warp_internal_saved)
    val internalBadText = stringResource(R.string.silco_warp_internal_bad)
    val createdText = stringResource(R.string.silco_warp_created)
    val createFailedText = stringResource(R.string.silco_warp_create_failed)
    val pasteBadText = stringResource(R.string.silco_warp_paste_bad)
    val pasteFilledText = stringResource(R.string.silco_warp_paste_filled)
    val scanNoneFmt = stringResource(R.string.silco_warp_scan_none)
    val scanBestFmt = stringResource(R.string.silco_warp_scan_best)
    val msFmt = stringResource(R.string.silco_tool_ms)

    Column(Modifier.fillMaxWidth()) {
    Note(stringResource(R.string.silco_set_apply_note))

    // Aether core: the main WARP engine and its full mode set.
    SectionCard(stringResource(R.string.silco_aether_section), initiallyExpanded = false) {
        val context = androidx.compose.ui.platform.LocalContext.current
        Note(stringResource(R.string.silco_aether_desc))
        if (!com.v2ray.ang.core.AetherCore.available(context)) {
            Note(stringResource(R.string.silco_aether_unavailable))
        }
        PickerRow(
            label = stringResource(R.string.silco_aether_protocol),
            value = aetherProtocol,
            options = com.v2ray.ang.core.AetherCore.PROTOCOLS,
            optionLabel = {
                stringResource(
                    when (it) {
                        "masque" -> R.string.silco_aether_protocol_masque
                        "wg" -> R.string.silco_aether_protocol_wg
                        "gool" -> R.string.silco_aether_protocol_gool
                        "gool-classic" -> R.string.silco_aether_protocol_gool_classic
                        "mim" -> R.string.silco_aether_protocol_mim
                        else -> R.string.silco_aether_protocol_auto
                    }
                )
            },
            onPick = { aetherProtocol = it; SilcoLaneSettings.setAetherProtocol(it) }
        )
        Note(stringResource(R.string.silco_aether_protocol_desc))
        PickerRow(
            label = stringResource(R.string.silco_aether_scan),
            value = aetherScan,
            options = com.v2ray.ang.core.AetherCore.SCAN_MODES,
            optionLabel = { it },
            onPick = { aetherScan = it; SilcoLaneSettings.setAetherScan(it) }
        )
        Note(stringResource(R.string.silco_aether_scan_desc))
        PickerRow(
            label = stringResource(R.string.silco_aether_ip),
            value = aetherIp,
            options = com.v2ray.ang.core.AetherCore.IP_MODES,
            optionLabel = { it },
            onPick = { aetherIp = it; SilcoLaneSettings.setAetherIp(it) }
        )
        PickerRow(
            label = stringResource(R.string.silco_aether_transport),
            value = aetherTransport,
            options = com.v2ray.ang.core.AetherCore.TRANSPORTS,
            optionLabel = { it.uppercase() },
            onPick = { aetherTransport = it; SilcoLaneSettings.setAetherTransport(it) }
        )
        PickerRow(
            label = stringResource(R.string.silco_aether_noize),
            value = aetherNoize,
            options = com.v2ray.ang.core.AetherCore.NOIZE_MODES,
            optionLabel = {
                if (it.isEmpty()) stringResource(R.string.silco_aether_noize_default) else it
            },
            onPick = { aetherNoize = it; SilcoLaneSettings.setAetherNoize(it) }
        )
        SwitchRow(stringResource(R.string.silco_aether_ech), aetherEch) {
            aetherEch = it; SilcoLaneSettings.setAetherEch(it)
        }
        SwitchRow(stringResource(R.string.silco_warp_fragment), fragment) {
            fragment = it; SilcoLaneSettings.setWarpFragment(it)
        }
        TextSettingField(
            stringResource(R.string.silco_aether_peer), aetherPeer
        ) { aetherPeer = it; SilcoLaneSettings.setAetherPeer(it) }
        Note(stringResource(R.string.silco_aether_peer_desc))
        val scanDoneFmt = stringResource(R.string.silco_aether_scan_done)
        val scanFailedText = stringResource(R.string.silco_aether_scan_failed)
        val registerDoneText = stringResource(R.string.silco_aether_register_done)
        val registerFailedText = stringResource(R.string.silco_aether_register_failed)
        OutlinedButton(
            onClick = {
                if (aetherBusy) return@OutlinedButton
                aetherBusy = true
                scope.launch {
                    val endpoint = withContext(Dispatchers.IO) {
                        runCatching {
                            com.v2ray.ang.core.AetherCore.scanEndpoint(
                                context, SilcoLaneSettings.aetherSettings()
                            )
                        }.getOrNull()
                    }
                    aetherBusy = false
                    if (endpoint != null) {
                        aetherPeer = endpoint
                        SilcoLaneSettings.setAetherPeer(endpoint)
                        onStatus(String.format(scanDoneFmt, endpoint))
                    } else {
                        onStatus(scanFailedText)
                    }
                }
            },
            enabled = !aetherBusy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) {
            Text(
                stringResource(
                    if (aetherBusy) R.string.silco_aether_scanning
                    else R.string.silco_aether_scan_endpoint
                ),
                maxLines = 2
            )
        }
        TextSettingField(
            stringResource(R.string.silco_aether_exit_loc),
            SilcoLaneSettings.aetherExitLoc()
        ) { SilcoLaneSettings.setAetherExitLoc(it) }
        TextSettingField(
            stringResource(R.string.silco_aether_nat64),
            SilcoLaneSettings.aetherNat64()
        ) { SilcoLaneSettings.setAetherNat64(it) }
        OutlinedButton(
            onClick = {
                if (aetherBusy) return@OutlinedButton
                aetherBusy = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        runCatching {
                            com.v2ray.ang.core.AetherCore.registerKeys(
                                context, "all",
                                fragment = SilcoLaneSettings.warpFragment(),
                                ech = SilcoLaneSettings.aetherEch()
                            )
                        }.isSuccess
                    }
                    aetherBusy = false
                    onStatus(if (ok) registerDoneText else registerFailedText)
                }
            },
            enabled = !aetherBusy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) {
            Text(stringResource(R.string.silco_aether_register), maxLines = 2)
        }
        Note(stringResource(R.string.silco_aether_credit))
        Note(stringResource(R.string.silco_warp_fallback_note))
    }

    // Connection: chain order + transport (Auto reaches MASQUE H2 quickly).
    SectionCard(stringResource(R.string.silco_set_section_connection), initiallyExpanded = false) {
        Text(stringResource(R.string.silco_warp_transport), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SilcoLaneSettings.WarpTransport.entries.forEach { t ->
                FilterChip(
                    selected = transport == t,
                    onClick = { transport = t; SilcoLaneSettings.setWarpTransport(t) },
                    label = {
                        Text(
                            stringResource(
                                when (t) {
                                    SilcoLaneSettings.WarpTransport.AUTO -> R.string.silco_warp_transport_auto
                                    SilcoLaneSettings.WarpTransport.WIREGUARD -> R.string.silco_warp_transport_wg
                                    SilcoLaneSettings.WarpTransport.MASQUE -> R.string.silco_warp_transport_masque
                                }
                            ), maxLines = 1
                        )
                    }
                )
            }
        }
        Note(stringResource(R.string.silco_warp_transport_desc))
        if (transport != SilcoLaneSettings.WarpTransport.WIREGUARD) {
            Text(stringResource(R.string.silco_warp_masque_mode), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SilcoLaneSettings.WarpMasqueMode.entries.forEach { m ->
                    FilterChip(
                        selected = masqueMode == m,
                        onClick = { masqueMode = m; SilcoLaneSettings.setWarpMasqueMode(m) },
                        label = {
                            Text(
                                stringResource(
                                    when (m) {
                                        SilcoLaneSettings.WarpMasqueMode.AUTO -> R.string.silco_warp_masque_auto
                                        SilcoLaneSettings.WarpMasqueMode.H2 -> R.string.silco_warp_masque_h2
                                        SilcoLaneSettings.WarpMasqueMode.H3 -> R.string.silco_warp_masque_h3
                                    }
                                ), maxLines = 1
                            )
                        }
                    )
                }
            }
            Note(stringResource(R.string.silco_warp_masque_desc))
        }
        PickerRow(
            label = stringResource(R.string.silco_psi_chain),
            value = chain,
            options = SilcoLaneSettings.ChainMode.entries,
            optionLabel = {
                stringResource(
                    when (it) {
                        SilcoLaneSettings.ChainMode.ONLY -> R.string.silco_warp_chain_only
                        SilcoLaneSettings.ChainMode.BEFORE -> R.string.silco_warp_chain_before
                        SilcoLaneSettings.ChainMode.AFTER -> R.string.silco_warp_chain_after
                    }
                )
            },
            onPick = { chain = it; SilcoLaneSettings.setWarpChain(it) }
        )
        when (chain) {
            SilcoLaneSettings.ChainMode.BEFORE -> Note(stringResource(R.string.silco_warp_chain_before_desc))
            SilcoLaneSettings.ChainMode.AFTER -> Note(stringResource(R.string.silco_warp_chain_after_desc))
            SilcoLaneSettings.ChainMode.ONLY -> {}
        }
        if (chain != SilcoLaneSettings.ChainMode.ONLY) {
            val target = remember(chain) { SilcoLaneSettings.warpChainTarget() }
            Note(
                if (target != null) stringResource(R.string.silco_chain_target, target)
                else stringResource(R.string.silco_chain_target_none)
            )
        }
    }

    // Endpoint: WireGuard + MASQUE clean IP/host, ports, scanner.
    SectionCard(stringResource(R.string.silco_set_section_endpoint), initiallyExpanded = false) {
        PickerRow(
            label = stringResource(R.string.silco_warp_endpoint),
            value = endpoint,
            options = SilcoLaneSettings.WARP_ENDPOINTS,
            optionLabel = {
                when (it) {
                    SilcoLaneSettings.WARP_ENDPOINT_AUTO -> stringResource(R.string.silco_warp_endpoint_auto)
                    SilcoLaneSettings.WARP_ENDPOINT_CUSTOM -> stringResource(R.string.silco_warp_endpoint_custom)
                    else -> it
                }
            },
            onPick = { endpoint = it; SilcoLaneSettings.setWarpEndpoint(it) }
        )
        if (endpoint == SilcoLaneSettings.WARP_ENDPOINT_CUSTOM) {
            TextSettingField(
                stringResource(R.string.silco_warp_endpoint_custom_host),
                SilcoLaneSettings.warpEndpointCustom()
            ) { SilcoLaneSettings.setWarpEndpointCustom(it) }
        }
        PickerRow(
            label = stringResource(R.string.silco_warp_port),
            value = port,
            options = SilcoLaneSettings.WARP_PORTS,
            optionLabel = { it.toString() },
            onPick = { port = it; SilcoLaneSettings.setWarpPort(it) }
        )
        TextSettingField(
            stringResource(R.string.silco_warp_masque_host),
            SilcoLaneSettings.warpMasqueHost()
        ) { SilcoLaneSettings.setWarpMasqueHost(it) }
        PickerRow(
            label = stringResource(R.string.silco_warp_masque_port),
            value = masquePort,
            options = SilcoLaneSettings.WARP_MASQUE_PORTS,
            optionLabel = { it.toString() },
            onPick = { masquePort = it; SilcoLaneSettings.setWarpMasquePort(it) }
        )
        OutlinedButton(
            onClick = {
                if (scanning) return@OutlinedButton
                scanning = true
                val probePort = masquePort
                scope.launch {
                    // Real TCP connect times to MASQUE edges on the
                    // port actually configured (clean-IP reachability);
                    // the best is saved as the MASQUE host. WireGuard
                    // is UDP, so no TCP ping is faked for it.
                    val hosts = SilcoNetToolsLogic.WARP_ENDPOINTS
                    val hits = try {
                        withContext(Dispatchers.IO) {
                            hosts.map { host ->
                                // Leaving the screen cancels the scope;
                                // a blocking connect loop must notice
                                // and never save a host afterwards.
                                ensureActive()
                                val t0 = System.currentTimeMillis()
                                val ok = runCatching {
                                    java.net.Socket().use {
                                        it.connect(
                                            java.net.InetSocketAddress(host, probePort),
                                            2000
                                        )
                                    }
                                }.isSuccess
                                if (ok) host to (System.currentTimeMillis() - t0) else null
                            }.filterNotNull().sortedBy { it.second }
                        }
                    } finally {
                        scanning = false
                    }
                    ensureActive()
                    if (hits.isEmpty()) {
                        scanResult = String.format(scanNoneFmt, probePort)
                    } else {
                        SilcoLaneSettings.setWarpMasqueHost(hits.first().first)
                        scanResult = String.format(
                            scanBestFmt,
                            hits.joinToString("\n") { "${it.first} — " + String.format(msFmt, it.second) }
                        )
                    }
                    onStatus(scanResult)
                }
            },
            enabled = !scanning,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                stringResource(
                    if (scanning) R.string.silco_warp_scanning else R.string.silco_warp_scan
                ), maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Note(stringResource(R.string.silco_warp_scan_desc, masquePort))
        if (scanResult.isNotBlank()) Note(scanResult)
    }

    // Network: MTU, DNS, keepalive, allowed IPs, IP mode, LAN.
    SectionCard(stringResource(R.string.silco_set_section_ports)) {
        NumberField(stringResource(R.string.silco_warp_mtu), SilcoLaneSettings.warpMtu()) {
            SilcoLaneSettings.setWarpMtu(it)
        }
        TextSettingField(stringResource(R.string.silco_warp_dns), SilcoLaneSettings.warpDns()) {
            SilcoLaneSettings.setWarpDns(it)
        }
        NumberField(stringResource(R.string.silco_warp_keepalive), SilcoLaneSettings.warpKeepAlive()) {
            SilcoLaneSettings.setWarpKeepAlive(it)
        }
        TextSettingField(
            stringResource(R.string.silco_warp_allowed_ips),
            SilcoLaneSettings.warpAllowedIps()
        ) { SilcoLaneSettings.setWarpAllowedIps(it) }
        PickerRow(
            label = stringResource(R.string.silco_warp_ip_mode),
            value = ipMode,
            options = SilcoLaneSettings.WarpIpMode.entries,
            optionLabel = {
                stringResource(
                    when (it) {
                        SilcoLaneSettings.WarpIpMode.IPV4 -> R.string.silco_warp_ipv4
                        SilcoLaneSettings.WarpIpMode.IPV4_IPV6 -> R.string.silco_warp_ipv4_ipv6
                    }
                )
            },
            onPick = { ipMode = it; SilcoLaneSettings.setWarpIpMode(it) }
        )
        Note(stringResource(R.string.silco_warp_ip_mode_desc))
        SwitchRow(stringResource(R.string.silco_warp_lan), lan) {
            lan = it; SilcoLaneSettings.setWarpLanSharing(it)
        }
        Note(stringResource(R.string.silco_warp_lan_desc))
    }

    // Anti-filter: noise (WireGuard), fragment + SNI + TLS profile (MASQUE H2), mux.
    SectionCard(stringResource(R.string.silco_set_section_fragment)) {
        SwitchRow(stringResource(R.string.silco_warp_noise), noise) {
            noise = it; SilcoLaneSettings.setWarpNoise(it)
        }
        Note(stringResource(R.string.silco_warp_noise_desc))
        if (noise) {
            TextSettingField(stringResource(R.string.silco_warp_noise_rand), SilcoLaneSettings.warpNoiseRand()) {
                SilcoLaneSettings.setWarpNoiseRand(it)
            }
            TextSettingField(stringResource(R.string.silco_warp_noise_delay), SilcoLaneSettings.warpNoiseDelay()) {
                SilcoLaneSettings.setWarpNoiseDelay(it)
            }
            NumberField(stringResource(R.string.silco_warp_noise_count), SilcoLaneSettings.warpNoiseCount()) {
                SilcoLaneSettings.setWarpNoiseCount(it)
            }
        }
        SwitchRow(stringResource(R.string.silco_warp_fragment), fragment) {
            fragment = it; SilcoLaneSettings.setWarpFragment(it)
        }
        Note(stringResource(R.string.silco_warp_fragment_desc))
        if (fragment) {
            TextSettingField(stringResource(R.string.silco_warp_frag_packets), SilcoLaneSettings.warpFragPackets()) {
                SilcoLaneSettings.setWarpFragPackets(it)
            }
            TextSettingField(stringResource(R.string.silco_warp_frag_length), SilcoLaneSettings.warpFragLength()) {
                SilcoLaneSettings.setWarpFragLength(it)
            }
            TextSettingField(stringResource(R.string.silco_warp_frag_interval), SilcoLaneSettings.warpFragInterval()) {
                SilcoLaneSettings.setWarpFragInterval(it)
            }
            TextSettingField(stringResource(R.string.silco_warp_frag_batch), SilcoLaneSettings.warpFragBatch()) {
                SilcoLaneSettings.setWarpFragBatch(it)
            }
        }
        TextSettingField(stringResource(R.string.silco_warp_sni), SilcoLaneSettings.warpMasqueSni()) {
            SilcoLaneSettings.setWarpMasqueSni(it)
        }
        PickerRow(
            label = stringResource(R.string.silco_warp_tls_profile),
            value = tlsProfile,
            options = SilcoLaneSettings.WARP_TLS_PROFILES,
            optionLabel = { it },
            onPick = { tlsProfile = it; SilcoLaneSettings.setWarpTlsProfile(it) }
        )
        // No mux switch: Xray mux only applies to VLESS/VMESS
        // outbounds and MASQUE forces it off, so on WARP it could
        // never do anything. A dead control is worse than none.
    }

    // Internal WARP setup (MahsaNG): keys, local address, reserved.
    SectionCard(stringResource(R.string.silco_warp_internal)) {
        Note(stringResource(R.string.silco_warp_internal_desc))
        TextSettingField(stringResource(R.string.silco_warp_remark), SilcoLaneSettings.warpRemark()) {
            SilcoLaneSettings.setWarpRemark(it)
        }
        OutlinedTextField(
            value = pubKey, onValueChange = { pubKey = it },
            label = { Text(stringResource(R.string.silco_warp_public_key)) },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = privKey, onValueChange = { privKey = it },
            label = { Text(stringResource(R.string.silco_warp_private_key)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = psk, onValueChange = { psk = it },
            label = { Text(stringResource(R.string.silco_warp_preshared_key)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = localAddr, onValueChange = { localAddr = it },
            label = { Text(stringResource(R.string.silco_warp_local_address)) },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = reserved, onValueChange = { reserved = it },
            label = { Text(stringResource(R.string.silco_warp_reserved)) },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Note(
            stringResource(
                R.string.silco_warp_reserved_masked,
                SilcoLaneSettings.warpReservedMasked().ifBlank { "—" },
                SilcoLaneSettings.warpRegIdMasked().ifBlank { "—" }
            )
        )
        OutlinedButton(
            onClick = {
                val ok = SilcoLaneSettings.saveInternalWarp(pubKey, privKey, psk, localAddr, reserved)
                if (ok) registered = true
                onStatus(if (ok) internalSavedText else internalBadText)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.silco_warp_internal_save), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = {
                // Paste a WireGuard .conf: [Interface] PrivateKey/Address,
                // [Peer] PublicKey/PresharedKey/Endpoint/AllowedIPs.
                val text = clipboard.getText()?.text.orEmpty()
                fun field(name: String) = Regex("(?im)^\\s*$name\\s*=\\s*(.+)$")
                    .find(text)?.groupValues?.get(1)?.trim().orEmpty()
                val priv = field("PrivateKey")
                val pub = field("PublicKey")
                if (priv.isBlank() || pub.isBlank()) {
                    onStatus(pasteBadText)
                } else {
                    privKey = priv; pubKey = pub
                    psk = field("PresharedKey")
                    localAddr = field("Address").split(",").first().trim()
                    val pastedReserved = field("Reserved")
                    if (pastedReserved.isNotBlank()) reserved = pastedReserved
                    val ep = field("Endpoint")
                    if (ep.contains(":")) {
                        SilcoLaneSettings.setWarpEndpoint(SilcoLaneSettings.WARP_ENDPOINT_CUSTOM)
                        endpoint = SilcoLaneSettings.WARP_ENDPOINT_CUSTOM
                        SilcoLaneSettings.setWarpEndpointCustom(ep.substringBeforeLast(":"))
                        ep.substringAfterLast(":").toIntOrNull()?.let {
                            port = it; SilcoLaneSettings.setWarpPort(it)
                        }
                    }
                    val allowed = field("AllowedIPs")
                    if (allowed.isNotBlank()) SilcoLaneSettings.setWarpAllowedIps(allowed)
                    // Save only when the pasted config is complete
                    // (reserved included); otherwise the fields are
                    // filled and the user completes + saves -- never
                    // claim saved for a mere fill.
                    val saved = SilcoLaneSettings.saveInternalWarp(
                        pubKey, privKey, psk, localAddr, reserved
                    )
                    if (saved) registered = true
                    onStatus(if (saved) internalSavedText else pasteFilledText)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.silco_warp_paste), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = {
                if (busy) return@OutlinedButton
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        com.v2ray.ang.core.SilcoConnect.createWarpIdentity()
                    }
                    busy = false
                    if (ok) registered = true
                    onStatus(if (ok) createdText else createFailedText)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.silco_warp_create_new), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    // Account: registration, license, reset.
    SectionCard(stringResource(R.string.silco_set_section_account)) {
        Note(
            if (registered) stringResource(R.string.silco_warp_registered)
            else stringResource(R.string.silco_warp_not_registered)
        )
        val accountType = SilcoLaneSettings.warpAccountType()
        if (accountType.isNotBlank()) {
            Note(stringResource(R.string.silco_warp_account_type, accountType))
        }
        TextSettingField(
            stringResource(R.string.silco_warp_license),
            SilcoLaneSettings.warpLicense(),
            password = true
        ) { SilcoLaneSettings.setWarpLicense(it) }
        OutlinedButton(
            onClick = {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        SilcoLaneSettings.applyLicense(SilcoLaneSettings.warpLicense())
                    }
                    onStatus(
                        when (result) {
                            SilcoLaneSettings.LicenseResult.APPLIED -> appliedText
                            SilcoLaneSettings.LicenseResult.NO_REGISTRATION -> savedText
                            SilcoLaneSettings.LicenseResult.FAILED -> failedText
                        }
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.silco_warp_license_apply), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = {
                SilcoLaneSettings.resetWarpIdentity()
                registered = false
                pubKey = ""; privKey = ""; psk = ""; localAddr = ""; reserved = ""
                onStatus(resetText)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.silco_warp_reset), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    // Save: fields already persist; this applies them to the locked
    // profile now and confirms, like MahsaNG's Save button.
    Button(
        onClick = {
            // Apply onto the fallback WireGuard profile only; the
            // Aether system profile is a loopback SOCKS entry and
            // must never be rewritten with endpoint settings.
            SilcoLaneSettings.warpProfile()
                ?.takeIf {
                    it.configType == com.v2ray.ang.enums.EConfigType.WIREGUARD
                }
                ?.let {
                    val guid = com.v2ray.ang.handler.MmkvManager.decodeAllServerList()
                        .firstOrNull { g ->
                            com.v2ray.ang.handler.MmkvManager.decodeServerConfig(g)
                                ?.remarks ==
                                com.v2ray.ang.core.SilcoConnect.WARP_REMARKS
                        }
                    if (guid != null) SilcoLaneSettings.applyWarpSettings(guid)
                }
            onStatus(settingsSavedText)
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFFD32F2F), contentColor = Color.White
        ),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp)
            .heightIn(min = 52.dp)
    ) {
        Text(
            stringResource(R.string.silco_warp_save_settings),
            maxLines = 2
        )
    }
    }
}
