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
import androidx.compose.material3.AlertDialog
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
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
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

@Composable
fun PsiphonSettingsSection() {
    var wild by remember { mutableStateOf(SilcoLaneSettings.psiWild()) }
    var protocolMode by remember { mutableStateOf(SilcoLaneSettings.psiProtocolMode()) }
    var cdnTransport by remember { mutableStateOf(SilcoLaneSettings.psiCdnTransport()) }
    var lanSharing by remember { mutableStateOf(SilcoLaneSettings.psiLanSharing()) }
    var region by remember { mutableStateOf(SilcoLaneSettings.psiRegion()) }
    var chain by remember { mutableStateOf(SilcoLaneSettings.psiChain()) }
    var transport by remember { mutableStateOf(SilcoLaneSettings.psiTransport()) }
    var inproxy by remember { mutableStateOf(SilcoLaneSettings.psiInproxy()) }
    var share by remember { mutableStateOf(SilcoLaneSettings.psiShare()) }
    var fragment by remember { mutableStateOf(SilcoLaneSettings.psiFragment()) }
    val liveRegions by PsiphonManager.regions.collectAsState()

    Note(stringResource(R.string.silco_set_apply_note))

    SectionCard(stringResource(R.string.silco_set_section_connection)) {
        SwitchRow(stringResource(R.string.silco_psi_wild), wild) {
            wild = it; SilcoLaneSettings.setPsiWild(it)
        }
        Note(stringResource(R.string.silco_psi_wild_desc))
        PickerRow(
            label = stringResource(R.string.silco_psi_protocol_mode),
            value = protocolMode,
            options = SilcoLaneSettings.PsiProtocolMode.entries,
            optionLabel = {
                stringResource(
                    when (it) {
                        SilcoLaneSettings.PsiProtocolMode.AUTO ->
                            R.string.silco_psi_mode_auto
                        SilcoLaneSettings.PsiProtocolMode.NORMAL ->
                            R.string.silco_psi_mode_normal
                        SilcoLaneSettings.PsiProtocolMode.CONDUIT ->
                            R.string.silco_psi_mode_conduit
                        SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING ->
                            R.string.silco_psi_mode_cdn_fronting
                    }
                )
            },
            onPick = {
                protocolMode = it
                SilcoLaneSettings.setPsiProtocolMode(it)
            }
        )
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
            PickerRow(
                label = stringResource(R.string.silco_psi_cdn_transport),
                value = cdnTransport,
                options = SilcoLaneSettings.PsiCdnTransport.entries,
                optionLabel = {
                    stringResource(
                        when (it) {
                            SilcoLaneSettings.PsiCdnTransport.ALL ->
                                R.string.silco_psi_cdn_transport_all
                            SilcoLaneSettings.PsiCdnTransport.TLS ->
                                R.string.silco_psi_cdn_transport_tls
                            SilcoLaneSettings.PsiCdnTransport.HTTP ->
                                R.string.silco_psi_cdn_transport_http
                            SilcoLaneSettings.PsiCdnTransport.QUIC ->
                                R.string.silco_psi_cdn_transport_quic
                        }
                    )
                },
                onPick = {
                    cdnTransport = it
                    SilcoLaneSettings.setPsiCdnTransport(it)
                }
            )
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

    SectionCard(stringResource(R.string.silco_set_section_local)) {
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
}

// ── WARP ─────────────────────────────────────────────────────────────────

@Composable
fun WarpSettingsSection(onStatus: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var chain by remember { mutableStateOf(SilcoLaneSettings.warpChain()) }
    var endpoint by remember { mutableStateOf(SilcoLaneSettings.warpEndpoint()) }
    var port by remember { mutableStateOf(SilcoLaneSettings.warpPort()) }
    var noise by remember { mutableStateOf(SilcoLaneSettings.warpNoise()) }
    var registered by remember { mutableStateOf(SilcoLaneSettings.warpRegistered()) }
    val appliedText = stringResource(R.string.silco_warp_license_applied)
    val savedText = stringResource(R.string.silco_warp_license_saved)
    val failedText = stringResource(R.string.silco_warp_license_failed)
    val resetText = stringResource(R.string.silco_warp_reset_done)

    Note(stringResource(R.string.silco_set_apply_note))

    SectionCard(stringResource(R.string.silco_set_section_connection)) {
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
            SilcoLaneSettings.ChainMode.BEFORE ->
                Note(stringResource(R.string.silco_warp_chain_before_desc))
            SilcoLaneSettings.ChainMode.AFTER ->
                Note(stringResource(R.string.silco_warp_chain_after_desc))
            SilcoLaneSettings.ChainMode.ONLY -> {}
        }
        if (chain != SilcoLaneSettings.ChainMode.ONLY) {
            val target = remember(chain) { SilcoLaneSettings.warpChainTarget() }
            Note(
                if (target != null) stringResource(R.string.silco_chain_target, target)
                else stringResource(R.string.silco_chain_target_none)
            )
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(
                stringResource(R.string.silco_warp_transport),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 12.dp)
            )
            Text(
                stringResource(R.string.silco_warp_transport_wg),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 190.dp)
            )
        }
        Note(stringResource(R.string.silco_warp_transport_masque_note))
    }

    SectionCard(stringResource(R.string.silco_set_section_endpoint)) {
        PickerRow(
            label = stringResource(R.string.silco_warp_endpoint),
            value = endpoint,
            options = SilcoLaneSettings.WARP_ENDPOINTS,
            optionLabel = {
                when (it) {
                    SilcoLaneSettings.WARP_ENDPOINT_AUTO ->
                        stringResource(R.string.silco_warp_endpoint_auto)
                    SilcoLaneSettings.WARP_ENDPOINT_CUSTOM ->
                        stringResource(R.string.silco_warp_endpoint_custom)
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
        NumberField(stringResource(R.string.silco_warp_mtu), SilcoLaneSettings.warpMtu()) {
            SilcoLaneSettings.setWarpMtu(it)
        }
        TextSettingField(stringResource(R.string.silco_warp_dns), SilcoLaneSettings.warpDns()) {
            SilcoLaneSettings.setWarpDns(it)
        }
    }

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
    }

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
            Text(
                stringResource(R.string.silco_warp_license_apply),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        OutlinedButton(
            onClick = {
                SilcoLaneSettings.resetWarpIdentity()
                registered = false
                onStatus(resetText)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                stringResource(R.string.silco_warp_reset),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
