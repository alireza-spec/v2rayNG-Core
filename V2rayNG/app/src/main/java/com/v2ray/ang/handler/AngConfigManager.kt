package com.v2ray.ang.handler

import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.SubscriptionUsageInfo
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.fmt.CustomFmt
import com.v2ray.ang.fmt.CustomOutboundFmt
import com.v2ray.ang.fmt.HttpFmt
import com.v2ray.ang.fmt.Hysteria2Fmt
import com.v2ray.ang.fmt.HysteriaFmt
import com.v2ray.ang.fmt.MasqueFmt
import com.v2ray.ang.fmt.ShadowsocksFmt
import com.v2ray.ang.fmt.SocksFmt
import com.v2ray.ang.fmt.TrojanFmt
import com.v2ray.ang.fmt.V2rayNFmt
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.fmt.VmessFmt
import com.v2ray.ang.fmt.WireguardFmt
import com.v2ray.ang.util.Base64Util
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.QRCodeDecoder
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Headers
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

object AngConfigManager {

    private data class ParsedProfile(
        val profile: ProfileItem,
        val rawConfig: String? = null,
    )

    // Subscription fetches run in parallel (Semaphore(4) in
    // updateConfigViaSubs), but committing a fetched subscription
    // (parse + store configs + encode the subscription record) is
    // serialized: interleaved commits over the shared profile index
    // are how imports used to resurrect/duplicate rows.
    private val subscriptionCommitLock = Any()
    private const val SUBSCRIPTION_FETCH_PARALLELISM = 4

    // Parser mapping for different config types (lazy initialized)
    private val configFmtParsers: Map<String, (String) -> ProfileItem?> by lazy {
        mapOf(
            EConfigType.VMESS.protocolScheme to VmessFmt::parse,
            EConfigType.SHADOWSOCKS.protocolScheme to ShadowsocksFmt::parse,
            EConfigType.SOCKS.protocolScheme to SocksFmt::parse,
            AppConfig.SOCKS4 to SocksFmt::parse,
            AppConfig.SOCKS5 to SocksFmt::parse,
            EConfigType.TROJAN.protocolScheme to TrojanFmt::parse,
            EConfigType.VLESS.protocolScheme to VlessFmt::parse,
            EConfigType.WIREGUARD.protocolScheme to WireguardFmt::parse,
            EConfigType.HYSTERIA2.protocolScheme to Hysteria2Fmt::parse,
            EConfigType.MASQUE.protocolScheme to MasqueFmt::parse,
            AppConfig.HY2 to Hysteria2Fmt::parse,
            EConfigType.HYSTERIA.protocolScheme to HysteriaFmt::parse,
            EConfigType.HTTP.protocolScheme to HttpFmt::parse,
        )
    }

    /**
     * Shares the configuration to the clipboard.
     *
     * @param context The context.
     * @param guid The GUID of the configuration.
     * @return The result code.
     */
    fun share2Clipboard(context: Context, guid: String): Int {
        if (MmkvManager.isShareLockedProfile(guid)) return -1
        try {
            val conf = shareConfig(guid)
            if (TextUtils.isEmpty(conf)) {
                return -1
            }

            Utils.setClipboard(context, conf)

        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share config to clipboard", e)
            return -1
        }
        return 0
    }

    /**
     * Shares non-custom configurations to the clipboard.
     *
     * @param context The context.
     * @param serverList The list of server GUIDs.
     * @return The number of configurations shared.
     */
    fun shareNonCustomConfigsToClipboard(context: Context, serverList: List<String>): Int {
        try {
            // Unsupported/custom types export as "" and are filtered
            // out here: bulk export never carries garbage lines.
            val links = joinExportableLinks(
                serverList
                    .filter { !MmkvManager.isShareLockedProfile(it) }
                    .map { shareConfig(it) }
            )
            if (links.isNotEmpty()) {
                Utils.setClipboard(context, links.joinToString("\n") + "\n")
            }
            return links.size
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share non-custom configs to clipboard", e)
            return -1
        }
    }

    /** Config types with a real share-link form. CUSTOM, POLICYGROUP,
     *  PROXYCHAIN and CUSTOM_OUTBOUND have none and export as "". */
    internal fun isExportableConfigType(type: EConfigType): Boolean = when (type) {
        EConfigType.VMESS, EConfigType.SHADOWSOCKS, EConfigType.SOCKS,
        EConfigType.VLESS, EConfigType.TROJAN, EConfigType.WIREGUARD,
        EConfigType.HYSTERIA2, EConfigType.MASQUE, EConfigType.HTTP,
        EConfigType.HYSTERIA -> true
        else -> false
    }

    /** Scheme + body, or "" when the body is missing/blank. */
    internal fun exportableShareLink(scheme: String, body: String?): String =
        if (body.isNullOrBlank()) "" else scheme + body

    /** Non-blank share links only, order kept. */
    internal fun joinExportableLinks(links: List<String>): List<String> =
        links.filter { it.isNotBlank() }

    /**
     * Shares the configuration as a QR code.
     *
     * @param guid The GUID of the configuration.
     * @return The QR code bitmap.
     */
    fun share2QRCode(guid: String): Bitmap? {
        if (MmkvManager.isShareLockedProfile(guid)) return null
        try {
            val conf = shareConfig(guid)
            if (TextUtils.isEmpty(conf)) {
                return null
            }
            return QRCodeDecoder.createQRCode(conf)

        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share config as QR code", e)
            return null
        }
    }

