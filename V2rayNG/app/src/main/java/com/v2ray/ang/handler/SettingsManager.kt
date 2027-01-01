package com.v2ray.ang.handler

import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import android.text.TextUtils
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.AppConfig.GEOIP_PRIVATE
import com.v2ray.ang.AppConfig.GEOSITE_PRIVATE
import com.v2ray.ang.AppConfig.TAG_DIRECT
import com.v2ray.ang.AppConfig.VPN
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.ensureUniqueIds
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.RoutingType
import com.v2ray.ang.enums.VpnInterfaceAddressConfig
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.handler.MmkvManager.decodeAllServerList
import com.v2ray.ang.handler.MmkvManager.decodeServerConfig
import com.v2ray.ang.handler.MmkvManager.decodeSubsList
import com.v2ray.ang.handler.MmkvManager.decodeSubscription
import com.v2ray.ang.handler.MmkvManager.encodeSubscription
import com.v2ray.ang.handler.MmkvManager.removeSubscription
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import java.io.File
import java.io.FileOutputStream
import kotlin.random.Random

object SettingsManager {

    private const val ROUTING_IRAN_DEFAULT_MIGRATED = "routing_iran_default_migrated_v1"
    internal const val SPEED_AUTO_SORT_DEFAULT_ON_MIGRATED = "speed_auto_sort_default_on_migrated_v1"

    /**
     * SETTING-store keys a settings reset must keep: selected tab,
     * one-time migration markers (re-running them would undo the
     * reset), user data that is not a setting (favourites, config
     * health, smart history, Emergency source hash, learned
     * gateways/regions, scan results) and account identity
     * (WARP registration/license, Psiphon personal inproxy IDs).
     * Everything else — app, Psiphon, WARP, CDN, chain, per-app
     * and routing preferences — returns to its default.
     */
    internal val SETTINGS_RESET_PRESERVE_KEYS = setOf(
        AppConfig.CACHE_SUBSCRIPTION_ID,
        AppConfig.PREF_APP_LOCALE_MIGRATED,
        ROUTING_IRAN_DEFAULT_MIGRATED,
        SPEED_AUTO_SORT_DEFAULT_ON_MIGRATED,
        "hysteria2_pin_sha256_migrated",
        "proxy_chain_profile_list_migrated",
        "server_list_to_subscriptions_migrated",
        "silco_favourite_guids",
        "silco_pinned_configs",
        "silco_config_health",
        "silco_smart_history",
        "silco_emergency_source_hash",
        "silco_emergency_local_registry",
        AppConfig.CACHE_SILCO_SUB_LINK_COUNTER,
        "silco_last_guid",
        "silco_last_ping",
        "silco_ping_samples",
        "silco_ping_timeout",
        "silco_warp_reg_id",
        "silco_warp_reg_token",
        "silco_warp_registered_host",
        "silco_warp_license",
        "silco_warp_last_good",
        "silco_aether_last_gateway",
        "silco_psi_wild_last_region",
        "silco_psi_wild_last_strategy",
        "silco_psi_inproxy_personal_ids",
        "silco_psi_share_personal_ids",
        "silco_cdn_host_results",
        "silco_cdn_ip_results"
    )

    /**
     * Resets all settings to defaults: app, Psiphon, WARP, CDN,
     * chain/subscription, per-app and routing (Iran preset;
     * user-locked routing rules are kept, as with a preset
     * import). Configs, subscriptions and Emergency are kept.
     * Returns false without changing anything if the routing
     * preset cannot be read.
     */
    fun resetSettingsToDefault(context: Context): Boolean {
        val preset = getPresetRoutingRulesets(context, RoutingType.WHITE_IRAN) ?: return false
        val locked = MmkvManager.decodeRoutingRulesets()
            ?.filter { it.locked == true }
            .orEmpty()
        MmkvManager.clearSettingsExcept(SETTINGS_RESET_PRESERVE_KEYS)
        // The in-memory mode StateFlow survives the store clear:
        // without this the app kept connecting by the pre-reset
        // lane while Settings showed Default.
        runCatching { com.v2ray.ang.core.SilcoConnect.resetMode() }
        ensureDefaultSettings()
        val rules = (locked + preset).toMutableList()
        rules.ensureUniqueIds()
        if (!MmkvManager.encodeRoutingRulesets(rules)) return false
        MmkvManager.encodeSettings(ROUTING_IRAN_DEFAULT_MIGRATED, true)
        MmkvManager.encodeSettings(SPEED_AUTO_SORT_DEFAULT_ON_MIGRATED, true)
        // Emergency health check defaults to off: cancel its worker.
        EmergencyHealthWorker.schedule(context, replace = true)
        SettingsChangeManager.makeRestartService()
        SettingsChangeManager.makeSetupGroupTab()
        return true
    }

