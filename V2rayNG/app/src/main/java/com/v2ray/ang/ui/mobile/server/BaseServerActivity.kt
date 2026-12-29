package com.v2ray.ang.ui.mobile.server

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager.LayoutParams
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.REALITY
import com.v2ray.ang.AppConfig.TLS
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.core.SilcoChain
import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.Utils
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.FormDropdownField
import com.v2ray.ang.ui.mobile.compose.FormTextField
import com.v2ray.ang.ui.mobile.compose.LocalEditorFocus
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import com.v2ray.ang.ui.mobile.compose.rememberEditorFocus
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.ui.mobile.server.ProfileEditorResult.finishDeleted
import com.v2ray.ang.ui.mobile.server.ProfileEditorResult.finishSaved
import com.v2ray.ang.vm.ServerViewModel
import kotlinx.coroutines.CoroutineScope

abstract class BaseServerActivity : BaseComponentActivity() {

    protected abstract val serverConfigType: EConfigType
    protected val viewModel: ServerViewModel by viewModels()

    protected val editGuid by lazy { intent.getStringExtra("guid").orEmpty() }
    protected val isRunning by lazy {
        intent.getBooleanExtra("isRunning", false)
                && editGuid.isNotEmpty()
                && editGuid == MmkvManager.getSelectServer()
    }
    protected val subscriptionId by lazy { intent.getStringExtra("subscriptionId") }

    protected lateinit var initialConfig: ProfileItem

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // The previous window's IME state is not valid until the new editor has focus.
            val adjustment = window.attributes.softInputMode and LayoutParams.SOFT_INPUT_MASK_ADJUST
            window.setSoftInputMode(adjustment or LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        initialConfig = viewModel.loadConfig(editGuid, serverConfigType)
    }

    @Composable
    protected fun rememberFieldOptions(): FieldOptions =
        FieldOptions(
            networkOptions = stringArrayResource(R.array.networks).toList(),
            tcpHeaderOptions = stringArrayResource(R.array.header_type_tcp).toList(),
            kcpHeaderOptions = stringArrayResource(R.array.header_type_kcp_and_quic).toList(),
            grpcModeOptions = stringArrayResource(R.array.mode_type_grpc).toList(),
            xhttpModeOptions = stringArrayResource(R.array.xhttp_mode).toList(),
            xdriveServiceOptions = stringArrayResource(R.array.xdrive_service).toList(),
            streamSecurityOptions = stringArrayResource(R.array.streamsecurityxs).toList(),
            uTlsOptions = stringArrayResource(R.array.streamsecurity_utls).toList(),
            alpnOptions = stringArrayResource(R.array.streamsecurity_alpn).toList(),
            browserDialerOptions = stringArrayResource(R.array.browser_dialer_mode_value).toList()
        )

    data class FieldOptions(
        val networkOptions: List<String>,
        val tcpHeaderOptions: List<String>,
        val kcpHeaderOptions: List<String>,
        val grpcModeOptions: List<String>,
        val xhttpModeOptions: List<String>,
        val xdriveServiceOptions: List<String>,
        val streamSecurityOptions: List<String>,
        val uTlsOptions: List<String>,
        val alpnOptions: List<String>,
        val browserDialerOptions: List<String>
    ) {
        fun headerOptionsFor(network: String): List<String>? = when (network) {
            NetworkType.TCP.type -> tcpHeaderOptions
            NetworkType.KCP.type -> kcpHeaderOptions
            else -> null
        }
    }

