package com.v2ray.ang.ui.mobile

import androidx.annotation.StringRes
import com.v2ray.ang.R

/**
 * Search index for the Settings screen only: every setting row title
 * plus its description (summary), grouped by its section. Section
 * indexes match the LazyColumn item order in SettingsScreen.
 */
object SettingsSearch {

    data class Entry(
        val section: Int,
        @StringRes val sectionTitle: Int,
        @StringRes val title: Int,
        @StringRes val summary: Int? = null,
        // English title/description/section, so technical terms
        // (DNS, VPN, MTU, SOCKS, fragment...) stay searchable
        // when the app language is Persian or any other language.
        val keywords: String = ""
    )

    val entries: List<Entry> = listOf(
        Entry(0, R.string.title_ui_settings, R.string.title_pref_speed_enabled, R.string.summary_pref_speed_enabled, "Enable speed display Show current speeds in the notification.\nThe icon indicates whether proxy or direct traffic is dominant. UI settings"),
        Entry(0, R.string.title_ui_settings, R.string.title_pref_confirm_remove, R.string.summary_pref_confirm_remove, "Delete config confirmation Whether deleting a config requires a second confirmation by the user UI settings"),
        Entry(0, R.string.title_ui_settings, R.string.title_pref_double_column_display, R.string.summary_pref_double_column_display, "Use two-column layout Display the profile list in two columns to fit more content on screen. UI settings"),
        Entry(0, R.string.title_ui_settings, R.string.title_pref_group_all_display, R.string.summary_pref_group_all_display, "Show an \"All\" group tab Combine profiles from every subscription group in one tab. UI settings"),
        Entry(0, R.string.title_ui_settings, R.string.title_pref_dynamic_color, R.string.summary_pref_dynamic_color, "Enable dynamic color Only works on Android 12+ devices UI settings"),
        Entry(0, R.string.title_ui_settings, R.string.title_language, null, "Language UI settings"),
        Entry(0, R.string.title_ui_settings, R.string.title_pref_ui_mode_night, null, "UI mode settings UI settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_ipv6_enabled, R.string.summary_pref_ipv6_enabled, "Enable IPv6 Add IPv6 address and routes to the VPN interface VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_prefer_ipv6, R.string.summary_pref_prefer_ipv6, "Prefer IPv6 Prefer IPv6 addresses when resolving domain names VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_local_dns_enabled, R.string.summary_pref_local_dns_enabled, "Enable local DNS DNS processed by core‘s DNS module (Recommended if you need routing that bypasses LAN and Iranian addresses) VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_fake_dns_enabled, R.string.summary_pref_fake_dns_enabled, "Enable FakeDNS FakeDNS returns synthetic IP addresses for domain lookups (faster, but may not work with some apps). VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_vpn_dns, null, "VPN DNS (IPv4/IPv6 only) VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_append_http_proxy, R.string.summary_pref_append_http_proxy, "Add HTTP proxy to VPN Allow browsers and supported apps to use the HTTP proxy directly instead of the virtual network interface (Android 10+). VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_vpn_bypass_lan, null, "Bypass LAN in VPN mode VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_vpn_interface_address, null, "VPN Interface Address VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_vpn_mtu, null, "VPN MTU (default 1500) VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_use_hev_tunnel, R.string.summary_pref_use_hev_tunnel, "Use Hev TUN When enabled, TUN will use hev-socks5-tunnel; otherwise, it will use xray-core. VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_hev_tunnel_loglevel, null, "Hev TUN log level VPN Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.title_pref_hev_tunnel_rw_timeout, null, "Hev TUN read/write timeout (seconds; TCP/UDP defaults: 300/60) VPN Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_sniffing_enabled, R.string.summary_pref_sniffing_enabled, "Enable Sniffing Detect destination domains from traffic (enabled by default). Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_route_only_enabled, R.string.summary_pref_route_only_enabled, "Enable routeOnly Use the sniffed domain name for routing only, and keep the target address as the IP address. Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_enable_local_proxy, R.string.summary_pref_enable_local_proxy, "Enable local proxy When disabled, no SOCKS proxy is available, so subscription updates and similar actions cannot use the proxy Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_proxy_sharing_enabled, R.string.summary_pref_proxy_sharing_enabled, "Allow connections from the LAN Other devices can connect to proxy by your IP address through local proxy. Only enable in trusted networks to avoid unauthorized connections Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_lan_sharing_mode, null, "LAN sharing protocol Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_lan_sharing_bind, null, "LAN sharing bind address Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_lan_sharing_bind_custom, null, "Custom bind IP (optional) Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_lan_sharing_port, null, "LAN sharing port Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_lan_sharing_qr, null, "LAN sharing QR code Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_dynamic_socks_port, R.string.summary_pref_dynamic_socks_port, "Enable dynamic local proxy port Use a random local proxy port for each inbound Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_socks_port, null, "Local proxy port Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_socks_username, null, "Local proxy username (optional) Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_socks_password, null, "Local proxy password (optional) Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_socks_enable_udp, R.string.summary_pref_socks_enable_udp, "SOCKS5 UDP SOCKS5 authentication is not fully secure when using UDP. Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_remote_dns, null, "Remote DNS (UDP/TCP/HTTPS/QUIC, optional) Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_domestic_dns, null, "Direct DNS (optional) Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_dns_parallel_query, R.string.summary_dns_parallel_query, "DNS Parallel Query Query multiple DNS servers in parallel and use the fastest response. Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_dns_serve_stale, R.string.summary_dns_serve_stale, "DNS Serve Stale When enabled, reduces DNS lookup waits; expired results are still used while the latest result is fetched. Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_dns_validate_region, R.string.summary_pref_dns_validate_region, "Validate Region Check the region of local DNS results and fall back to remote DNS on mismatch. Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_dns_hosts, null, "DNS host mappings (format: domain:address,…) Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_core_loglevel, null, "Log Level Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_outbound_domain_resolve_method, null, "Outbound domain resolution Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.title_pref_hysteria_port_hopping_interval, null, "Port Hopping Interval (seconds or min-max) Core Settings"),
        Entry(1, R.string.title_vpn_settings, R.string.silco_pref_kill_switch, R.string.silco_pref_kill_switch_summary, "Kill switch block internet VPN drops VPN Settings"),
        Entry(2, R.string.title_core_settings, R.string.silco_pref_allow_plain_vless, R.string.silco_pref_allow_plain_vless_summary, "Allow VLESS without TLS plain VLESS Core Settings"),
        Entry(2, R.string.title_core_settings, R.string.silco_pref_fast_dns, R.string.silco_pref_fast_dns_summary, "Fast DNS Core Settings"),
        Entry(3, R.string.title_fragment_settings, R.string.title_pref_fragment_enabled, null, "Enable Fragment Fragment Settings"),
        Entry(3, R.string.title_fragment_settings, R.string.title_pref_fragment_packets, null, "Fragment Packets Fragment Settings"),
        Entry(3, R.string.title_fragment_settings, R.string.title_pref_fragment_length, null, "Fragment Length (min-max) Fragment Settings"),
        Entry(3, R.string.title_fragment_settings, R.string.title_pref_fragment_interval, null, "Fragment Interval (min-max) Fragment Settings"),
        Entry(3, R.string.title_fragment_settings, R.string.title_pref_fragment_maxsplit, null, "Fragment Max Split Fragment Settings"),
        Entry(4, R.string.title_observatory_settings, R.string.title_pref_observatory_least_ping_interval, null, "leastPing Interval Observatory Settings"),
        Entry(4, R.string.title_observatory_settings, R.string.title_pref_observatory_least_load_interval, null, "leastLoad Interval Observatory Settings"),
        Entry(4, R.string.title_observatory_settings, R.string.title_pref_observatory_least_load_method, null, "leastLoad HTTP method Observatory Settings"),
        Entry(4, R.string.title_observatory_settings, R.string.title_pref_observatory_least_load_sampling, null, "leastLoad Sampling Observatory Settings"),
        Entry(4, R.string.title_observatory_settings, R.string.title_pref_observatory_least_load_timeout, null, "leastLoad Timeout Observatory Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_is_booted, R.string.summary_pref_is_booted, "Connect after device boot Automatically connect to the selected server after the device starts. Android may restrict background starts. Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_system_vpn_settings, R.string.summary_system_vpn_settings, "System VPN settings Open Android VPN settings to configure Always-on VPN, if supported by this device. Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_delay_test_url, null, "Real delay test URL Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_real_ping_concurrency, null, "Concurrent real-delay tests Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_real_delay_test_timeout, null, "Real-delay timeout seconds per config Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_delay_test_mode, null, "Delay test mode Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_ip_api_url, null, "Current connection info test URL Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_auto_remove_invalid_after_test, R.string.summary_pref_auto_remove_invalid_after_test, "Auto delete invalid config after testing Deleted config cannot be recovered. Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_auto_sort_after_test, R.string.summary_pref_auto_sort_after_test, "Auto sort after testing Test results may not be accurate; Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_auto_real_delay_after_subscription, R.string.summary_pref_auto_real_delay_after_subscription, "Auto real delay test after adding a subscription Only the new configs of that subscription are tested; existing pings stay. Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.title_pref_auto_real_delay_after_configs, R.string.summary_pref_auto_real_delay_after_configs, "Auto real delay test after adding configs Only newly added configs are tested; existing pings stay. Advanced Settings"),
        Entry(5, R.string.title_advanced, R.string.silco_reset_settings_title, R.string.silco_reset_settings_summary, "Reset all settings to default restore defaults Advanced Settings"),
        Entry(6, R.string.title_smart_settings, R.string.title_pref_auto_switch_enabled, R.string.summary_pref_auto_switch_enabled, "Auto-switch on disconnect If the config dies, silently move to the next healthy config Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.title_pref_auto_switch_interval, null, "Health check interval (seconds) Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.title_pref_auto_switch_failures, null, "Failures before switching Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.title_pref_auto_switch_max, null, "Maximum auto-switches Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.title_pref_config_health_enabled, R.string.summary_pref_config_health_enabled, "Config health Show health score, last test and failure reason per config Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.title_pref_real_speed_test_enabled, R.string.summary_pref_real_speed_test_enabled, "Real speed test Download, upload and ping under load through the current connection Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.silco_pref_keep_alive, R.string.silco_pref_keep_alive_summary, "Keep connection warm keep alive Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.silco_pref_pre_connect, R.string.silco_pref_pre_connect_summary, "Pre-connect instant connect Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.silco_pref_auto_retry, R.string.silco_pref_auto_retry_summary, "Auto-retry connection Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.silco_pref_prefer_stable, R.string.silco_pref_prefer_stable_summary, "Prefer stable configs least disconnects Smart connection"),
        Entry(6, R.string.title_smart_settings, R.string.silco_pref_disconnect_memory, R.string.silco_pref_disconnect_memory_summary, "Disconnect memory Smart connection"),
        Entry(7, R.string.silco_chain_subs_settings, R.string.silco_pref_chain_enabled, R.string.silco_pref_chain_enabled_summary, "Chain Off: every config connects Alone. Saved Chain choices are kept. Chain & subscriptions"),
        Entry(7, R.string.silco_chain_subs_settings, R.string.silco_pref_chain_max_hops, null, "Maximum chain hops Chain & subscriptions"),
        Entry(7, R.string.silco_chain_subs_settings, R.string.silco_pref_emergency_health_enabled, R.string.silco_pref_emergency_health_summary, "Emergency health check Periodically removes finished Emergency subs and adds fresh ones. Manual Emergency update always works. Chain & subscriptions"),
        Entry(7, R.string.silco_chain_subs_settings, R.string.silco_pref_emergency_health_interval, null, "Emergency check interval Chain & subscriptions"),
        Entry(7, R.string.silco_chain_subs_settings, R.string.silco_pref_sub_import_parallelism, null, "Subscriptions imported at once Chain & subscriptions"),
        Entry(8, R.string.title_mode_settings, R.string.title_mode, null, "Mode Mode Settings"),
        Entry(8, R.string.title_mode_settings, R.string.title_mode_help, null, "Click me for more help Mode Settings"),
        Entry(8, R.string.title_mode_settings, R.string.title_root_mode_enabled, R.string.summary_root_mode_enabled, "Enable root mode (root users) Use root access for low-level transparent proxying. Root mode handles network traffic directly instead of using the Android VPN service. Standard mode, per-app routing, and VPN-related settings do not apply while root mode is enabled. Mode Settings"),
        Entry(8, R.string.title_mode_settings, R.string.title_root_lan_sharing, R.string.summary_root_lan_sharing, "Share VPN with LAN / tethered devices (root users) Route traffic from Wi-Fi hotspot and USB-tethered devices through the VPN. Mode Settings"),
    )

    /**
     * Lowercases and folds Arabic/Persian letter variants and marks so
     * a single typed word (or part of one) matches titles and
     * descriptions as the user types.
     */
    fun normalize(text: String): String =
        text.lowercase()
            .replace('\u064A', '\u06CC') // Arabic yeh -> Persian yeh
            .replace('\u0643', '\u06A9') // Arabic kaf -> Persian kaf
            .replace('\u0629', '\u0647') // teh marbuta -> heh
            .replace("\u200C", "") // ZWNJ
            .replace(Regex("[\\u064B-\\u0652\\u0640]"), "") // harakat, tatweel
            .trim()

    /** Every typed word must appear in the title, description or section. */
    fun matches(query: String, title: String, summary: String?, section: String, keywords: String = ""): Boolean {
        val words = normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val haystack = normalize("$title ${summary.orEmpty()} $section $keywords")
        return words.all { it in haystack }
    }
}