    /** One settings section a scoped reset/search applies to. */
    enum class LaneSettingsScope(
        val prefixes: List<String>,
        val preserve: Set<String>
    ) {
        PSIPHON(
            // CDN Fronting lives on the Psiphon screen, so its
            // reset covers it too (enable, clean IP, front host,
            // scan results) — nothing on that screen stays behind.
            listOf("silco_psi_", "silco_cdn_"),
            setOf(
                "silco_psi_inproxy_personal_ids",
                "silco_psi_share_personal_ids",
                "silco_psi_wild_last_region",
                "silco_psi_wild_last_strategy"
            )
        ),
        WARP(
            listOf("silco_warp_", "silco_aether_"),
            setOf(
                "silco_warp_reg_id",
                "silco_warp_reg_token",
                "silco_warp_registered_host",
                "silco_warp_license",
                "silco_warp_last_good",
                "silco_aether_last_gateway"
            )
        ),
        CDN(
            listOf("silco_cdn_"),
            emptySet()
        )
    }

    /**
     * Resets only [scope]'s settings to default. Identity
     * (WARP registration/license, Psiphon personal inproxy IDs),
     * learned gateways/regions are kept;
     * every other section, configs, subscriptions and Emergency
     * are untouched. Psiphon behaviour/code is not changed, only
     * its stored preferences return to default.
     */
    fun resetLaneSettingsToDefault(scope: LaneSettingsScope): Int {
        val removed = MmkvManager.clearSettingsScoped(scope.prefixes, scope.preserve)
        SettingsChangeManager.makeRestartService()
        return removed
    }

    fun initApp(context: Context) {
        ensureDefaultSettings()
        migrateSpeedDisplayAndAutoSortOn()
        //ensureDefaultSubscription()
        initRoutingRulesets(context)
        migrateServerListToSubscriptions()
    }