    @Composable
    protected fun CommonBasicFields(
        state: ServerUiState
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FormTextField(
                label = stringResource(R.string.server_lab_remarks),
                value = state.remarks,
                onValueChange = { state.remarks = it },
                isError = state.isRemarksError
            )
            FormTextField(
                label = stringResource(R.string.server_lab_address),
                value = state.address,
                onValueChange = { state.address = it },
                isError = state.isAddressError
            )
            FormTextField(
                label = stringResource(R.string.server_lab_port),
                value = state.port,
                onValueChange = { state.port = it },
                keyboardType = KeyboardType.Number,
                isError = state.isPortError
            )
            CommonChainField(state)
        }
    }

    /** One chain candidate with its stored (last real) ping. */
    private data class ChainOption(
        val label: String,
        val entry: ProfileEntry,
        val storedDelay: Long
    )

    /**
     * Chain: Alone (default) or this config after another chosen config.
     * Candidates decode OFF the main thread and uncapped (the old
     * main-thread take(300) both janked the editor and silently hid
     * every candidate past 300 — a selected chain beyond the cap even
     * displayed as "Alone"). The selected entry is always present and
     * first, even if it is no longer chainable.
     */
    @Composable
    protected fun CommonChainField(state: ServerUiState) {
        val alone = stringResource(R.string.silco_chain_alone)
        val selectedGuid = state.chainAfterGuid
        val selectedRemarks = state.chainAfterRemarks
        var options by remember(editGuid) { mutableStateOf<List<ChainOption>>(emptyList()) }
        LaunchedEffect(editGuid, selectedGuid, selectedRemarks) {
            options = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val seen = mutableSetOf<String>()
                fun labelOf(entry: ProfileEntry): String {
                    var label = "${entry.profile.remarks} \u00b7 ${entry.profile.configType}"
                    if (!seen.add(label)) label = "$label \u00b7 ${entry.guid.take(6)}"
                    return label
                }
                fun optionOf(entry: ProfileEntry) = ChainOption(
                    labelOf(entry), entry,
                    MmkvManager.decodeServerAffiliationInfo(entry.guid)?.testDelayMillis ?: 0L
                )
                val all = MmkvManager.decodeAllServerList().asSequence()
                    .filter { it != editGuid }
                    .mapNotNull { guid ->
                        MmkvManager.decodeServerConfig(guid)?.let { ProfileEntry(guid, it) }
                    }
                    .toList()
                val selected = all.firstOrNull { it.guid == selectedGuid }
                    ?: all.firstOrNull {
                        selectedGuid.isBlank() && selectedRemarks.isNotBlank() &&
                            it.profile.remarks == selectedRemarks
                    }
                val rest = all.filter { it.guid != selected?.guid && SilcoChain.isChainable(it) }
                // Sorted ONCE by stored ping (best first, untested,
                // dead last); live results never re-sort under the
                // user's finger (scroll yank).
                fun rank(delay: Long) = when {
                    delay > 0 -> 0
                    delay == 0L -> 1
                    else -> 2
                }
                val sortedRest = rest.map { optionOf(it) }
                    .sortedWith(compareBy({ rank(it.storedDelay) }, { it.storedDelay }))
                listOfNotNull(selected?.let { optionOf(it) }) + sortedRest
            }
        }
        val selectedLabel = options.firstOrNull { it.entry.guid == selectedGuid }?.label
            ?: options.firstOrNull {
                selectedGuid.isBlank() && selectedRemarks.isNotBlank() &&
                    it.entry.profile.remarks == selectedRemarks
            }?.label
            // While candidates load, show the saved chain name, never
            // a false "Alone".
            ?: selectedRemarks.takeIf { it.isNotBlank() && it != com.v2ray.ang.core.SilcoChain.ALONE_MARKER } ?: alone
        ChainDropdownField(
            alone = alone,
            selectedLabel = selectedLabel,
            selectedGuid = selectedGuid,
            options = options,
            onPick = { entry ->
                state.chainAfterGuid = entry?.guid.orEmpty()
                state.chainAfterRemarks = entry?.profile?.remarks ?: com.v2ray.ang.core.SilcoChain.ALONE_MARKER
            }
        )
    }

    /**
     * Chain picker: opening it light-pings (TCP) only the rows on
     * screen plus the selected one — never a real-ping of hundreds —
     * and shows each row's stored ping until a fresh one lands.
     * Pings clear on every expand (no stale values), the list scrolls
     * to the top once on expand, and rows never re-sort live.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ChainDropdownField(
        alone: String,
        selectedLabel: String,
        selectedGuid: String,
        options: List<ChainOption>,
        onPick: (ProfileEntry?) -> Unit
    ) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        val pings = remember { mutableStateMapOf<String, Long>() }
        val pinged = remember { mutableSetOf<String>() }
        val workers = remember {
            mutableListOf<com.v2ray.ang.service.RealPingWorkerService>()
        }
        val context = LocalContext.current
        val chainListState = rememberLazyListState()

        fun pingGuids(guids: List<String>) {
            val fresh = guids.filter { pinged.add(it) }
            if (fresh.isEmpty()) return
            val worker = com.v2ray.ang.service.RealPingWorkerService(
                context.applicationContext, fresh, onlyTcp = true
            ) { event ->
                if (event is com.v2ray.ang.dto.RealPingEvent.Result) {
                    pings[event.guid] = event.delayMillis
                }
            }
            workers += worker
            worker.start()
        }

        androidx.compose.runtime.DisposableEffect(Unit) {
            onDispose { workers.forEach { it.cancel() }; workers.clear() }
        }
        LaunchedEffect(expanded) {
            if (!expanded) {
                workers.forEach { it.cancel() }
                workers.clear()
                return@LaunchedEffect
            }
            // Fresh open: no stale pings, top once, selected pinged.
            pings.clear()
            pinged.clear()
            chainListState.scrollToItem(0)
            if (selectedGuid.isNotBlank()) pingGuids(listOf(selectedGuid))
        }
        // Ping rows as they become visible (and only those).
        LaunchedEffect(expanded, options) {
            if (!expanded) return@LaunchedEffect
            androidx.compose.runtime.snapshotFlow {
                chainListState.layoutInfo.visibleItemsInfo.map { it.key }
            }.collect { keys ->
                pingGuids(keys.filterIsInstance<String>())
            }
        }
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it },
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            OutlinedTextField(
                value = selectedLabel,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.silco_chain)) },
                supportingText = {
                    Text(stringResource(R.string.silco_chain_summary))
                },
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                },
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth()
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text(alone) },
                    onClick = { onPick(null); expanded = false }
                )
                LazyColumn(
                    state = chainListState,
                    modifier = Modifier.heightIn(max = 420.dp)
                ) {
                    items(options, key = { it.entry.guid }) { option ->
                        val entry = option.entry
                        val ping = pings[entry.guid]
                            ?: option.storedDelay.takeIf { it != 0L }
                        DropdownMenuItem(
                            text = {
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        option.label,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1
                                    )
                                    Spacer(Modifier.padding(horizontal = 6.dp))
                                    Text(
                                        when {
                                            ping == null -> "\u2026"
                                            ping > 0 -> "$ping ms"
                                            else -> "-1 ms"
                                        },
                                        color = when {
                                            ping == null -> Color.Gray
                                            ping in 1..399 -> Color(0xFF2ECC71)
                                            ping in 400..999 -> Color(0xFFF5A623)
                                            else -> Color(0xFFE91E63)
                                        }
                                    )
                                }
                            },
                            onClick = { onPick(entry); expanded = false }
                        )
                    }
                }
            }
        }
    }

    @Composable
    protected fun CommonMuxFields(
        state: ServerUiState
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsSwitchItem(
                title = stringResource(R.string.server_lab_mux_enabled),
                summary = stringResource(R.string.server_lab_summary_mux_enabled),
                checked = state.muxEnabled,
                onCheckedChange = { state.muxEnabled = it }
            )
            if (state.muxEnabled) {
                FormTextField(
                    label = stringResource(R.string.server_lab_mux_max_inner_conns),
                    value = state.muxMaxInnerConns.toString(),
                    onValueChange = {
                        state.muxMaxInnerConns = it.toIntOrNull()
                            ?: AppConfig.DEFAULT_MUX_MAX_INNER_CONNS.toInt()
                    },
                    keyboardType = KeyboardType.Number
                )
                FormTextField(
                    label = stringResource(R.string.server_lab_mux_max_reuse_times),
                    value = state.muxMaxReuseTimes?.toString().orEmpty(),
                    onValueChange = { state.muxMaxReuseTimes = it.toIntOrNull() },
                    keyboardType = KeyboardType.Number
                )
                FormTextField(
                    label = stringResource(R.string.server_lab_mux_xudp_max_inner_conns),
                    value = state.muxXudpMaxInnerConns.toString(),
                    onValueChange = {
                        state.muxXudpMaxInnerConns = it.toIntOrNull()
                            ?: AppConfig.DEFAULT_MUX_XUDP_MAX_INNER_CONNS.toInt()
                    },
                    keyboardType = KeyboardType.Number
                )
                FormTextField(
                    label = stringResource(R.string.server_lab_mux_xudp_max_reuse_times),
                    value = state.muxXudpMaxReuseTimes?.toString().orEmpty(),
                    onValueChange = { state.muxXudpMaxReuseTimes = it.toIntOrNull() },
                    keyboardType = KeyboardType.Number
                )
                FormDropdownField(
                    stringResource(R.string.server_lab_mux_xudp_proxy_udp443),
                    state.muxXudpProxyUDP443,
                    listOf("reject", "allow", "skip"),
                    { state.muxXudpProxyUDP443 = it }
                )
            }
        }
    }

    @Composable
    protected fun CommonNetworkFields(
        state: ServerUiState,
        options: FieldOptions
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FormDropdownField(
                stringResource(R.string.server_lab_network),
                state.network,
                options.networkOptions,
                { network ->
                    if (network != state.network) {
                        val headers = options.headerOptionsFor(network)
                        if (headers != null && state.headerType !in headers) state.headerType = "none"
                        state.network = network
                    }
                }
            )

            val headerOptions = when (state.network) {
                NetworkType.GRPC.type -> options.grpcModeOptions
                NetworkType.XHTTP.type -> options.xhttpModeOptions
                NetworkType.XDRIVE.type -> options.xdriveServiceOptions
                else -> options.headerOptionsFor(state.network).orEmpty()
            }
            if (headerOptions.size > 1) {
                FormDropdownField(
                    stringResource(
                        when (state.network) {
                            NetworkType.GRPC.type -> R.string.server_lab_mode_type
                            NetworkType.XHTTP.type -> R.string.server_lab_xhttp_mode
                            NetworkType.XDRIVE.type -> R.string.server_lab_xdrive_service
                            else -> R.string.server_lab_head_type
                        }
                    ),
                    when (state.network) {
                        NetworkType.GRPC.type -> state.mode
                        NetworkType.XHTTP.type -> state.xhttpMode
                        NetworkType.XDRIVE.type -> state.xdriveService.ifBlank { headerOptions.first() }
                        else -> state.headerType
                    },
                    headerOptions,
                    {
                        when (state.network) {
                            NetworkType.GRPC.type -> state.mode = it
                            NetworkType.XHTTP.type -> state.xhttpMode = it
                            NetworkType.XDRIVE.type -> state.xdriveService = it
                            else -> state.headerType = it
                        }
                    }
                )
            }

            // xdrive reaches a storage service, not an HTTP host, so it has no host field.
            if (state.network != NetworkType.XDRIVE.type) {
                FormTextField(
                    stringResource(
                        when (state.network) {
                            NetworkType.TCP.type,
                            NetworkType.HTTP_UPGRADE.type,
                            NetworkType.XHTTP.type,
                            NetworkType.H2.type -> R.string.server_lab_request_host_http

                            NetworkType.WS.type -> R.string.server_lab_request_host_ws
                            NetworkType.GRPC.type -> R.string.server_lab_request_host_grpc
                            else -> R.string.server_lab_request_host6
                        }
                    ),
                    if (state.network == NetworkType.GRPC.type) state.authority else state.host,
                    { if (state.network == NetworkType.GRPC.type) state.authority = it else state.host = it }
                )
            }

            if (state.network != NetworkType.KCP.type) {
                FormTextField(
                    stringResource(
                        when (state.network) {
                            NetworkType.WS.type -> R.string.server_lab_path_ws
                            NetworkType.HTTP_UPGRADE.type -> R.string.server_lab_path_httpupgrade
                            NetworkType.XHTTP.type -> R.string.server_lab_path_xhttp
                            NetworkType.H2.type -> R.string.server_lab_path_h2
                            NetworkType.GRPC.type -> R.string.server_lab_path_grpc
                            NetworkType.XDRIVE.type -> R.string.server_lab_xdrive_remote_folder
                            else -> R.string.server_lab_path
                        }
                    ),
                    if (state.network == NetworkType.GRPC.type) state.serviceName else state.path,
                    { if (state.network == NetworkType.GRPC.type) state.serviceName = it else state.path = it }
                )
            }

            if (state.network == NetworkType.XHTTP.type) {
                FormTextField(
                    stringResource(R.string.server_lab_xhttp_extra),
                    state.xhttpExtra,
                    { state.xhttpExtra = it }
                )
            }
            if (state.network == NetworkType.XDRIVE.type) {
                FormTextField(
                    stringResource(R.string.server_lab_xdrive_secrets),
                    state.xdriveSecrets,
                    { state.xdriveSecrets = it }
                )
                FormTextField(
                    stringResource(R.string.server_lab_xdrive_extra),
                    state.xdriveExtra,
                    { state.xdriveExtra = it }
                )
            }
            if (state.network == NetworkType.KCP.type) {
                FormTextField(
                    stringResource(R.string.server_lab_path_kcp),
                    state.seed,
                    { state.seed = it }
                )
                FormTextField(
                    stringResource(R.string.server_lab_kcp_mtu),
                    state.kcpMtu,
                    { state.kcpMtu = it },
                    keyboardType = KeyboardType.Number
                )
                FormTextField(
                    stringResource(R.string.server_lab_kcp_tti),
                    state.kcpTti,
                    { state.kcpTti = it },
                    keyboardType = KeyboardType.Number
                )
            }
            FormTextField(
                stringResource(R.string.server_lab_final_mask),
                state.finalMask,
                { state.finalMask = it }
            )
            if (state.network == NetworkType.WS.type || state.network == NetworkType.XHTTP.type) {
                FormDropdownField(
                    stringResource(R.string.server_lab_browser_dialer),
                    state.browserDialerMode,
                    options.browserDialerOptions,
                    { state.browserDialerMode = it }
                )
            }
        }
    }

    @Composable
    protected fun CommonStreamSecurityFields(
        state: ServerUiState,
        options: FieldOptions,
        scope: CoroutineScope,
        buildProfileItem: () -> ProfileItem,
        showSecuritySelector: Boolean = true,
        showFingerprint: Boolean = true,
        showAllowInsecure: Boolean = true,
        showEchConfigList: Boolean = true
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showSecuritySelector) {
                FormDropdownField(
                    stringResource(R.string.server_lab_stream_security),
                    state.streamSecurity,
                    options.streamSecurityOptions,
                    { state.streamSecurity = it }
                )
            }

            if (state.streamSecurity.isBlank()) {
                return@Column
            }

            FormTextField(
                stringResource(R.string.server_lab_sni),
                state.sni,
                { state.sni = it }
            )
            if (showFingerprint) {
                FormDropdownField(
                    stringResource(R.string.server_lab_stream_fingerprint),
                    state.fingerPrint,
                    options.uTlsOptions,
                    { state.fingerPrint = it }
                )
            }

            if (state.streamSecurity == TLS) {
                if (showAllowInsecure) {
                    SettingsSwitchItem(
                        title = stringResource(R.string.server_lab_allow_insecure),
                        checked = state.allowInsecure,
                        onCheckedChange = { state.allowInsecure = it }
                    )
                }
                FormTextField(
                    label = stringResource(R.string.silco_spoof_sni),
                    value = state.spoofSni,
                    onValueChange = { state.spoofSni = it },
                    supportingText = stringResource(R.string.silco_spoof_sni_summary)
                )
                if (state.spoofSni.isNotBlank()) {
                    SettingsSwitchItem(
                        title = stringResource(R.string.silco_spoof_sni_fragment),
                        summary = stringResource(R.string.silco_spoof_sni_fragment_summary),
                        checked = state.spoofSniFragment,
                        onCheckedChange = { state.spoofSniFragment = it }
                    )
                }
                FormDropdownField(
                    stringResource(R.string.server_lab_stream_alpn),
                    state.alpn,
                    options.alpnOptions,
                    { state.alpn = it }
                )
                if (showEchConfigList) {
                    FormTextField(
                        stringResource(R.string.server_lab_ech_config_list),
                        state.echConfigList,
                        { state.echConfigList = it }
                    )
                }
                FormTextField(
                    stringResource(R.string.server_lab_verify_peer_cert_by_name),
                    state.verifyPeerCertByName,
                    { state.verifyPeerCertByName = it }
                )
                FormTextField(
                    stringResource(R.string.server_lab_pinned_ca256),
                    state.pinnedCA256,
                    { state.pinnedCA256 = it }
                )
                Button(
                    onClick = { viewModel.fetchCertificateFingerprint(buildProfileItem(), state) },
                    enabled = !state.isFetchingCert,
                    modifier = Modifier
                        .padding(start = 16.dp)
                        .then(LocalEditorFocus.current?.target() ?: Modifier)
                ) {
                    Text(stringResource(R.string.pinned_ca256_action_fetch))
                }
            } else if (state.streamSecurity == REALITY) {
                FormTextField(
                    stringResource(R.string.server_lab_public_key),
                    state.publicKeyReality,
                    { state.publicKeyReality = it }
                )
                FormTextField(
                    stringResource(R.string.server_lab_short_id),
                    state.shortId,
                    { state.shortId = it }
                )
                FormTextField(
                    stringResource(R.string.server_lab_spider_x),
                    state.spiderX,
                    { state.spiderX = it }
                )
                FormTextField(
                    stringResource(R.string.server_lab_mldsa65_verify),
                    state.mldsa65Verify,
                    { state.mldsa65Verify = it }
                )
            }
        }
    }

    protected fun validateBasicConfig(state: ServerUiState): Boolean {
        return viewModel.validateBasicConfig(state)
    }

    protected open fun validateProtocolConfig(config: ProfileItem): Boolean = true

    protected open fun validateCommonConfig(state: ServerUiState, config: ProfileItem): Boolean {
        return viewModel.validateCommonConfig(state, config)
    }

    protected fun saveServer(state: ServerUiState): Boolean {
        return viewModel.saveServer(
            editGuid = editGuid,
            isRunning = isRunning,
            subscriptionId = subscriptionId,
            state = state,
            initialConfig = initialConfig,
            validateProtocolConfig = ::validateProtocolConfig,
            onSaved = { savedGuid, running ->
                finishSaved(savedGuid, running)
            }
        )
    }

    @Composable
    protected fun ServerEditorScaffold(
        title: String,
        onSaveClick: () -> Unit,
        shareState: ServerUiState? = null,
        content: @Composable ColumnScope.() -> Unit
    ) {
        var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
        val scrollState = rememberScrollState()
        val focus = rememberEditorFocus()
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            topBar = {
                AppTopBar(
                    title = title,
                    onBackClick = { finish() },
                    navigationIcon = {
                        IconButton(onClick = ::finish, modifier = focus.target()) {
                            Icon(painterResource(R.drawable.ic_arrow_back_24dp), stringResource(R.string.acc_back))
                        }
                    },
                    actions = {
                        if (shareState != null) {
                            val hasChain = shareState.chainAfterGuid.isNotBlank() ||
                                (shareState.chainAfterRemarks.isNotBlank() && shareState.chainAfterRemarks != com.v2ray.ang.core.SilcoChain.ALONE_MARKER)
                            IconButton(
                                onClick = { shareConfig(shareState) },
                                modifier = focus.target()
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_share_24dp),
                                    stringResource(
                                        if (hasChain) R.string.silco_share_with_chain
                                        else R.string.title_configuration_share
                                    )
                                )
                            }
                        }
                        if (editGuid.isNotEmpty() && !isRunning) {
                            IconButton(onClick = { showDeleteDialog = true }, modifier = focus.target()) {
                                Icon(
                                    painterResource(R.drawable.ic_delete_24dp),
                                    stringResource(R.string.acc_delete)
                                )
                            }
                        }
                        IconButton(onClick = onSaveClick, modifier = focus.target()) {
                            Icon(
                                painterResource(R.drawable.ic_fab_check),
                                stringResource(R.string.acc_save)
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(scrollState)
                    .verticalScrollbar(scrollState)
                    .padding(bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompositionLocalProvider(LocalEditorFocus provides focus) { content() }
                NavigationBarsSpacer()
            }
        }
        if (showDeleteDialog) {
            DeleteConfirmDialog(
                message = stringResource(R.string.confirm_delete_profile),
                itemName = initialConfig.remarks,
                onConfirm = {
                    showDeleteDialog = false
                    deleteServer(editGuid)
                },
                onDismiss = { showDeleteDialog = false }
            )
        }
    }

    /**
     * Shares this config together with its chain as one
     * silcong://c/ link (current unsaved edits included; Alone
     * shares just the config). The link is also copied, so it can
     * be pasted even if the share sheet is dismissed. Importing it
     * in SilcoNG recreates both configs with the chain wired.
     */
    private fun shareConfig(state: ServerUiState) {
        val result = AngConfigManager.shareChainLinkResult(
            state.toProfileItem(initialConfig), editGuid
        )
        val link = result.link
        if (link.isBlank()) {
            toastError(
                when (result.error) {
                    AngConfigManager.ShareChainError.MAIN_LOCKED ->
                        R.string.silco_share_chain_locked
                    AngConfigManager.ShareChainError.SYSTEM_HOP ->
                        R.string.silco_share_chain_system
                    AngConfigManager.ShareChainError.UNSUPPORTED ->
                        R.string.silco_share_chain_unsupported
                    else -> R.string.silco_share_chain_failed
                }
            )
            return
        }
        Utils.setClipboard(this, link)
        val hasChain = state.chainAfterGuid.isNotBlank() ||
            (state.chainAfterRemarks.isNotBlank() && state.chainAfterRemarks != com.v2ray.ang.core.SilcoChain.ALONE_MARKER)
        val title = getString(
            if (hasChain) R.string.silco_share_with_chain
            else R.string.title_configuration_share
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, link)
        }
        startActivity(Intent.createChooser(intent, title))
    }

    private fun deleteServer(guid: String) {
        viewModel.deleteServer(guid) { deletedGuid ->
            finishDeleted(deletedGuid)
        }
    }
}