    /**
     * Shares the full content of the configuration to the clipboard.
     *
     * @param context The context.
     * @param guid The GUID of the configuration.
     * @return The result code.
     */
    fun shareFullContent2Clipboard(context: Context, guid: String?): Int {
        try {
            if (guid == null || MmkvManager.isShareLockedProfile(guid)) return -1
            val result = CoreConfigManager.getV2rayConfig(context, guid)
            if (result.status) {
                Utils.setClipboard(context, result.content)
            } else {
                return -1
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share full content to clipboard", e)
            return -1
        }
        return 0
    }

    /**
     * Shares the configuration.
     *
     * @param guid The GUID of the configuration.
     * @return The configuration string.
     */
    /** Share link for one config (empty when it cannot be exported). */
    fun shareConfigLink(guid: String): String = shareConfig(guid)

    /**
     * Refreshes only the usage/expiry header values of a subscription.
     * Never touches configs, pings or the running core/VPN, so it is safe
     * while connected. On any failure the last good cached values stay.
     *
     * @return true when fresh header values were stored.
     */
    fun refreshSubscriptionUsage(it: SubscriptionCache): Boolean {
        return try {
            if (it.guid.isEmpty() || it.subscription.isLocal || it.subscription.url.isEmpty()) return false
            val url = HttpUtil.toIdnUrl(it.subscription.url)
            if (!Utils.isValidUrl(url)) return false
            if (!it.subscription.allowInsecureUrl && !Utils.isValidSubUrl(url)) return false
            var usageInfo: SubscriptionUsageInfo? = null
            val capture: (Headers) -> Unit = { headers ->
                usageInfo = SubscriptionInfoParser.parse(
                    userInfo = headers["Subscription-Userinfo"],
                    profileTitle = headers["Profile-Title"],
                    supportUrl = headers["Support-Url"],
                    webPageUrl = headers["Profile-Web-Page-Url"],
                )
            }
            // Through the local proxy first (works while the VPN is up and
            // the panel is filtered), then direct. Body is discarded.
            // When the core is not running nothing listens on the HTTP
            // port, so the proxy attempt is skipped instead of burning
            // its whole timeout before the direct attempt.
            val httpPort = SettingsManager.getHttpPort()
            val attempts = buildList {
                if (isLocalProxyListening(httpPort)) {
                    add(
                        UrlContentRequest(
                            url = url,
                            userAgent = it.subscription.userAgent,
                            requestHeaders = it.subscription.requestHeaders,
                            timeout = 10000,
                            httpPort = httpPort,
                            proxyUsername = SettingsManager.getSocksUsername(),
                            proxyPassword = SettingsManager.getSocksPassword(),
                        )
                    )
                }
                add(
                    UrlContentRequest(
                        url = url,
                        userAgent = it.subscription.userAgent,
                        requestHeaders = it.subscription.requestHeaders,
                        timeout = 10000,
                    )
                )
            }
            for (request in attempts) {
                usageInfo = null
                val body = runCatching {
                    HttpUtil.getUrlContentWithUserAgent(request, capture)
                }.getOrDefault("")
                if (body.isNotEmpty() && usageInfo != null) break
                if (usageInfo != null) break
            }
            val fresh = usageInfo ?: return false
            // Deleted while the fetch was in flight: encoding here
            // would resurrect the subscription (and steal the tab).
            val current = MmkvManager.decodeSubscription(it.guid) ?: return false
            // A response with only title/links carries no usage: keep the
            // last real values and their real fetch time.
            if (!fresh.hasData && current.usageInfo?.hasData == true) return false
            current.usageInfo = fresh
            if (MmkvManager.decodeSubscription(it.guid) == null) return false
            MmkvManager.encodeSubscription(it.guid, current)
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Refresh subscription usage failed", e)
            false
        }
    }

    private fun shareConfig(guid: String): String {
        if (MmkvManager.isShareLockedProfile(guid)) return ""
        try {
            val config = MmkvManager.decodeServerConfig(guid) ?: return ""

            // A chained config shared as a plain URI silently loses
            // its chain. Every share path (single, list/bulk, QR)
            // routes it through silcong://c/ instead; when the chain
            // cannot be shared the link is empty, never a bare URI.
            // Explicit Alone (ALONE_MARKER) is not a chain: it
            // shares as the plain URI below, never via silcong://c/.
            if (!config.chainAfterGuid.isNullOrBlank() ||
                (!config.chainAfterRemarks.isNullOrBlank() &&
                    config.chainAfterRemarks !=
                    com.v2ray.ang.core.SilcoChain.ALONE_MARKER)
            ) {
                return shareChainLinkResult(config, guid).link
            }

            if (!isExportableConfigType(config.configType)) return ""
            val body = when (config.configType) {
                EConfigType.VMESS -> VmessFmt.toUri(config)
                EConfigType.SHADOWSOCKS -> ShadowsocksFmt.toUri(config)
                EConfigType.SOCKS -> SocksFmt.toUri(config)
                EConfigType.VLESS -> VlessFmt.toUri(config)
                EConfigType.TROJAN -> TrojanFmt.toUri(config)
                EConfigType.WIREGUARD -> WireguardFmt.toUri(config)
                EConfigType.HYSTERIA2 -> Hysteria2Fmt.toUri(config)
                EConfigType.MASQUE -> MasqueFmt.toUri(config)
                EConfigType.HTTP -> HttpFmt.toUri(config)
                EConfigType.HYSTERIA -> HysteriaFmt.toUri(config)
                else -> ""
            }
            return exportableShareLink(config.configType.protocolScheme, body)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share config for GUID: $guid", e)
            return ""
        }
    }

    /**
     * Imports a batch of configurations.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return A pair containing the number of configurations and subscriptions imported.
     */
    /**
     * Imports a silcong://s/ link as its own local subscription
     * group (never loose configs); returns configs imported.
     *
     * Naming: a custom name chosen by the link's creator is used
     * exactly; a blank name becomes the next numbered default
     * ("SilcoNG ¹", "SilcoNG ²", ...), climbing on every import
     * and never reusing a number. Synchronized so parallel
     * imports cannot take the same number.
     *
     * Like a normal subscription import, the configs go through
     * importBatchConfig -> saveServerProfiles under the new
     * group, which queues the auto real-delay test for the new
     * configs (Kind.SUBSCRIPTION, default on) and sorts the
     * group best-ping first, dead last, with the list jumping
     * to the top; the new group also becomes the selected tab.
     */
    @Synchronized
    fun importSilcoSubLink(link: String?): Int {
        val decoded = com.v2ray.ang.ui.mobile.SilcoSubLink.decode(link.orEmpty())
            ?: return 0
        val existingRemarks = MmkvManager.decodeSubscriptions()
            .map { it.subscription.remarks }
        val lastUsed = MmkvManager.decodeSettingsInt(
            AppConfig.CACHE_SILCO_SUB_LINK_COUNTER, 0
        )
        val (remarks, usedNumber) =
            com.v2ray.ang.ui.mobile.SilcoSubLink.resolveImportName(
                decoded.name, existingRemarks, lastUsed
            )
        val guid = Utils.getUuid()
        val item = com.v2ray.ang.dto.entities.SubscriptionItem(
            remarks = remarks, url = "", enabled = true,
            autoUpdate = false, isLocal = true
        )
        MmkvManager.encodeSubscription(guid, item)
        val (count, _) = importBatchConfig(
            decoded.configs.joinToString("\n"), guid, false
        )
        if (count <= 0) {
            MmkvManager.removeSubscription(guid)
            return 0
        }
        // Consume the number only once the sub really landed.
        if (usedNumber != null) {
            MmkvManager.encodeSettings(
                AppConfig.CACHE_SILCO_SUB_LINK_COUNTER, usedNumber
            )
        }
        return count
    }

    /** Payload of a silcong://c/ link: main config first, then each
     *  chain hop it dials through, exit first. */
    private data class ChainLinkPayload(
        // SerializedName pins the wire names across R8 builds, so a
        // link shared from one version imports in another.
        @com.google.gson.annotations.SerializedName("v")
        val v: Int = 1,
        @com.google.gson.annotations.SerializedName("profiles")
        val profiles: List<ProfileItem> = emptyList()
    )

    /** Why a chain share could not be built; shown to the user. */
    enum class ShareChainError { MAIN_LOCKED, SYSTEM_HOP, UNSUPPORTED, FAILED }

    data class ShareChainResult(
        val link: String = "",
        val error: ShareChainError? = null
    )

    /**
     * Share link for [main] together with its whole chain
     * (silcong://c/...), or just [main] when it is Alone. A chain
     * reference that cannot be resolved or shared fails with a
     * clear error instead of silently sharing [main] alone. An
     * Emergency chain
     * target is copied as a plain config (Emergency suffix stripped,
     * no subscription), so the recipient imports both configs with
     * the chain wired. Only a locked main config or a system hop
     * (Psiphon/WARP lane profile) is refused, with a clear reason;
     * the chain is never silently dropped from a share.
     */
    fun shareChainLinkResult(main: ProfileItem, mainGuid: String): ShareChainResult {
        return try {
            if (MmkvManager.isShareLockedProfile(main)) {
                return ShareChainResult(error = ShareChainError.MAIN_LOCKED)
            }
            // Walk the chain manually instead of SilcoChain.resolve:
            // resolve stops silently at a system/complex/missing hop
            // (right for connecting, wrong for sharing), which used
            // to share a truncated chain with no warning. Here every
            // referenced hop must be shareable, or the share fails
            // with a clear reason.
            val hops = mutableListOf(
                com.v2ray.ang.dto.entities.ProfileEntry(
                    mainGuid.ifBlank { "__share__" }, main
                )
            )
            val visited = mutableSetOf(hops.first().guid)
            var current = main
            while (true) {
                val guidRef = current.chainAfterGuid?.takeIf { it.isNotBlank() }
                // Explicit Alone ends the walk: the marker is not a
                // remarks reference (looking it up failed the whole
                // share whenever a hop was set to Alone).
                val remarksRef = current.chainAfterRemarks
                    ?.takeIf {
                        it.isNotBlank() &&
                            it != com.v2ray.ang.core.SilcoChain.ALONE_MARKER
                    }
                if (guidRef == null && remarksRef == null) break
                if (hops.size > com.v2ray.ang.core.SilcoChain.MAX_DEPTH) {
                    return ShareChainResult(error = ShareChainError.UNSUPPORTED)
                }
                val next = (guidRef?.let { g ->
                    MmkvManager.decodeServerConfig(g)?.let {
                        com.v2ray.ang.dto.entities.ProfileEntry(g, it)
                    }
                } ?: SettingsManager.getProfileEntryViaRemarks(remarksRef))
                    ?.takeIf { it.guid != mainGuid }
                    ?: return ShareChainResult(error = ShareChainError.FAILED)
                if (next.guid in visited) {
                    return ShareChainResult(error = ShareChainError.UNSUPPORTED)
                }
                if (next.profile.systemProfile == true ||
                    next.profile.remarks in MmkvManager.SYSTEM_REMARKS
                ) return ShareChainResult(error = ShareChainError.SYSTEM_HOP)
                if (next.profile.configType.isComplexType() ||
                    next.profile.configType == EConfigType.CUSTOM ||
                    !isExportableConfigType(next.profile.configType) ||
                    next.profile.server.isNullOrBlank()
                ) return ShareChainResult(error = ShareChainError.UNSUPPORTED)
                visited.add(next.guid)
                hops.add(next)
                current = next.profile
            }
            if (hops.any {
                    !isExportableConfigType(it.profile.configType) ||
                        it.profile.server.isNullOrBlank()
                }
            ) return ShareChainResult(error = ShareChainError.UNSUPPORTED)
            fun sharedRemarks(profile: ProfileItem): String =
                MmkvManager.stripEmergencyBracket(profile.remarks)
                    .ifBlank { profile.server.orEmpty() }
            val profiles = hops.mapIndexed { index, hop ->
                hop.profile.copy(
                    remarks = sharedRemarks(hop.profile),
                    subscriptionId = "",
                    addedTime = 0L,
                    systemProfile = null,
                    chainAfterGuid = null,
                    chainAfterRemarks = hops.getOrNull(index + 1)
                        ?.profile?.let { sharedRemarks(it) }
                )
            }
            val link = com.v2ray.ang.ui.mobile.SilcoChainLink.encode(
                JsonUtil.toJson(ChainLinkPayload(profiles = profiles))
            ).orEmpty()
            if (link.isBlank()) {
                ShareChainResult(error = ShareChainError.FAILED)
            } else {
                ShareChainResult(link = link)
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share config with chain", e)
            ShareChainResult(error = ShareChainError.FAILED)
        }
    }

    fun shareChainLink(main: ProfileItem, mainGuid: String): String =
        shareChainLinkResult(main, mainGuid).link

    /**
     * Imports a silcong://c/ link into [destinationId]: every carried
     * profile is created (deepest chain hop first) and each parent is
     * rewired to the imported hop's GUID, so the recipient gets the
     * same chained setup. Re-importing the same link updates the same
     * profiles in place (identity dedupe), never duplicates. Returns
     * profiles imported, 0 on any failure (partial writes rolled back).
     */
    @Synchronized
    fun importChainLink(link: String?, destinationId: String): Int {
        // Everything inside the try: a crafted payload (null list,
        // null entries, null configType/remarks from Gson) used to
        // crash the caller before the rollback try even started.
        val created = mutableListOf<String>()
        val updatedSnapshots = mutableListOf<Pair<String, ProfileItem>>()
        return try {
            val json = com.v2ray.ang.ui.mobile.SilcoChainLink.decode(link.orEmpty())
                ?: return 0
            val payload = JsonUtil.fromJsonSafe(json, ChainLinkPayload::class.java)
                ?: return 0
            @Suppress("UNCHECKED_CAST")
            val profiles = (payload.profiles as List<ProfileItem?>?)
                ?: return 0
            if (payload.v != 1 || profiles.isEmpty() ||
                profiles.size > com.v2ray.ang.core.SilcoChain.MAX_DEPTH + 1
            ) return 0
            if (profiles.any { profile ->
                    profile == null ||
                        profile.configType == null ||
                        !isExportableConfigType(profile.configType) ||
                        profile.server.isNullOrBlank() ||
                        profile.serverPort?.toIntOrNull()
                            ?.let { it !in 1..65535 } != false ||
                        MmkvManager.isShareLockedProfile(
                            profile.copy(systemProfile = null)
                        )
                }
            ) return 0
            val destination = destinationId.ifBlank {
                AppConfig.DEFAULT_SUBSCRIPTION_ID
            }
            val existingBefore = MmkvManager.decodeServerList(destination).toSet()
            var nextGuid: String? = null
            var nextRemarks: String? = null
            for (rawProfile in profiles.reversed()) {
                val profile = rawProfile!!
                if (profile.remarks == null) profile.remarks = ""
                profile.subscriptionId = destination
                profile.systemProfile = null
                profile.addedTime = System.currentTimeMillis()
                profile.chainAfterGuid = nextGuid
                profile.chainAfterRemarks = nextRemarks
                // encodeServerConfig dedupes by identity and may
                // update an existing profile in place; snapshot it
                // first so a later failure restores it exactly,
                // not just deletes newly created profiles.
                val existingGuid = MmkvManager.decodeServerList(destination)
                    .firstOrNull { existing ->
                        MmkvManager.decodeServerConfig(existing)
                            ?.duplicateIdentity() == profile.duplicateIdentity()
                    }
                if (existingGuid != null &&
                    updatedSnapshots.none { it.first == existingGuid }
                ) {
                    MmkvManager.decodeServerConfig(existingGuid)?.let { old ->
                        val snapshot = JsonUtil.fromJsonSafe(
                            JsonUtil.toJson(old), ProfileItem::class.java
                        )
                        if (snapshot != null) {
                            updatedSnapshots.add(existingGuid to snapshot)
                        }
                    }
                }
                val guid = MmkvManager.encodeServerConfig("", profile)
                if (guid !in existingBefore && guid !in created) {
                    created.add(guid)
                }
                nextGuid = guid
                nextRemarks = profile.remarks
            }
            profiles.size
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to import chain link", e)
            created.forEach {
                runCatching { MmkvManager.removeServer(it, force = true) }
            }
            updatedSnapshots.forEach { (guid, snapshot) ->
                runCatching { MmkvManager.encodeServerConfig(guid, snapshot) }
            }
            0
        }
    }

    fun importBatchConfig(server: String?, subid: String, append: Boolean): Pair<Int, Int> {
        return try {
            var count = parseBatchConfig(Base64Util.decode(server), subid, append)
            if (count <= 0) {
                count = parseBatchConfig(server, subid, append)
            }
            if (count <= 0) {
                count = parseCustomConfigServer(server, subid, append)
            }
            if (count <= 0) {
                // SilcoNG additive import: Clash YAML + SIP008 JSON -> share links.
                val links = SilcoImportParser.toShareLinks(server)
                if (links.isNotEmpty()) {
                    count = parseBatchConfig(links.joinToString("\n"), subid, append)
                }
            }

            // Only the subscriptions this import actually added are
            // fetched; an import never refetches every existing sub.
            var addedSubs = parseBatchSubscription(server)
            if (addedSubs.isEmpty()) {
                addedSubs = parseBatchSubscription(Base64Util.decode(server))
            }
            if (addedSubs.isNotEmpty()) {
                updateConfigViaSubs(addedSubs)
            }

            count to addedSubs.size
        } catch (e: ProfileStorageException) {
            LogUtil.e(AppConfig.TAG, "Failed to store imported profiles", e)
            0 to 0
        } catch (e: Exception) {
            // Import parsers (base64/Clash/SIP008) on hostile or
            // truncated text must fail the import, not crash the
            // caller (Emergency sync / one-tap have no catch).
            LogUtil.e(AppConfig.TAG, "Failed to import batch config", e)
            0 to 0
        }
    }

    /**
     * Parses a batch of subscriptions.
     *
     * @param servers The servers string.
     * @return The number of subscriptions parsed.
     */
    /** Candidate sub URLs that are not already stored, deduplicated. */
    internal fun selectNewSubscriptionUrls(
        candidates: List<String>,
        existingUrls: Set<String>
    ): List<String> {
        val existing = existingUrls.map { Utils.cleanSubscriptionUrl(it) }.toSet()
        return candidates.map { Utils.cleanSubscriptionUrl(it) }
            .distinct().filter { it.isNotEmpty() && it !in existing }
    }

    /** Adds every new subscription link in [servers]; returns only the
     *  subscriptions this call added (existing ones are untouched). */
    private fun parseBatchSubscription(servers: String?): List<SubscriptionCache> {
        try {
            if (servers == null) {
                return emptyList()
            }
            val candidates = servers.lines()
                .map { Utils.cleanSubscriptionUrl(it) }
                .filter { Utils.isValidSubUrl(it) }
            val existingUrls = MmkvManager.decodeSubscriptions()
                .map { it.subscription.url }.toSet()
            return selectNewSubscriptionUrls(candidates, existingUrls)
                .mapNotNull { importUrlAsSubscription(it) }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse batch subscription", e)
        }
        return emptyList()
    }

    /**
     * Parses a batch of configurations.
     *
     * @param servers The servers string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return The number of configurations parsed.
     */
    private fun parseBatchConfig(servers: String?, subid: String, append: Boolean): Int {
        try {
            if (servers == null) {
                return 0
            }
            val subItem = MmkvManager.decodeSubscription(subid)
            // Compile the subscription filter once per batch, not
            // once per config (10k configs = 10k regex compiles).
            // An invalid pattern rejects configs exactly as before.
            val filterPattern = subItem?.filter?.takeIf { it.isNotEmpty() }
            val filterRegex = filterPattern?.let {
                runCatching { Regex(it) }.getOrNull()
            }

            // Parse all configs first (no I/O during parsing)
            val configs = mutableListOf<ProfileItem>()
            val v2raynLines = mutableListOf<String>()

            servers.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .reversed()
                .forEach {
                    if (it.startsWith(AppConfig.V2RAYNFMTS, ignoreCase = true)) {
                        v2raynLines.add(it)
                    } else {
                        val config = parseConfig(it, subid, subItem, filterPattern, filterRegex)
                        if (config != null) {
                            configs.add(config)
                        }
                    }
                }

            val v2raynConfigs = V2rayNFmt.parse(v2raynLines, subid)
            val allConfigs = v2raynConfigs + configs

            if (allConfigs.isNotEmpty()) {
                commitProfiles(
                    configs = allConfigs.map(::ParsedProfile),
                    subid = subid,
                    append = append,
                )
            }

            return allConfigs.size
        } catch (e: ProfileStorageException) {
            throw e
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse batch config", e)
        }
        return 0
    }

    /**
     * Commits parsed profiles before removing the profiles they replace.
     *
     * @param configs The parsed profiles to save.
     * @param subid The subscription ID; blank for an import without a subscription, which replaces nothing.
     * @param append Whether to append to the existing server list.
     */
    private fun commitProfiles(
        configs: List<ParsedProfile>,
        subid: String,
        append: Boolean,
    ) {
        val keyToProfile = linkedMapOf<String, ProfileItem>()
        val rawConfigs = mutableMapOf<String, String>()

        configs.forEach { parsed ->
            val key = Utils.getUuid()
            keyToProfile[key] = parsed.profile
            parsed.rawConfig?.let { raw -> rawConfigs[key] = raw }
        }

        MmkvManager.saveServerProfiles(
            profiles = keyToProfile,
            rawConfigs = rawConfigs,
            subscriptionId = subid,
            // A blank subid stores into the default group, whose profiles no subscription can restore.
            append = append || subid.isBlank(),
        )
    }

    /**
     * Parses a custom configuration server.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return The number of configurations parsed.
     */
    private fun parseCustomConfigServer(server: String?, subid: String, append: Boolean): Int {
        if (server == null) {
            return 0
        }
        if (server.contains("inbounds")
            && server.contains("outbounds")
            && server.contains("routing")
        ) {
            try {
                val serverList: Array<Any> =
                    JsonUtil.fromJson(server, Array<Any>::class.java) ?: arrayOf()

                if (serverList.isNotEmpty()) {
                    val configs = serverList.reversed().map { srv ->
                        val config = CustomFmt.parse(JsonUtil.toJson(srv))
                        config.subscriptionId = subid
                        config.description = generateDescription(config)
                        ParsedProfile(
                            profile = config,
                            rawConfig = JsonUtil.toJsonPretty(srv) ?: "",
                        )
                    }
                    commitProfiles(configs, subid, append)
                    return configs.size
                }
            } catch (e: ProfileStorageException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to parse custom config server JSON array", e)
            }

            try {
                // For compatibility
                val config = CustomFmt.parse(server)
                config.subscriptionId = subid
                config.description = generateDescription(config)
                commitProfiles(
                    configs = listOf(ParsedProfile(config, server)),
                    subid = subid,
                    append = append,
                )
                return 1
            } catch (e: ProfileStorageException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to parse custom config server as single config", e)
            }
            return 0
        } else if (!server.contains("outbounds") && server.contains("protocol")) {
            try {
                val (config, rawOutbound) = CustomOutboundFmt.parse(server)
                config.subscriptionId = subid
                config.description = generateDescription(config)
                commitProfiles(
                    configs = listOf(ParsedProfile(config, rawOutbound)),
                    subid = subid,
                    append = append,
                )
                return 1
            } catch (e: ProfileStorageException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to parse custom outbound", e)
            }
            return 0
        } else if (server.startsWith("[Interface]") && server.contains("[Peer]")) {
            try {
                val config = WireguardFmt.parseWireguardConfFile(server)
                config.subscriptionId = subid
                config.description = generateDescription(config)
                commitProfiles(
                    configs = listOf(ParsedProfile(config, server)),
                    subid = subid,
                    append = append,
                )
                return 1
            } catch (e: ProfileStorageException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to parse WireGuard config file", e)
            }
            return 0
        } else {
            return 0
        }
    }

    /**
     * Parses the configuration from a QR code or string.
     * Only parses and returns ProfileItem, does not save.
     *
     * @param str The configuration string.
     * @param subid The subscription ID.
     * @param subItem The subscription item.
     * @return The parsed ProfileItem or null if parsing fails or filtered out.
     */
    private fun parseConfig(
        str: String?,
        subid: String,
        subItem: SubscriptionItem?,
        filterPattern: String? = null,
        filterRegex: Regex? = null
    ): ProfileItem? {
        try {
            val line = str?.trim()
            if (line.isNullOrEmpty()) {
                return null
            }

            val config = configFmtParsers.firstNotNullOfOrNull { (scheme, parser) ->
                // Scheme case varies in the wild (MASQUE://, VLESS://);
                // normalize it so parsers see their canonical scheme.
                if (line.startsWith(scheme, ignoreCase = true)) {
                    parser(scheme + line.substring(scheme.length))
                } else null
            }

            if (config == null) {
                return null
            }

            // Apply filter (precompiled by the batch caller; an
            // invalid pattern rejects, as the old per-config
            // compile-and-throw did)
            if (filterPattern != null && config.remarks.isNotNullEmpty()) {
                val matched = filterRegex?.containsMatchIn(config.remarks) ?: false
                if (!matched) return null
            }

            config.subscriptionId = subid
            config.description = generateDescription(config)

            return config
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse config", e)
            return null
        }
    }

    /**
     * Updates the configuration via all subscriptions.
     *
     * @return Detailed result of the subscription update operation.
     */
    fun updateConfigViaSubAll(): SubscriptionUpdateResult =
        updateConfigViaSubs(MmkvManager.decodeSubscriptions())

    /**
     * Updates exactly [subscriptions]: fetches run in parallel under
     * the Settings parallelism (default 4), each commit is serialized inside
     * [updateConfigViaSub], and each subscription notifies on its own
     * commit (storage layer), so finished subs show immediately
     * instead of waiting for the slowest fetch. Import paths pass
     * only their newly added subscriptions here.
     */
    fun updateConfigViaSubs(
        subscriptions: List<SubscriptionCache>
    ): SubscriptionUpdateResult {
        val targets = subscriptions.distinctBy { it.guid }
        if (targets.isEmpty()) return SubscriptionUpdateResult()
        return try {
            val parallelism = MmkvManager.decodeSettingsString(
                AppConfig.PREF_SUBSCRIPTION_IMPORT_PARALLELISM,
                AppConfig.DEFAULT_SUBSCRIPTION_IMPORT_PARALLELISM
            )?.toIntOrNull()?.coerceIn(1, 8) ?: SUBSCRIPTION_FETCH_PARALLELISM
            val semaphore = Semaphore(parallelism)
            runBlocking {
                targets.map { subscription ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit { updateConfigViaSub(subscription) }
                    }
                }.awaitAll()
                    .fold(SubscriptionUpdateResult()) { acc, result -> acc + result }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to update subscriptions", e)
            SubscriptionUpdateResult(failureCount = targets.size)
        }
    }

    /** True when something (the running core) listens on the local
     *  HTTP proxy port. Process-agnostic: the core may live in the
     *  main or :daemon process while this runs in :tasks, where
     *  CoreServiceManager.isRunning() cannot see it. */
    private fun isLocalProxyListening(httpPort: Int): Boolean {
        if (httpPort <= 0) return false
        return try {
            Socket().use { it.connect(InetSocketAddress(AppConfig.LOOPBACK, httpPort), 400) }
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Updates the configuration via a subscription.
     *
     * @param it The subscription item.
     * @return Subscription update result.
     */
    fun updateConfigViaSub(it: SubscriptionCache): SubscriptionUpdateResult {
        try {
            // Emergency is updated only by SilcoConnect.syncEmergency
            // (mother links, permanent numbers, whole-sub rule); the
            // generic path would fetch the merged sub.enc and replace
            // the renamed configs with raw names / stale CDN content.
            if (it.subscription.remarks == "Silco Emergency") {
                return SubscriptionUpdateResult(skipCount = 1)
            }
            // Check if disabled
            if (!it.subscription.enabled || it.subscription.isLocal) {
                return SubscriptionUpdateResult(skipCount = 1)
            }

            // Validate subscription info
            if (TextUtils.isEmpty(it.guid)
                || TextUtils.isEmpty(it.subscription.remarks)
                || TextUtils.isEmpty(it.subscription.url)
            ) {
                return SubscriptionUpdateResult(skipCount = 1)
            }

            val url = HttpUtil.toIdnUrl(it.subscription.url)
            if (!Utils.isValidUrl(url)) {
                return SubscriptionUpdateResult(failureCount = 1)
            }
            if (!it.subscription.allowInsecureUrl) {
                if (!Utils.isValidSubUrl(url)) {
                    return SubscriptionUpdateResult(failureCount = 1)
                }
            }
            // Never log the full subscription URL: it carries the
            // panel token. Remarks identify the sub in logs.
            LogUtil.i(AppConfig.TAG, "Updating subscription: ${it.subscription.remarks}")
            val userAgent = it.subscription.userAgent
            val requestHeaders = it.subscription.requestHeaders
            val proxyUsername = SettingsManager.getSocksUsername()
            val proxyPassword = SettingsManager.getSocksPassword()

            // Account info (traffic, expiry, support link) the panel sends in the response headers.
            var usageInfo: SubscriptionUsageInfo? = null
            val captureUsageInfo: (Headers) -> Unit = { headers ->
                usageInfo = SubscriptionInfoParser.parse(
                    userInfo = headers["Subscription-Userinfo"],
                    profileTitle = headers["Profile-Title"],
                    supportUrl = headers["Support-Url"],
                    webPageUrl = headers["Profile-Web-Page-Url"],
                )
            }

            // Proxy attempt only when the core is actually listening;
            // otherwise it just burns 15s before the direct attempt.
            var configText = ""
            val httpPort = SettingsManager.getHttpPort()
            if (isLocalProxyListening(httpPort)) {
                configText = try {
                    HttpUtil.getUrlContentWithUserAgent(
                        UrlContentRequest(
                            url = url,
                            userAgent = userAgent,
                            requestHeaders = requestHeaders,
                            timeout = 15000,
                            httpPort = httpPort,
                            proxyUsername = proxyUsername,
                            proxyPassword = proxyPassword
                        ),
                        captureUsageInfo
                    )
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.ANG_PACKAGE, "Update subscription: proxy not ready or other error", e)
                    ""
                }
            }
            if (configText.isEmpty()) {
                configText = try {
                    HttpUtil.getUrlContentWithUserAgent(
                        UrlContentRequest(
                            url = url,
                            userAgent = userAgent,
                            requestHeaders = requestHeaders
                        ),
                        captureUsageInfo
                    )
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Update subscription: Failed to get URL content with user agent", e)
                    ""
                }
            }
            if (configText.isEmpty()) {
                return SubscriptionUpdateResult(failureCount = 1)
            }

            // Serialized commit: parallel fetches land one at a time.
            return synchronized(subscriptionCommitLock) {
                // Deleted while the fetch was in flight: importing now
                // would resurrect its server list, and encoding the
                // stale snapshot below would resurrect the subscription
                // itself (and steal the selected tab).
                if (MmkvManager.decodeSubscription(it.guid) == null) {
                    return@synchronized SubscriptionUpdateResult(failureCount = 1)
                }
                val count = parseConfigViaSub(configText, it.guid, false)
                if (count > 0) {
                    // Write onto the fresh record, not the pre-fetch
                    // snapshot, so edits made during the fetch survive.
                    val current = MmkvManager.decodeSubscription(it.guid)
                        ?: return@synchronized SubscriptionUpdateResult(failureCount = 1)
                    current.lastUpdated = System.currentTimeMillis()
                    // Keep the last good values if this response carried no headers;
                    // a header-less success must not erase known usage/expiry.
                    val capturedUsageInfo = usageInfo
                    if (capturedUsageInfo != null &&
                        (capturedUsageInfo.hasData || current.usageInfo?.hasData != true)
                    ) current.usageInfo = capturedUsageInfo
                    MmkvManager.encodeSubscription(it.guid, current)
                    LogUtil.i(AppConfig.TAG, "Subscription updated: ${current.remarks}, $count configs")
                    SubscriptionUpdateResult(
                        configCount = count,
                        successCount = 1
                    )
                } else {
                    // Got response but no valid configs parsed
                    SubscriptionUpdateResult(failureCount = 1)
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to update config via subscription", e)
            return SubscriptionUpdateResult(failureCount = 1)
        }
    }

    /**
     * Removes invalid server configurations for a subscription.
     *
     * @param subId The subscription ID.
     */
    fun removeInvalidServer(subId: String, onlyGuids: Set<String>? = null) {
        val serverList = MmkvManager.decodeServerList(subId)
            .filter { onlyGuids == null || it in onlyGuids }
        val invalidServers = serverList.filter {
            val aff = MmkvManager.decodeServerAffiliationInfo(it)
            aff != null && aff.testDelayMillis < 0L
        }
        MmkvManager.removeServers(invalidServers, subId)
    }

    /**
     * Sorts servers by test results for a subscription.
     *
     * @param subId The subscription ID.
     */
    /** Best real ping first; dead (-1), zero and untested last,
     *  relative order kept inside each tier (stable sort). */
    internal fun sortGuidsByDelay(
        guids: List<String>,
        delayOf: (String) -> Long
    ): List<String> {
        // Precompute each delay once: the comparator form re-read
        // MMKV O(n log n) times on a large group.
        val delays = guids.associateWith { guid ->
            val delay = delayOf(guid)
            if (delay <= 0L) Long.MAX_VALUE else delay
        }
        return guids.sortedBy { delays[it] ?: Long.MAX_VALUE }
    }

    fun sortByTestResultsForSub(
        subId: String,
        delayOverrides: Map<String, Long> = emptyMap()
    ) {
        // Read-sort-encode is not atomic: a delete/reorder landing
        // mid-sort must not be undone by encoding the stale list
        // (deleted configs resurrecting). Re-check and re-sort the
        // fresh list instead, bounded.
        repeat(3) {
            val serverList = MmkvManager.decodeServerList(subId)
            if (serverList.isEmpty()) return
            // Pinned configs are tested like the rest but never
            // move: they keep the top slots in pin order.
            val sorted = PinnedManager.sortKeepingPinned(subId, serverList) { rest ->
                sortGuidsByDelay(rest) { guid ->
                    delayOverrides[guid]
                        ?: MmkvManager.decodeServerAffiliationInfo(guid)?.testDelayMillis
                        ?: 0L
                }
            }.toMutableList()
            if (MmkvManager.decodeServerList(subId) == serverList) {
                MmkvManager.encodeServerList(sorted, subId)
                return
            }
        }
        LogUtil.w(AppConfig.TAG, "Sort skipped: server list kept changing for $subId")
    }

    /**
     * Parses the configuration via a subscription.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return The number of configurations parsed.
     */
    private fun parseConfigViaSub(server: String?, subid: String, append: Boolean): Int {
        var count = parseBatchConfig(Base64Util.decode(server), subid, append)
        if (count <= 0) {
            count = parseBatchConfig(server, subid, append)
        }
        if (count <= 0) {
            count = parseCustomConfigServer(server, subid, append)
        }
        return count
    }

    /**
     * Imports a URL as a subscription.
     *
     * @param url The URL.
     * @return The number of subscriptions imported.
     */
    private fun importUrlAsSubscription(rawUrl: String): SubscriptionCache? {
        val url = Utils.cleanSubscriptionUrl(rawUrl)
        val subscriptions = MmkvManager.decodeSubscriptions()
        if (subscriptions.any { Utils.cleanSubscriptionUrl(it.subscription.url) == url }) {
            return null
        }
        val uri = URI(Utils.fixIllegalUrl(rawUrl.trim()))
        val subItem = SubscriptionItem()
        subItem.remarks = uri.fragment?.let { Utils.decodeURIComponent(it) }
            ?.takeIf { it.isNotBlank() } ?: "import sub"
        subItem.url = url
        val guid = Utils.getUuid()
        MmkvManager.encodeSubscription(guid, subItem)
        return SubscriptionCache(guid, subItem)
    }

    /** Generates a description for the profile.
     *
     * @param profile The profile item.
     * @return The generated description.
     */
    fun generateDescription(profile: ProfileItem): String {
        // Hide xxx:xxx:***/xxx.xxx.xxx.***
        val server = profile.server
        val port = profile.serverPort
        if (server.isNullOrBlank() && port.isNullOrBlank()) return ""

        val addrPart = server?.let {
            if (it.contains(":"))
                it.split(":").take(2).joinToString(":", postfix = ":***")
            else
                it.split('.').dropLast(1).joinToString(".", postfix = ".***")
        } ?: ""

        return "$addrPart : ${port ?: ""}"
    }
}