    /**
     * One-time switch-on of speed display and auto sort after testing for
     * every install, including ones that stored false under the old
     * defaults. The marker is written in the same step, so a user who
     * turns either setting off afterwards keeps it off. Fresh installs
     * also land here and store both as on. On a partial write failure the
     * previous values are restored and the migration retries next launch.
     */
    internal fun migrateSpeedDisplayAndAutoSortOn(
        readBool: (String, Boolean) -> Boolean = MmkvManager::decodeSettingsBool,
        writeBool: (String, Boolean) -> Boolean = MmkvManager::encodeSettings
    ) {
        if (readBool(SPEED_AUTO_SORT_DEFAULT_ON_MIGRATED, false)) {
            return
        }
        val previousSpeed = readBool(AppConfig.PREF_SPEED_ENABLED, AppConfig.DEFAULT_SPEED_ENABLED)
        val previousAutoSort = readBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, AppConfig.DEFAULT_AUTO_SORT_AFTER_TEST)
        if (!writeBool(AppConfig.PREF_SPEED_ENABLED, true)) {
            return
        }
        if (!writeBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, true)) {
            writeBool(AppConfig.PREF_SPEED_ENABLED, previousSpeed)
            return
        }
        if (!writeBool(SPEED_AUTO_SORT_DEFAULT_ON_MIGRATED, true)) {
            writeBool(AppConfig.PREF_SPEED_ENABLED, previousSpeed)
            writeBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, previousAutoSort)
        }
    }

    /**
     * Initialize routing rulesets.
     * @param context The application context.
     */
    private fun initRoutingRulesets(context: Context) {
        val exist = MmkvManager.decodeRoutingRulesets()
        if (exist.isNullOrEmpty()) {
            // Fresh install: Iran default (Iranian sites direct, ads blocked,
            // everything else via proxy).
            val rulesetList = getPresetRoutingRulesets(context)
            MmkvManager.encodeRoutingRulesets(rulesetList)
            MmkvManager.encodeSettings(ROUTING_IRAN_DEFAULT_MIGRATED, true)
            return
        }
        migrateRoutingRulesetsToIranDefault(context, exist)
    }

    /**
     * One-time move off the old China-first default. Only a stored list that
     * is exactly the old uncustomized default is replaced with the Iran
     * preset; any customized list keeps every rule and only gets legacy
     * Chinese preset names renamed to the current language.
     */
    private fun migrateRoutingRulesetsToIranDefault(context: Context, exist: MutableList<RulesetItem>) {
        if (MmkvManager.decodeSettingsBool(ROUTING_IRAN_DEFAULT_MIGRATED, false)) {
            return
        }
        if (RoutingPresets.isExactLegacyDefault(exist)) {
            val rulesetList = getPresetRoutingRulesets(context) ?: return
            if (!MmkvManager.encodeRoutingRulesets(rulesetList)) return
        } else if (RoutingPresets.renameLegacyRemarks(context, exist)) {
            if (!MmkvManager.encodeRoutingRulesets(exist)) return
        }
        MmkvManager.encodeSettings(ROUTING_IRAN_DEFAULT_MIGRATED, true)
    }

    /**
     * Get preset routing rulesets.
     * @param context The application context.
     * @param type The routing preset type.
     * @return A mutable list of RulesetItem.
     */
    private fun getPresetRoutingRulesets(context: Context, type: RoutingType = RoutingType.WHITE_IRAN): MutableList<RulesetItem>? {
        val assets = Utils.readTextFromAssets(context, type.fileName)
        if (TextUtils.isEmpty(assets)) {
            return null
        }

        val rulesetList = JsonUtil.fromJsonSafe(assets, Array<RulesetItem>::class.java)?.toMutableList()
        // Assets carry canonical English names; store them in the user's language.
        rulesetList?.let { RoutingPresets.localizeRemarks(context, it) }
        return rulesetList
    }

    /**
     * Reset routing rulesets from presets.
     * @param context The application context.
     * @param type The routing preset type.
     * @return The saved rules, including locked entries, or null on failure.
     */
    fun resetRoutingRulesetsFromPresets(context: Context, type: RoutingType): List<RulesetItem>? {
        val rulesetList = getPresetRoutingRulesets(context, type) ?: return null
        return resetRoutingRulesetsCommon(rulesetList)
    }

    /**
     * Reset routing rulesets.
     * @param content The content of the rulesets.
     * @return The saved rules, including locked entries, or null on failure.
     */
    fun resetRoutingRulesets(content: String?): List<RulesetItem>? {
        if (content.isNullOrEmpty()) {
            return null
        }

        try {
            val rulesetList = JsonUtil.fromJsonSafe(content, Array<RulesetItem>::class.java)?.toMutableList()
            if (rulesetList.isNullOrEmpty()) {
                return null
            }

            return resetRoutingRulesetsCommon(rulesetList)
        } catch (e: Exception) {
            LogUtil.e(ANG_PACKAGE, "Failed to reset routing rulesets", e)
            return null
        }
    }

    /**
     * Common method to reset routing rulesets.
     * @param rulesetList The list of rulesets.
     */
    private fun resetRoutingRulesetsCommon(rulesetList: MutableList<RulesetItem>): List<RulesetItem>? {
        val rulesetNew: MutableList<RulesetItem> = mutableListOf()
        MmkvManager.decodeRoutingRulesets()?.forEach { key ->
            if (key.locked == true) {
                rulesetNew.add(key)
            }
        }

        rulesetNew.addAll(rulesetList)
        rulesetNew.ensureUniqueIds()
        return if (MmkvManager.encodeRoutingRulesets(rulesetNew)) rulesetNew else null
    }

    /**
     * Get a routing ruleset by index.
     * @param index The index of the ruleset.
     * @return The RulesetItem.
     */
    fun getRoutingRuleset(index: Int): RulesetItem? {
        if (index < 0) return null

        val rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) return null

        return rulesetList.getOrNull(index)
    }

    /**
     * Save a routing ruleset.
     * @param index The index of the ruleset.
     * @param ruleset The RulesetItem to save.
     */
    fun saveRoutingRuleset(index: Int, ruleset: RulesetItem?) {
        if (ruleset == null) return

        var rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) {
            rulesetList = mutableListOf()
        }

        if (index < 0 || index >= rulesetList.count()) {
            rulesetList.add(0, ruleset)
        } else {
            rulesetList[index] = ruleset
        }
        MmkvManager.encodeRoutingRulesets(rulesetList)
    }

    /**
     * Remove a routing ruleset by index.
     * @param index The index of the ruleset.
     */
    fun removeRoutingRuleset(index: Int) {
        if (index < 0) return

        val rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty() || index >= rulesetList.size) return

        rulesetList.removeAt(index)
        MmkvManager.encodeRoutingRulesets(rulesetList)
    }

    /**
     * Check if routing rulesets bypass LAN.
     * @return True if bypassing LAN, false otherwise.
     */
    fun routingRulesetsBypassLan(): Boolean {
        val vpnBypassLan = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_BYPASS_LAN, AppConfig.DEFAULT_VPN_BYPASS_LAN)
        if (vpnBypassLan == "1") {
            return true
        } else if (vpnBypassLan == "2") {
            return false
        }

        val guid = MmkvManager.getSelectServer() ?: return false
        val config = decodeServerConfig(guid) ?: return false
        if (config.configType == EConfigType.CUSTOM) {
            val raw = MmkvManager.decodeServerRaw(guid) ?: return false
            val v2rayConfig = JsonUtil.fromJsonSafe(raw, V2rayConfig::class.java)
            val exist = v2rayConfig?.routing?.rules?.filter { it.process.isNullOrEmpty() && it.outboundTag == TAG_DIRECT }?.any {
                it.domain?.contains(GEOSITE_PRIVATE) == true || it.ip?.contains(GEOIP_PRIVATE) == true
            }
            return exist == true
        }

        val rulesetItems = MmkvManager.decodeRoutingRulesets()
        val exist = rulesetItems?.filter { it.appliesToAllApps && it.outboundTag == TAG_DIRECT }?.any {
            it.domain?.contains(GEOSITE_PRIVATE) == true || it.ip?.contains(GEOIP_PRIVATE) == true
        }
        return exist == true
    }

    /**
     * Get server via remarks.
     * @param remarks The remarks of the server.
     * @return The ProfileItem.
     */
    fun getProfileEntryViaRemarks(remarks: String?): ProfileEntry? {
        if (remarks.isNullOrEmpty()) {
            return null
        }
        // Lazy: stop decoding at the first match instead of
        // decoding every profile in the app on each lookup.
        return decodeAllServerList().asSequence()
            .mapNotNull { guid -> decodeServerConfig(guid)?.let { ProfileEntry(guid, it) } }
            .firstOrNull { it.profile.remarks == remarks }
    }

    /**
     * Remarks lookup that refuses ambiguity: duplicate remarks
     * (same name in two subs) return null instead of an arbitrary
     * twin, so a chain target is never silently the wrong config.
     * GUID resolution stays primary wherever a GUID is stored.
     */
    fun getUniqueProfileEntryViaRemarks(remarks: String?): ProfileEntry? {
        if (remarks.isNullOrEmpty()) return null
        var found: ProfileEntry? = null
        for (guid in decodeAllServerList()) {
            val profile = decodeServerConfig(guid) ?: continue
            if (profile.remarks != remarks) continue
            if (found != null) return null
            found = ProfileEntry(guid, profile)
        }
        return found
    }

    /**
     * Collects non-empty profile remarks while excluding specific config types.
     */
    fun getProfileRemarks(excludeConfigTypes: Set<EConfigType> = setOf(EConfigType.CUSTOM)): List<String> {
        return decodeAllServerList()
            .asSequence()
            .mapNotNull { guid -> decodeServerConfig(guid) }
            .filter { profile -> profile.configType !in excludeConfigTypes }
            .map { it.remarks.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    /**
     * Removes the subscription.
     * If there are no remaining subscriptions,
     * it creates a new default subscription to ensure that ungroup
     **/
    fun removeSubscriptionWithDefault(subid: String) {
        SubscriptionUpdater.cancelOne(subId = subid)
        // Remove the subscription
        removeSubscription(subid)

        // After removal, check if there are any subscriptions left. If not, create a default subscription.
        val subsList2 = decodeSubsList()
        if (subsList2.isNotEmpty()) {
            return
        }

        val defaultSub = SubscriptionItem(
            remarks = "Default",
        )
        encodeSubscription(DEFAULT_SUBSCRIPTION_ID, defaultSub)
    }

    /**
     * Get the SOCKS port.
     * @return The SOCKS port.
     */
    fun getSocksPort(): Int {
        val port =
            if (IsDynamicSocksPort()) {
                val savedPort = MmkvManager.decodeSettingsInt(AppConfig.PREF_RUNTIME_SOCKS_PORT, 0)
                if (savedPort in 10000..65535) savedPort else refreshRuntimeSocksPort()
            } else {
                Utils.parseInt(MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PORT), AppConfig.PORT_SOCKS.toInt())
            }
        // A persisted out-of-range port (typed in Settings) must not reach
        // the core, where it fails the whole config.
        return (port ?: AppConfig.PORT_SOCKS.toInt()).takeIf { it in 1..65535 }
            ?: AppConfig.PORT_SOCKS.toInt()
    }

    @Synchronized
    fun refreshRuntimeSocksPort(): Int? {
        if (IsDynamicSocksPort()) {
            val newPort = generateRandomSocksPort()
            MmkvManager.encodeSettings(AppConfig.PREF_RUNTIME_SOCKS_PORT, newPort)
            return newPort
        }
        return null
    }

    fun getSocksUsername(): String? {
        return MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_USERNAME)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** First private LAN IPv4 of an up, non-loopback interface. */
    fun lanIpAddress(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.inetAddresses.toList() }
            .mapNotNull { it.hostAddress }
            .firstOrNull { VeloceLogic.isPrivateLanIp(it) }
    }.getOrNull()

    /** Resolved LAN-sharing bind; null means no LAN address found. */
    fun lanSharingBind(): String? = VeloceLogic.resolveBind(
        MmkvManager.decodeSettingsString(AppConfig.PREF_LAN_SHARING_BIND, "lan"),
        lanIpAddress()
    )

    fun lanSharingMode(): VeloceLogic.LanMode = VeloceLogic.lanMode(
        MmkvManager.decodeSettingsString(AppConfig.PREF_LAN_SHARING_MODE, "mixed")
    )

    fun lanSharingPort(): Int {
        val custom = MmkvManager.decodeSettingsString(AppConfig.PREF_LAN_SHARING_PORT)
            ?.trim()?.toIntOrNull()
        return if (custom != null && custom in 1..65534) custom else getSocksPort()
    }

    fun getSocksPassword(): String? {
        return MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PASSWORD)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Get the HTTP port.
     * @return The HTTP port.
     */
    fun getHttpPort(): Int {
        return (getSocksPort() + if (Utils.isXray()) 0 else 1).coerceAtMost(65535)
    }

    private fun IsDynamicSocksPort(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_SOCKS_PORT, false)
    }

    private fun generateRandomSocksPort(): Int {
        return Random.nextInt(10000, 65535)
    }

    /**
     * Initialize assets.
     * @param context The application context.
     * @param assets The AssetManager.
     */
    fun initAssets(context: Context, assets: AssetManager) {
        val extFolder = Utils.userAssetPath(context)

        try {
            val geo = arrayOf(AppConfig.GEOSITE_DAT, AppConfig.GEOIP_DAT, AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT)
            assets.list("")
                ?.filter { geo.contains(it) }
                ?.filter { !File(extFolder, it).exists() }
                ?.forEach {
                    val target = File(extFolder, it)
                    assets.open(it).use { input ->
                        FileOutputStream(target).use { output ->
                            input.copyTo(output)
                        }
                    }
                    LogUtil.i(AppConfig.TAG, "Copied from apk assets folder to ${target.absolutePath}")
                }
        } catch (e: Exception) {
            LogUtil.e(ANG_PACKAGE, "asset copy failed", e)
        }
    }

    /**
     * Get domestic DNS servers from preference.
     * @return A list of domestic DNS servers.
     */
    fun getDomesticDnsServers(): List<String> {
        val domesticDns =
            MmkvManager.decodeSettingsString(AppConfig.PREF_DOMESTIC_DNS) ?: AppConfig.DNS_DIRECT
        val ret = parseDnsServers(domesticDns) { Utils.isPureIpAddress(it) || Utils.isCoreDNSAddress(it) }
        if (ret.isEmpty()) {
            return listOf(AppConfig.DNS_DIRECT)
        }
        return ret
    }

    /**
     * Get remote DNS servers from preference.
     * @return A list of remote DNS servers.
     */
    fun getRemoteDnsServers(): List<String> {
        val remoteDns =
            MmkvManager.decodeSettingsString(AppConfig.PREF_REMOTE_DNS) ?: AppConfig.DNS_PROXY
        val ret = parseDnsServers(remoteDns) { Utils.isPureIpAddress(it) || Utils.isCoreDNSAddress(it) }
        val base = ret.ifEmpty { listOf(AppConfig.DNS_PROXY) }
        // Fast DNS (default off): fast anycast resolvers first,
        // the user's configured DNS stays as fallback. Core queries
        // in parallel once >2 servers exist. Off = untouched.
        if (!MmkvManager.decodeSettingsBool(
                AppConfig.PREF_FAST_DNS_ENABLED,
                AppConfig.DEFAULT_FAST_DNS_ENABLED
            )
        ) {
            return base
        }
        return (listOf("1.1.1.1", "8.8.8.8", "9.9.9.9") + base).distinct()
    }

    /**
     * Get VPN DNS servers from preference.
     * @return A list of VPN DNS servers.
     */
    fun getVpnDnsServers(): List<String> {
        val vpnDns = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_DNS) ?: AppConfig.DNS_VPN
        val ret = parseDnsServers(vpnDns) { Utils.isPureIpAddress(it) }
        // Empty/invalid typed value must not leave the VPN with no DNS.
        return ret.ifEmpty { listOf(AppConfig.DNS_VPN) }
    }

    /**
     * Splits a comma-separated DNS preference into trimmed, valid entries.
     *
     * Users commonly type "1.1.1.1, 8.8.8.8"; without trimming, every entry after the first
     * keeps its leading space and is silently rejected by the address validators.
     *
     * @param raw The raw preference value.
     * @param isValid Predicate applied to each trimmed, non-empty entry.
     * @return The valid entries in their original order.
     */
    internal fun parseDnsServers(raw: String, isValid: (String) -> Boolean): List<String> {
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() && isValid(it) }
    }

    /**
     * Get delay test URL.
     * @param second Whether to use the second URL.
     * @return The delay test URL.
     */
    fun getDelayTestUrl(second: Boolean = false): String {
        return if (second) {
            AppConfig.DELAY_TEST_URL2
        } else {
            // A cleared settings field stores ""; an empty test URL
            // fails every real-ping instead of falling back.
            MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
                ?.trim()?.takeIf { it.isNotEmpty() }
                ?: AppConfig.DELAY_TEST_URL
        }
    }

    /**
     * Get real ping concurrency.
     * @return The number of concurrent real-ping tests (clamped to 1..64).
     */
    /** Values the Settings dropdown actually offers. */
    internal val REAL_PING_CONCURRENCY_ALLOWED = listOf(4, 8, 16, 24, 32, 64)

    /** Nearest dropdown value (ties take the lower, lighter one). */
    internal fun normalizeRealPingConcurrency(value: Int): Int =
        REAL_PING_CONCURRENCY_ALLOWED.minWithOrNull(
            compareBy<Int> { kotlin.math.abs(it - value) }.thenBy { it }
        ) ?: 8

    fun getRealPingConcurrency(): Int {
        val raw = MmkvManager.decodeSettingsString(AppConfig.PREF_REAL_PING_CONCURRENCY)
            ?.trim()?.toIntOrNull() ?: 8
        // A stored value the dropdown cannot show (legacy/import)
        // made Settings display one number while tests ran
        // another: normalize to the nearest allowed and write it
        // back so display and behaviour agree.
        val normalized = normalizeRealPingConcurrency(raw)
        if (normalized != raw) {
            runCatching {
                MmkvManager.encodeSettings(
                    AppConfig.PREF_REAL_PING_CONCURRENCY, normalized.toString()
                )
            }
        }
        return normalized
    }

    /** Values (seconds) the Settings dropdown actually offers. */
    internal val REAL_DELAY_TEST_TIMEOUT_ALLOWED = listOf(5, 10, 15, 20, 30, 45, 60)

    /** Nearest dropdown value (ties take the lower, lighter one). */
    internal fun normalizeRealDelayTestTimeout(value: Int): Int =
        REAL_DELAY_TEST_TIMEOUT_ALLOWED.minWithOrNull(
            compareBy<Int> { kotlin.math.abs(it - value) }.thenBy { it }
        ) ?: 45

    /**
     * Per-config real-delay test timeout in seconds. This caps the
     * whole probe (TCP pre-check, warm request and retries included)
     * in RealPingWorkerService; the native measure call itself keeps
     * its own internal limit. Default 45 preserves prior behaviour.
     */
    fun getRealDelayTestTimeoutSeconds(): Int {
        val raw = MmkvManager.decodeSettingsString(AppConfig.PREF_REAL_DELAY_TEST_TIMEOUT)
            ?.trim()?.toIntOrNull()
            ?: AppConfig.DEFAULT_REAL_DELAY_TEST_TIMEOUT.toInt()
        val normalized = normalizeRealDelayTestTimeout(raw)
        if (normalized != raw) {
            runCatching {
                MmkvManager.encodeSettings(
                    AppConfig.PREF_REAL_DELAY_TEST_TIMEOUT, normalized.toString()
                )
            }
        }
        return normalized
    }

    fun getRealDelayTestTimeoutMs(): Long = getRealDelayTestTimeoutSeconds() * 1_000L

    /** Warm (default): two requests, only the second is reported. Cold: one. */
    fun isWarmDelayTest(): Boolean =
        MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_MODE, "warm") != "cold"

    /**
     * Retrieves the currently selected VPN interface address configuration.
     * This method reads the user's preference for VPN interface addressing and returns
     * the corresponding configuration containing IPv4 and IPv6 addresses.
     *
     * @return The selected VpnInterfaceAddressConfig instance, or the default configuration
     *         if no valid selection is found or if the stored index is invalid.
     */
    fun getCurrentVpnInterfaceAddressConfig(): VpnInterfaceAddressConfig {
        val selectedIndex = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX, "0")?.trim()?.toIntOrNull()
        return VpnInterfaceAddressConfig.getConfigByIndex(selectedIndex ?: 0)
    }

    /**
     * Get the VPN MTU from settings, defaulting to AppConfig.VPN_MTU.
     */
    fun getVpnMtu(): Int {
        return Utils.parseInt(MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_MTU), AppConfig.VPN_MTU)
            .coerceIn(576, 9000)
    }

    /**
     * Check if HEV TUN is being used.
     * @return True if HEV TUN is used, false otherwise.
     */
    fun isUsingHevTun(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_USE_HEV_TUNNEL, true)
    }

    /**
     * Check if VPN mode is enabled.
     * @return True if VPN mode is enabled, false otherwise.
     */
    fun isVpnMode(): Boolean {
        val mode = MmkvManager.decodeSettingsString(AppConfig.PREF_MODE)
        return mode == null || mode == VPN
    }

    /**
     * Check if a root (system-wide) run mode is selected.
     */
    fun isRootMode(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_ROOT_MODE_ENABLE, false)
    }

    /**
     *  Check if process routing can be used.
     */
    fun canUseProcessRouting(): Boolean {
        // Android 10+
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false
        }

        // Must xray tun
        if (isUsingHevTun()) {
            return false
        }

        // Must have route only enabled
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false) == false) {
            return false
        }

        return true
    }

    /**
     * Ensure default settings are present in MMKV.
     */
    private fun ensureDefaultSettings() {
        // Write defaults in the exact order requested by the user
        ensureDefaultValue(AppConfig.PREF_MODE, VPN)
        ensureDefaultValue(AppConfig.PREF_VPN_DNS, AppConfig.DNS_VPN)
        ensureDefaultValue(AppConfig.PREF_VPN_MTU, AppConfig.VPN_MTU.toString())
        ensureDefaultValue(AppConfig.PREF_SOCKS_PORT, AppConfig.PORT_SOCKS)
        ensureDefaultValue(AppConfig.PREF_REMOTE_DNS, AppConfig.DNS_PROXY)
        ensureDefaultValue(AppConfig.PREF_DOMESTIC_DNS, AppConfig.DNS_DIRECT)
        ensureDefaultValue(AppConfig.PREF_DELAY_TEST_URL, AppConfig.DELAY_TEST_URL)
        ensureDefaultValue(AppConfig.PREF_IP_API_URL, AppConfig.IP_API_URL)
        ensureDefaultValue(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT, AppConfig.HEVTUN_RW_TIMEOUT)
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_LENGTH, "50-100")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_INTERVAL, "10-20")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_MAXSPLIT, "10")
        ensureDefaultValue(AppConfig.PREF_HYSTERIA_PORT_HOPPING_INTERVAL, "30")
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL, AppConfig.OBSERVATORY_LEAST_PING_INTERVAL)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL, AppConfig.OBSERVATORY_LEAST_LOAD_INTERVAL)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD, AppConfig.OBSERVATORY_LEAST_LOAD_METHOD)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING, AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING)
        ensureDefaultValue(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT, AppConfig.OBSERVATORY_LEAST_LOAD_TIMEOUT)
    }

    private fun ensureDefaultValue(key: String, default: String) {
        if (MmkvManager.decodeSettingsString(key).isNullOrEmpty()) {
            MmkvManager.encodeSettings(key, default)
        }
    }

    /** Heavy one-time profile scans, run after the first UI frame. */
    fun initDeferred() {
        migrateHysteria2PinSHA256()
        migrateProxyChainProfileList()
    }

    private fun migrateHysteria2PinSHA256() {
        // Check if migration has already been done
        val migrationKey = "hysteria2_pin_sha256_migrated"
        if (MmkvManager.decodeSettingsBool(migrationKey, false)) {
            return
        }

        val serverList = decodeAllServerList()

        for (guid in serverList) {
            val profile = decodeServerConfig(guid) ?: continue
            if (profile.configType != EConfigType.HYSTERIA2) {
                continue
            }
            if (profile.pinSHA256.isNullOrEmpty() || !profile.pinnedCA256.isNullOrEmpty()) {
                continue
            }
            profile.pinnedCA256 = profile.pinSHA256
            profile.pinSHA256 = null
            MmkvManager.encodeServerConfig(guid, profile)
        }

        MmkvManager.encodeSettings(migrationKey, true)
    }

    private fun migrateProxyChainProfileList() {
        // Check if migration has already been done
        val migrationKey = "proxy_chain_profile_list_migrated"
        if (MmkvManager.decodeSettingsBool(migrationKey, false)) {
            return
        }

        val serverList = decodeAllServerList()

        for (guid in serverList) {
            val profile = decodeServerConfig(guid) ?: continue
            if (profile.proxyChainProfiles.isNullOrEmpty() || !profile.proxyChainProfileList.isNullOrEmpty()) {
                continue
            }
            profile.proxyChainProfileList = profile.proxyChainProfiles
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
            profile.proxyChainProfiles = null
            MmkvManager.encodeServerConfig(guid, profile)
        }

        MmkvManager.encodeSettings(migrationKey, true)
    }

    /**
     * Migrates server list from legacy KEY_ANG_CONFIGS to subscription-based storage.
     * This method should be called once during app initialization after the storage structure change.
     * Servers are grouped by their subscriptionId into respective subscription's serverList.
     * Servers without subscription are moved to the default subscription.
     * After migration, KEY_ANG_CONFIGS is removed.
     */
    private fun migrateServerListToSubscriptions() {
        // Check if migration has already been done
        val migrationKey = "server_list_to_subscriptions_migrated"
        if (MmkvManager.decodeSettingsBool(migrationKey, false)) {
            return
        }

        // Ensure default subscription exists before migration
        ensureDefaultSubscription()

        // Read existing server list from legacy KEY_ANG_CONFIGS
        val oldJson = MmkvManager.readLegacyServerList()
        if (oldJson.isNullOrBlank()) {
            // No data to migrate, mark as done
            MmkvManager.encodeSettings(migrationKey, true)
            return
        }

        val guids = JsonUtil.fromJsonSafe(oldJson, Array<String>::class.java) ?: run {
            MmkvManager.encodeSettings(migrationKey, true)
            return
        }

        val subscriptionServerMap = mutableMapOf<String, MutableList<String>>()

        // Group servers by subscription (use default subscription for empty subscriptionId)
        guids.forEach { guid ->
            val config = decodeServerConfig(guid) ?: return@forEach
            val subId = config.subscriptionId.ifEmpty { DEFAULT_SUBSCRIPTION_ID }

            subscriptionServerMap.getOrPut(subId) { mutableListOf() }.add(guid)
        }

        // Update each subscription's serverList (including default subscription)
        subscriptionServerMap.forEach { (subId, serverGuids) ->
            MmkvManager.encodeServerList(serverGuids, subId)
        }


        // Mark migration as complete
        MmkvManager.encodeSettings(migrationKey, true)
    }

    /**
     * Ensures the default subscription exists for ungrouped servers.
     * This subscription is used internally to store servers without a subscription.
     * Made public for migration in SettingsManager.
     */
    private fun ensureDefaultSubscription() {
        if (decodeSubscription(DEFAULT_SUBSCRIPTION_ID) == null) {
            val defaultSub = SubscriptionItem(
                remarks = "Default",
            )
            encodeSubscription(DEFAULT_SUBSCRIPTION_ID, defaultSub)

            // Move to the top
            val subsList = decodeSubsList()
            if (subsList.moveItem(subsList.lastIndex, 0)) {
                MmkvManager.encodeSubsList(subsList)
            }
        }
    }
}
