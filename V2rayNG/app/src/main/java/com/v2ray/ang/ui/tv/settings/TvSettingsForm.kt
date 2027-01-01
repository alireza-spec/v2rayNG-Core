package com.v2ray.ang.ui.tv.settings

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.VPN
import com.v2ray.ang.R
import com.v2ray.ang.enums.Language
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvManager.rememberMmkvBool
import com.v2ray.ang.handler.MmkvManager.rememberMmkvString
import com.v2ray.ang.handler.EmergencyHealthWorker
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.root.RootManager
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.vm.SettingsViewModel

@Composable
internal fun TvSettingsRows.TvSettingsForm(
    viewModel: SettingsViewModel,
    systemVpnSettingsAvailable: Boolean,
    onModeHelpClicked: () -> Unit,
    onSystemVpnSettingsClicked: () -> Unit
) {
    var uiSettingsExpanded by rememberSaveable { mutableStateOf(true) }
    var vpnSettingsExpanded by rememberSaveable { mutableStateOf(true) }
    var coreSettingsExpanded by rememberSaveable { mutableStateOf(true) }
    var fragmentSettingsExpanded by rememberSaveable { mutableStateOf(false) }
    var observatorySettingsExpanded by rememberSaveable { mutableStateOf(false) }
    var advancedSettingsExpanded by rememberSaveable { mutableStateOf(true) }
    var modeSettingsExpanded by rememberSaveable { mutableStateOf(true) }
    var smartSettingsExpanded by rememberSaveable { mutableStateOf(true) }
    var chainSubsSettingsExpanded by rememberSaveable { mutableStateOf(false) }
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }

    var localDns by rememberMmkvBool(AppConfig.PREF_LOCAL_DNS_ENABLED, false)
    var fakeDns by rememberMmkvBool(AppConfig.PREF_FAKE_DNS_ENABLED, false)
    var appendHttpProxy by rememberMmkvBool(AppConfig.PREF_APPEND_HTTP_PROXY, false)
    var vpnDns by rememberMmkvString(AppConfig.PREF_VPN_DNS, "")
    var vpnBypassLan by rememberMmkvString(AppConfig.PREF_VPN_BYPASS_LAN, AppConfig.DEFAULT_VPN_BYPASS_LAN)
    var vpnInterfaceAddress by rememberMmkvString(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX, "0")
    var vpnMtu by rememberMmkvString(AppConfig.PREF_VPN_MTU, "")

    var fragment by rememberMmkvBool(AppConfig.PREF_FRAGMENT_ENABLED, false)
    var fragmentPackets by rememberMmkvString(AppConfig.PREF_FRAGMENT_PACKETS, "tlshello")
    var fragmentLength by rememberMmkvString(AppConfig.PREF_FRAGMENT_LENGTH, "50-100")
    var fragmentInterval by rememberMmkvString(AppConfig.PREF_FRAGMENT_INTERVAL, "10-20")
    var fragmentMaxSplit by rememberMmkvString(AppConfig.PREF_FRAGMENT_MAXSPLIT, "10")
    var hysteriaPortHoppingInterval by rememberMmkvString(AppConfig.PREF_HYSTERIA_PORT_HOPPING_INTERVAL, "30")
    var observatoryLeastPingInterval by rememberMmkvString(AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL, AppConfig.OBSERVATORY_LEAST_PING_INTERVAL)
    var observatoryLeastLoadInterval by rememberMmkvString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL, AppConfig.OBSERVATORY_LEAST_LOAD_INTERVAL)
    var observatoryLeastLoadMethod by rememberMmkvString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD, AppConfig.OBSERVATORY_LEAST_LOAD_METHOD)
    var observatoryLeastLoadSampling by rememberMmkvString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING, AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING)
    var observatoryLeastLoadTimeout by rememberMmkvString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT, AppConfig.OBSERVATORY_LEAST_LOAD_TIMEOUT)

    var mode by rememberMmkvString(AppConfig.PREF_MODE, VPN)
    var enableRootMode by rememberMmkvBool(AppConfig.PREF_ROOT_MODE_ENABLE, false)

    var hevTunLogLevel by rememberMmkvString(AppConfig.PREF_HEV_TUNNEL_LOGLEVEL, AppConfig.DEFAULT_HEV_TUNNEL_LOGLEVEL)
    var hevTunRwTimeout by rememberMmkvString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT, "")
    var useHevTun by rememberMmkvBool(AppConfig.PREF_USE_HEV_TUNNEL, true)

    var enableLocalProxy by rememberMmkvBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true)
    var socksPort by rememberMmkvString(AppConfig.PREF_SOCKS_PORT, "")
    var dynamicSocksPort by rememberMmkvBool(AppConfig.PREF_DYNAMIC_SOCKS_PORT, false)
    var socksUsername by rememberMmkvString(AppConfig.PREF_SOCKS_USERNAME, "")
    var socksPassword by rememberMmkvString(AppConfig.PREF_SOCKS_PASSWORD, "")
    var socksEnableUdp by rememberMmkvBool(AppConfig.PREF_SOCKS_ENABLE_UDP, AppConfig.DEFAULT_SOCKS_ENABLE_UDP)
    var proxySharing by rememberMmkvBool(AppConfig.PREF_PROXY_SHARING, false)

    var confirmRemove by rememberMmkvBool(AppConfig.PREF_CONFIRM_REMOVE, false)
    var doubleColumnDisplay by rememberMmkvBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false)
    var groupAllDisplay by rememberMmkvBool(AppConfig.PREF_GROUP_ALL_DISPLAY, false)
    var language by remember {
        mutableStateOf(
            MmkvManager.decodeSettingsString(AppConfig.PREF_LANGUAGE, "auto") ?: "auto"
        )
    }
    var uiModeNight by rememberMmkvString(AppConfig.PREF_UI_MODE_NIGHT, "0")
    var dynamicColor by rememberMmkvBool(AppConfig.PREF_DYNAMIC_COLOR, false)

    var ipv6Enabled by rememberMmkvBool(AppConfig.PREF_IPV6_ENABLED, false)
    var preferIpv6 by rememberMmkvBool(AppConfig.PREF_PREFER_IPV6, false)
    var sniffingEnabled by rememberMmkvBool(AppConfig.PREF_SNIFFING_ENABLED, true)
    var routeOnlyEnabled by rememberMmkvBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false)
    var remoteDns by rememberMmkvString(AppConfig.PREF_REMOTE_DNS, "")
    var domesticDns by rememberMmkvString(AppConfig.PREF_DOMESTIC_DNS, "")
    var dnsParallelQuery by rememberMmkvBool(AppConfig.PREF_DNS_PARALLEL_QUERY, false)
    var dnsServeStale by rememberMmkvBool(AppConfig.PREF_DNS_SERVE_STALE, false)
    var validateRegion by rememberMmkvBool(AppConfig.PREF_DNS_VALIDATE_REGION, true)
    var dnsHosts by rememberMmkvString(AppConfig.PREF_DNS_HOSTS, "")
    var coreLogLevel by rememberMmkvString(AppConfig.PREF_LOGLEVEL, "warning")
    var outboundResolveMethod by rememberMmkvString(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD, AppConfig.DEFAULT_OUTBOUND_DOMAIN_RESOLVE_METHOD)

    // Silco settings parity with the phone Settings screen:
    // every toggle/default below mirrors mobile exactly.
    var speedEnabled by rememberMmkvBool(AppConfig.PREF_SPEED_ENABLED, AppConfig.DEFAULT_SPEED_ENABLED)
    var killSwitchEnabled by rememberMmkvBool(AppConfig.PREF_KILL_SWITCH_ENABLED, AppConfig.DEFAULT_KILL_SWITCH_ENABLED)
    var allowPlainVless by rememberMmkvBool(AppConfig.PREF_ALLOW_PLAIN_VLESS, AppConfig.DEFAULT_ALLOW_PLAIN_VLESS)
    var fastDnsEnabled by rememberMmkvBool(AppConfig.PREF_FAST_DNS_ENABLED, AppConfig.DEFAULT_FAST_DNS_ENABLED)
    var lanSharingMode by rememberMmkvString(AppConfig.PREF_LAN_SHARING_MODE, "mixed")
    var lanSharingBind by rememberMmkvString(AppConfig.PREF_LAN_SHARING_BIND, "lan")
    var lanSharingPort by rememberMmkvString(AppConfig.PREF_LAN_SHARING_PORT, "")
    var delayTestMode by rememberMmkvString(AppConfig.PREF_DELAY_TEST_MODE, "warm")
    var autoRemoveInvalidAfterTest by rememberMmkvBool(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST, false)
    var autoSortAfterTest by rememberMmkvBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, AppConfig.DEFAULT_AUTO_SORT_AFTER_TEST)
    var autoRealDelayAfterSubscription by rememberMmkvBool(AppConfig.PREF_AUTO_REAL_DELAY_AFTER_SUBSCRIPTION, AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_SUBSCRIPTION)
    var autoRealDelayAfterConfigs by rememberMmkvBool(AppConfig.PREF_AUTO_REAL_DELAY_AFTER_CONFIGS, AppConfig.DEFAULT_AUTO_REAL_DELAY_AFTER_CONFIGS)
    var autoSwitchEnabled by rememberMmkvBool(AppConfig.PREF_AUTO_SWITCH_ENABLED, true)
    var autoSwitchInterval by rememberMmkvString(AppConfig.PREF_AUTO_SWITCH_INTERVAL, "30")
    var autoSwitchFailures by rememberMmkvString(AppConfig.PREF_AUTO_SWITCH_FAILURES, "3")
    var autoSwitchMax by rememberMmkvString(AppConfig.PREF_AUTO_SWITCH_MAX, "5")
    var configHealthEnabled by rememberMmkvBool(AppConfig.PREF_CONFIG_HEALTH_ENABLED, true)
    var realSpeedTestEnabled by rememberMmkvBool(AppConfig.PREF_REAL_SPEED_TEST_ENABLED, true)
    var keepAliveEnabled by rememberMmkvBool(AppConfig.PREF_KEEP_ALIVE_ENABLED, AppConfig.DEFAULT_KEEP_ALIVE_ENABLED)
    var preConnectEnabled by rememberMmkvBool(AppConfig.PREF_PRE_CONNECT_ENABLED, AppConfig.DEFAULT_PRE_CONNECT_ENABLED)
    var autoRetryConnect by rememberMmkvBool(AppConfig.PREF_AUTO_RETRY_CONNECT, AppConfig.DEFAULT_AUTO_RETRY_CONNECT)
    var preferStableConfigs by rememberMmkvBool(AppConfig.PREF_PREFER_STABLE_CONFIGS, AppConfig.DEFAULT_PREFER_STABLE_CONFIGS)
    var disconnectMemoryEnabled by rememberMmkvBool(AppConfig.PREF_DISCONNECT_MEMORY_ENABLED, AppConfig.DEFAULT_DISCONNECT_MEMORY_ENABLED)
    var chainEnabled by rememberMmkvBool(AppConfig.PREF_CHAIN_ENABLED, AppConfig.DEFAULT_CHAIN_ENABLED)
    var chainMaxHops by rememberMmkvString(AppConfig.PREF_CHAIN_MAX_HOPS, AppConfig.DEFAULT_CHAIN_MAX_HOPS)
    var emergencyHealthEnabled by rememberMmkvBool(AppConfig.PREF_EMERGENCY_HEALTH_ENABLED, AppConfig.DEFAULT_EMERGENCY_HEALTH_ENABLED)
    var emergencyHealthInterval by rememberMmkvString(AppConfig.PREF_EMERGENCY_HEALTH_INTERVAL_HOURS, AppConfig.DEFAULT_EMERGENCY_HEALTH_INTERVAL_HOURS)
    var subImportParallelism by rememberMmkvString(AppConfig.PREF_SUBSCRIPTION_IMPORT_PARALLELISM, AppConfig.DEFAULT_SUBSCRIPTION_IMPORT_PARALLELISM)
    var lanSharing by rememberMmkvBool(AppConfig.PREF_ROOT_LAN_SHARING, false)
    val settingsContext = androidx.compose.ui.platform.LocalContext.current

    var isBooted by rememberMmkvBool(AppConfig.PREF_IS_BOOTED, false)
    var delayTestUrl by rememberMmkvString(AppConfig.PREF_DELAY_TEST_URL, "")
    var realPingConcurrency by rememberMmkvString(AppConfig.PREF_REAL_PING_CONCURRENCY, "8")
    var realDelayTestTimeout by rememberMmkvString(AppConfig.PREF_REAL_DELAY_TEST_TIMEOUT, AppConfig.DEFAULT_REAL_DELAY_TEST_TIMEOUT)
    var ipApiUrl by rememberMmkvString(AppConfig.PREF_IP_API_URL, "")

    val isVpn = mode == VPN
    val hevTunEnabled = isVpn && useHevTun
    val localProxyForced = hevTunEnabled
    val effectiveLocalProxy = enableLocalProxy || localProxyForced

    val dynamicColorSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    LaunchedEffect(dynamicColorSupported) {
        if (!dynamicColorSupported && dynamicColor) {
            dynamicColor = false
            ThemeManager.setDynamicColorEnabled(false)
        }
    }

    val languageEntries = Language.languageEntries
    val languageValues = Language.languageValues
    val uiModeNightEntries = stringArrayResource(R.array.ui_mode_night).toList()
    val uiModeNightValues = stringArrayResource(R.array.ui_mode_night_value).toList()
    val bypassLanEntries = stringArrayResource(R.array.vpn_bypass_lan).toList()
    val bypassLanValues = stringArrayResource(R.array.vpn_bypass_lan_value).toList()
    val interfaceAddrEntries = stringArrayResource(R.array.vpn_interface_address).toList()
    val interfaceAddrValues = stringArrayResource(R.array.vpn_interface_address_value).toList()
    val hevLogEntries = stringArrayResource(R.array.hev_tunnel_loglevel).toList()
    val hevLogValues = stringArrayResource(R.array.hev_tunnel_loglevel).toList()
    val coreLogLevelEntries = stringArrayResource(R.array.core_loglevel).toList()
    val coreLogLevelValues = stringArrayResource(R.array.core_loglevel).toList()
    val outboundResolveEntries = stringArrayResource(R.array.outbound_domain_resolve_method).toList()
    val outboundResolveValues = stringArrayResource(R.array.outbound_domain_resolve_method_value).toList()
    val fragmentPacketsEntries = stringArrayResource(R.array.fragment_packets).toList()
    val fragmentPacketsValues = stringArrayResource(R.array.fragment_packets).toList()
    val observatoryLeastLoadMethodEntries = stringArrayResource(R.array.observatory_least_load_method).toList()
    val observatoryLeastLoadMethodValues = stringArrayResource(R.array.observatory_least_load_method).toList()
    val modeEntries = stringArrayResource(R.array.mode_entries).toList()
    val modeValues = stringArrayResource(R.array.mode_value).toList()

    GroupHeader(
        title = stringResource(R.string.title_ui_settings),
        expanded = uiSettingsExpanded,
        onExpandedChange = { uiSettingsExpanded = it }
    )
    if (uiSettingsExpanded) {
        SwitchRow(
            title = stringResource(R.string.title_pref_speed_enabled),
            summary = stringResource(R.string.summary_pref_speed_enabled),
            checked = speedEnabled,
            onCheckedChange = { speedEnabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_confirm_remove),
            summary = stringResource(R.string.summary_pref_confirm_remove),
            checked = confirmRemove,
            onCheckedChange = { confirmRemove = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_double_column_display),
            summary = stringResource(R.string.summary_pref_double_column_display),
            checked = doubleColumnDisplay,
            onCheckedChange = {
                doubleColumnDisplay = it
                SettingsChangeManager.makeSetupGroupTab()
            }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_group_all_display),
            summary = stringResource(R.string.summary_pref_group_all_display),
            checked = groupAllDisplay,
            onCheckedChange = {
                groupAllDisplay = it
                SettingsChangeManager.makeSetupGroupTab()
            }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_dynamic_color),
            summary = stringResource(R.string.summary_pref_dynamic_color),
            checked = dynamicColor,
            enabled = dynamicColorSupported &&
                uiModeNight !in setOf("3", "4", "5", "6"),
            onCheckedChange = {
                dynamicColor = it
                ThemeManager.setDynamicColorEnabled(it)
            }
        )
        ListRow(
            titleRes = R.string.title_language,
            entries = languageEntries,
            values = languageValues,
            selectedValue = language,
            onSelected = {
                language = it
                AppLocaleManager.setApplicationLanguage(it)
            }
        )
        ListRow(
            titleRes = R.string.title_pref_ui_mode_night,
            entries = uiModeNightEntries,
            values = uiModeNightValues,
            selectedValue = uiModeNight,
            onSelected = {
                uiModeNight = it
                ThemeManager.setThemeMode(it)
            }
        )
    }

    GroupHeader(
        title = stringResource(R.string.title_vpn_settings),
        expanded = vpnSettingsExpanded,
        onExpandedChange = { vpnSettingsExpanded = it }
    )
    if (vpnSettingsExpanded) {
        SwitchRow(
            title = stringResource(R.string.title_pref_ipv6_enabled),
            summary = stringResource(R.string.summary_pref_ipv6_enabled),
            checked = ipv6Enabled,
            onCheckedChange = { ipv6Enabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_prefer_ipv6),
            summary = stringResource(R.string.summary_pref_prefer_ipv6),
            checked = preferIpv6,
            enabled = ipv6Enabled,
            onCheckedChange = { preferIpv6 = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_local_dns_enabled),
            summary = stringResource(R.string.summary_pref_local_dns_enabled),
            checked = localDns,
            enabled = isVpn,
            onCheckedChange = { localDns = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_fake_dns_enabled),
            summary = stringResource(R.string.summary_pref_fake_dns_enabled),
            checked = fakeDns,
            enabled = isVpn && localDns,
            onCheckedChange = { fakeDns = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_vpn_dns),
            value = vpnDns,
            enabled = isVpn && !localDns,
            onValueChanged = { vpnDns = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_append_http_proxy),
            summary = stringResource(R.string.summary_pref_append_http_proxy),
            checked = appendHttpProxy,
            enabled = effectiveLocalProxy,
            onCheckedChange = { appendHttpProxy = it }
        )
        ListRow(
            titleRes = R.string.title_pref_vpn_bypass_lan,
            entries = bypassLanEntries,
            values = bypassLanValues,
            selectedValue = vpnBypassLan,
            enabled = isVpn,
            onSelected = { vpnBypassLan = it }
        )
        ListRow(
            titleRes = R.string.title_pref_vpn_interface_address,
            entries = interfaceAddrEntries,
            values = interfaceAddrValues,
            selectedValue = vpnInterfaceAddress,
            enabled = isVpn,
            onSelected = { vpnInterfaceAddress = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_vpn_mtu),
            value = vpnMtu,
            enabled = isVpn,
            keyboardNumber = true,
            onValueChanged = { vpnMtu = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_use_hev_tunnel),
            summary = stringResource(R.string.summary_pref_use_hev_tunnel),
            checked = useHevTun,
            enabled = isVpn,
            onCheckedChange = {
                useHevTun = it
                if (it && !enableLocalProxy) {
                    enableLocalProxy = true
                }
            }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_kill_switch),
            summary = stringResource(R.string.silco_pref_kill_switch_summary),
            checked = killSwitchEnabled,
            onCheckedChange = { killSwitchEnabled = it }
        )
        ListRow(
            titleRes = R.string.title_pref_hev_tunnel_loglevel,
            entries = hevLogEntries,
            values = hevLogValues,
            selectedValue = hevTunLogLevel,
            enabled = hevTunEnabled,
            onSelected = { hevTunLogLevel = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_hev_tunnel_rw_timeout),
            value = hevTunRwTimeout,
            enabled = hevTunEnabled,
            keyboardNumber = true,
            onValueChanged = { hevTunRwTimeout = it }
        )
    }

    GroupHeader(
        title = stringResource(R.string.title_core_settings),
        expanded = coreSettingsExpanded,
        onExpandedChange = { coreSettingsExpanded = it }
    )
    if (coreSettingsExpanded) {
        SwitchRow(
            title = stringResource(R.string.title_pref_sniffing_enabled),
            summary = stringResource(R.string.summary_pref_sniffing_enabled),
            checked = sniffingEnabled,
            onCheckedChange = { sniffingEnabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_route_only_enabled),
            summary = stringResource(R.string.summary_pref_route_only_enabled),
            checked = routeOnlyEnabled,
            onCheckedChange = { routeOnlyEnabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_allow_plain_vless),
            summary = stringResource(R.string.silco_pref_allow_plain_vless_summary),
            checked = allowPlainVless,
            onCheckedChange = { allowPlainVless = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_enable_local_proxy),
            summary = stringResource(R.string.summary_pref_enable_local_proxy),
            checked = enableLocalProxy,
            enabled = !localProxyForced,
            onCheckedChange = {
                if (!localProxyForced) {
                    enableLocalProxy = it
                    if (!it && appendHttpProxy) {
                        appendHttpProxy = false
                    }
                }
            }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_proxy_sharing_enabled),
            summary = stringResource(R.string.summary_pref_proxy_sharing_enabled),
            checked = proxySharing,
            enabled = effectiveLocalProxy,
            onCheckedChange = { proxySharing = it }
        )
        if (proxySharing) {
            ListRow(
                titleRes = R.string.title_pref_lan_sharing_mode,
                entries = listOf(
                    stringResource(R.string.lan_sharing_mode_mixed), "SOCKS", "HTTP"
                ),
                values = listOf("mixed", "socks", "http"),
                selectedValue = lanSharingMode,
                enabled = effectiveLocalProxy,
                onSelected = { lanSharingMode = it }
            )
            ListRow(
                titleRes = R.string.title_pref_lan_sharing_bind,
                entries = listOf(
                    stringResource(R.string.lan_sharing_bind_lan),
                    stringResource(R.string.lan_sharing_bind_all)
                ),
                values = listOf("lan", "all"),
                selectedValue = if (lanSharingBind == "all") "all" else "lan",
                enabled = effectiveLocalProxy,
                onSelected = { lanSharingBind = it }
            )
            EditRow(
                title = stringResource(R.string.title_pref_lan_sharing_bind_custom),
                value = if (lanSharingBind == "lan" || lanSharingBind == "all") ""
                    else lanSharingBind,
                enabled = effectiveLocalProxy,
                onValueChanged = { lanSharingBind = it.trim().ifEmpty { "lan" } }
            )
            EditRow(
                title = stringResource(R.string.title_pref_lan_sharing_port),
                value = lanSharingPort,
                enabled = effectiveLocalProxy,
                keyboardNumber = true,
                onValueChanged = { lanSharingPort = it }
            )
        }
        SwitchRow(
            title = stringResource(R.string.title_pref_dynamic_socks_port),
            summary = stringResource(R.string.summary_pref_dynamic_socks_port),
            checked = dynamicSocksPort,
            enabled = effectiveLocalProxy,
            onCheckedChange = { dynamicSocksPort = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_socks_port),
            value = socksPort,
            enabled = effectiveLocalProxy && !dynamicSocksPort,
            keyboardNumber = true,
            onValueChanged = { socksPort = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_socks_username),
            value = socksUsername,
            enabled = effectiveLocalProxy,
            onValueChanged = { socksUsername = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_socks_password),
            value = socksPassword,
            enabled = effectiveLocalProxy,
            isPassword = true,
            onValueChanged = { socksPassword = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_socks_enable_udp),
            summary = stringResource(R.string.summary_pref_socks_enable_udp),
            checked = socksEnableUdp,
            enabled = effectiveLocalProxy,
            onCheckedChange = { socksEnableUdp = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_fast_dns),
            summary = stringResource(R.string.silco_pref_fast_dns_summary),
            checked = fastDnsEnabled,
            onCheckedChange = { fastDnsEnabled = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_remote_dns),
            value = remoteDns,
            onValueChanged = { remoteDns = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_domestic_dns),
            value = domesticDns,
            onValueChanged = { domesticDns = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_dns_parallel_query),
            summary = stringResource(R.string.summary_dns_parallel_query),
            checked = dnsParallelQuery,
            onCheckedChange = { dnsParallelQuery = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_dns_serve_stale),
            summary = stringResource(R.string.summary_dns_serve_stale),
            checked = dnsServeStale,
            onCheckedChange = { dnsServeStale = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_dns_validate_region),
            summary = stringResource(R.string.summary_pref_dns_validate_region),
            checked = validateRegion,
            onCheckedChange = { validateRegion = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_dns_hosts),
            value = dnsHosts,
            onValueChanged = { dnsHosts = it }
        )
        ListRow(
            titleRes = R.string.title_core_loglevel,
            entries = coreLogLevelEntries,
            values = coreLogLevelValues,
            selectedValue = coreLogLevel,
            onSelected = { coreLogLevel = it }
        )
        ListRow(
            titleRes = R.string.title_outbound_domain_resolve_method,
            entries = outboundResolveEntries,
            values = outboundResolveValues,
            selectedValue = outboundResolveMethod,
            onSelected = { outboundResolveMethod = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_hysteria_port_hopping_interval),
            value = hysteriaPortHoppingInterval,
            onValueChanged = { hysteriaPortHoppingInterval = it }
        )
    }

    GroupHeader(
        title = stringResource(R.string.title_fragment_settings),
        expanded = fragmentSettingsExpanded,
        onExpandedChange = { fragmentSettingsExpanded = it }
    )
    if (fragmentSettingsExpanded) {
        SwitchRow(
            title = stringResource(R.string.title_pref_fragment_enabled),
            checked = fragment,
            onCheckedChange = { fragment = it }
        )
        ListRow(
            titleRes = R.string.title_pref_fragment_packets,
            entries = fragmentPacketsEntries,
            values = fragmentPacketsValues,
            selectedValue = fragmentPackets,
            enabled = fragment,
            onSelected = { fragmentPackets = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_fragment_length),
            value = fragmentLength,
            enabled = fragment,
            onValueChanged = { fragmentLength = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_fragment_interval),
            value = fragmentInterval,
            enabled = fragment,
            onValueChanged = { fragmentInterval = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_fragment_maxsplit),
            value = fragmentMaxSplit,
            enabled = fragment,
            keyboardNumber = true,
            onValueChanged = { fragmentMaxSplit = it }
        )
    }

    GroupHeader(
        title = stringResource(R.string.title_observatory_settings),
        expanded = observatorySettingsExpanded,
        onExpandedChange = { observatorySettingsExpanded = it }
    )
    if (observatorySettingsExpanded) {
        EditRow(
            title = stringResource(R.string.title_pref_observatory_least_ping_interval),
            value = observatoryLeastPingInterval,
            onValueChanged = {
                viewModel.validateObservatoryDuration(it)?.let { value ->
                    observatoryLeastPingInterval = value
                }
            }
        )
        EditRow(
            title = stringResource(R.string.title_pref_observatory_least_load_interval),
            value = observatoryLeastLoadInterval,
            onValueChanged = {
                viewModel.validateObservatoryDuration(it)?.let { value ->
                    observatoryLeastLoadInterval = value
                }
            }
        )
        ListRow(
            titleRes = R.string.title_pref_observatory_least_load_method,
            entries = observatoryLeastLoadMethodEntries,
            values = observatoryLeastLoadMethodValues,
            selectedValue = observatoryLeastLoadMethod,
            onSelected = { observatoryLeastLoadMethod = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_observatory_least_load_sampling),
            value = observatoryLeastLoadSampling,
            keyboardNumber = true,
            onValueChanged = {
                viewModel.validateObservatorySampling(it)?.let { value ->
                    observatoryLeastLoadSampling = value
                }
            }
        )
        EditRow(
            title = stringResource(R.string.title_pref_observatory_least_load_timeout),
            value = observatoryLeastLoadTimeout,
            onValueChanged = {
                viewModel.validateObservatoryDuration(it)?.let { value ->
                    observatoryLeastLoadTimeout = value
                }
            }
        )
    }

    GroupHeader(
        title = stringResource(R.string.title_advanced),
        expanded = advancedSettingsExpanded,
        onExpandedChange = { advancedSettingsExpanded = it }
    )
    if (advancedSettingsExpanded) {
        SwitchRow(
            title = stringResource(R.string.title_pref_is_booted),
            summary = stringResource(R.string.summary_pref_is_booted),
            checked = isBooted,
            onCheckedChange = { isBooted = it }
        )
        if (systemVpnSettingsAvailable) {
            MenuRow(
                title = stringResource(R.string.title_system_vpn_settings),
                subtitle = stringResource(R.string.summary_system_vpn_settings),
                onClick = onSystemVpnSettingsClicked
            )
        }
        EditRow(
            title = stringResource(R.string.title_pref_delay_test_url),
            value = delayTestUrl,
            onValueChanged = { delayTestUrl = it }
        )
        ListRow(
            titleRes = R.string.title_pref_real_ping_concurrency,
            entries = listOf("4", "8", "16", "24", "32", "64"),
            values = listOf("4", "8", "16", "24", "32", "64"),
            selectedValue = realPingConcurrency,
            onSelected = { realPingConcurrency = it }
        )
        ListRow(
            titleRes = R.string.title_pref_real_delay_test_timeout,
            entries = listOf(
                stringResource(R.string.summary_pref_real_delay_test_timeout, "5"),
                stringResource(R.string.summary_pref_real_delay_test_timeout, "10"),
                stringResource(R.string.summary_pref_real_delay_test_timeout, "15"),
                stringResource(R.string.summary_pref_real_delay_test_timeout, "20"),
                stringResource(R.string.summary_pref_real_delay_test_timeout, "30"),
                stringResource(R.string.summary_pref_real_delay_test_timeout, "45"),
                stringResource(R.string.summary_pref_real_delay_test_timeout, "60")
            ),
            values = listOf("5", "10", "15", "20", "30", "45", "60"),
            selectedValue = realDelayTestTimeout,
            onSelected = { realDelayTestTimeout = it }
        )
        ListRow(
            titleRes = R.string.title_pref_delay_test_mode,
            entries = listOf(
                stringResource(R.string.delay_test_mode_warm),
                stringResource(R.string.delay_test_mode_cold)
            ),
            values = listOf("warm", "cold"),
            selectedValue = delayTestMode,
            onSelected = { delayTestMode = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_ip_api_url),
            value = ipApiUrl,
            onValueChanged = { ipApiUrl = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_auto_remove_invalid_after_test),
            summary = stringResource(R.string.summary_pref_auto_remove_invalid_after_test),
            checked = autoRemoveInvalidAfterTest,
            onCheckedChange = { autoRemoveInvalidAfterTest = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_auto_sort_after_test),
            summary = stringResource(R.string.summary_pref_auto_sort_after_test),
            checked = autoSortAfterTest,
            onCheckedChange = { autoSortAfterTest = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_auto_real_delay_after_subscription),
            summary = stringResource(R.string.summary_pref_auto_real_delay_after_subscription),
            checked = autoRealDelayAfterSubscription,
            onCheckedChange = { autoRealDelayAfterSubscription = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_auto_real_delay_after_configs),
            summary = stringResource(R.string.summary_pref_auto_real_delay_after_configs),
            checked = autoRealDelayAfterConfigs,
            onCheckedChange = { autoRealDelayAfterConfigs = it }
        )
        MenuRow(
            title = stringResource(R.string.silco_reset_settings_title),
            subtitle = stringResource(R.string.silco_reset_settings_summary),
            onClick = { showResetConfirm = true }
        )
    }

    GroupHeader(
        title = stringResource(R.string.title_smart_settings),
        expanded = smartSettingsExpanded,
        onExpandedChange = { smartSettingsExpanded = it }
    )
    if (smartSettingsExpanded) {
        SwitchRow(
            title = stringResource(R.string.title_pref_auto_switch_enabled),
            summary = stringResource(R.string.summary_pref_auto_switch_enabled),
            checked = autoSwitchEnabled,
            onCheckedChange = { autoSwitchEnabled = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_auto_switch_interval),
            value = autoSwitchInterval,
            enabled = autoSwitchEnabled,
            keyboardNumber = true,
            onValueChanged = { autoSwitchInterval = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_auto_switch_failures),
            value = autoSwitchFailures,
            enabled = autoSwitchEnabled,
            keyboardNumber = true,
            onValueChanged = { autoSwitchFailures = it }
        )
        EditRow(
            title = stringResource(R.string.title_pref_auto_switch_max),
            value = autoSwitchMax,
            enabled = autoSwitchEnabled,
            keyboardNumber = true,
            onValueChanged = { autoSwitchMax = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_config_health_enabled),
            summary = stringResource(R.string.summary_pref_config_health_enabled),
            checked = configHealthEnabled,
            onCheckedChange = { configHealthEnabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.title_pref_real_speed_test_enabled),
            summary = stringResource(R.string.summary_pref_real_speed_test_enabled),
            checked = realSpeedTestEnabled,
            onCheckedChange = { realSpeedTestEnabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_keep_alive),
            summary = stringResource(R.string.silco_pref_keep_alive_summary),
            checked = keepAliveEnabled,
            onCheckedChange = { keepAliveEnabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_pre_connect),
            summary = stringResource(R.string.silco_pref_pre_connect_summary),
            checked = preConnectEnabled,
            onCheckedChange = { preConnectEnabled = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_auto_retry),
            summary = stringResource(R.string.silco_pref_auto_retry_summary),
            checked = autoRetryConnect,
            onCheckedChange = { autoRetryConnect = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_prefer_stable),
            summary = stringResource(R.string.silco_pref_prefer_stable_summary),
            checked = preferStableConfigs,
            onCheckedChange = { preferStableConfigs = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_disconnect_memory),
            summary = stringResource(R.string.silco_pref_disconnect_memory_summary),
            checked = disconnectMemoryEnabled,
            onCheckedChange = { disconnectMemoryEnabled = it }
        )
    }

    GroupHeader(
        title = stringResource(R.string.silco_chain_subs_settings),
        expanded = chainSubsSettingsExpanded,
        onExpandedChange = { chainSubsSettingsExpanded = it }
    )
    if (chainSubsSettingsExpanded) {
        SwitchRow(
            title = stringResource(R.string.silco_pref_chain_enabled),
            summary = stringResource(R.string.silco_pref_chain_enabled_summary),
            checked = chainEnabled,
            onCheckedChange = { chainEnabled = it }
        )
        ListRow(
            titleRes = R.string.silco_pref_chain_max_hops,
            entries = listOf("1", "2", "3", "4"),
            values = listOf("1", "2", "3", "4"),
            selectedValue = chainMaxHops,
            enabled = chainEnabled,
            onSelected = { chainMaxHops = it }
        )
        SwitchRow(
            title = stringResource(R.string.silco_pref_emergency_health_enabled),
            summary = stringResource(R.string.silco_pref_emergency_health_summary),
            checked = emergencyHealthEnabled,
            onCheckedChange = {
                emergencyHealthEnabled = it
                EmergencyHealthWorker.schedule(settingsContext, replace = true)
            }
        )
        ListRow(
            titleRes = R.string.silco_pref_emergency_health_interval,
            entries = listOf(6, 12, 24, 48).map {
                stringResource(R.string.silco_pref_emergency_health_interval_value, it)
            },
            values = listOf("6", "12", "24", "48"),
            selectedValue = emergencyHealthInterval,
            enabled = emergencyHealthEnabled,
            onSelected = {
                emergencyHealthInterval = it
                EmergencyHealthWorker.schedule(settingsContext, replace = true)
            }
        )
        ListRow(
            titleRes = R.string.silco_pref_sub_import_parallelism,
            entries = listOf("1", "2", "4", "8"),
            values = listOf("1", "2", "4", "8"),
            selectedValue = subImportParallelism,
            onSelected = { subImportParallelism = it }
        )
    }

    GroupHeader(
        title = stringResource(R.string.title_mode_settings),
        expanded = modeSettingsExpanded,
        onExpandedChange = { modeSettingsExpanded = it }
    )
    if (modeSettingsExpanded) {
        ListRow(
            titleRes = R.string.title_mode,
            entries = modeEntries,
            values = modeValues,
            selectedValue = mode,
            onSelected = { mode = it }
        )
        MenuRow(
            title = stringResource(R.string.title_mode_help),
            onClick = onModeHelpClicked
        )
        SwitchRow(
            title = stringResource(R.string.title_root_mode_enabled),
            summary = stringResource(R.string.summary_root_mode_enabled),
            checked = enableRootMode,
            onCheckedChange = { newValue ->
                if (newValue && !RootManager.cachedRoot()) {
                    viewModel.checkAndRequestRoot {
                        enableRootMode = true
                    }
                } else {
                    enableRootMode = newValue
                }
            }
        )
        SwitchRow(
            title = stringResource(R.string.title_root_lan_sharing),
            summary = stringResource(R.string.summary_root_lan_sharing),
            checked = lanSharing,
            enabled = enableRootMode,
            onCheckedChange = { newValue ->
                if (newValue && !RootManager.cachedRoot()) {
                    viewModel.checkAndRequestRoot {
                        lanSharing = true
                    }
                } else {
                    lanSharing = newValue
                }
            }
        )
    }

    if (showResetConfirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = {
                androidx.compose.material3.Text(
                    stringResource(R.string.silco_reset_settings_title)
                )
            },
            text = {
                androidx.compose.material3.Text(
                    stringResource(R.string.silco_reset_settings_confirm)
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    showResetConfirm = false
                    viewModel.resetSettingsToDefault {
                        ThemeManager.refresh()
                        AppLocaleManager.setApplicationLanguage("auto")
                    }
                }) {
                    androidx.compose.material3.Text(
                        stringResource(R.string.silco_reset_default)
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showResetConfirm = false }
                ) {
                    androidx.compose.material3.Text(
                        stringResource(R.string.silco_cancel)
                    )
                }
            }
        )
    }
}
