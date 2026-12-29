package com.v2ray.ang.handler

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.tencent.mmkv.MMKV
import com.tencent.mmkv.MMKVHandler
import com.tencent.mmkv.MMKVLogLevel
import com.tencent.mmkv.MMKVRecoverStrategic
import com.v2ray.ang.AppConfig.CACHE_SUBSCRIPTION_ID
import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.AppConfig.PREF_IS_BOOTED
import com.v2ray.ang.AppConfig.PREF_ROUTING_RULESET
import com.v2ray.ang.AppConfig.TAG
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.entities.AssetUrlCache
import com.v2ray.ang.dto.entities.AssetUrlItem
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.enums.BalancerStrategyType
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.moveGuid
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils

internal class ProfileStorageException(message: String) : IllegalStateException(message)

object MmkvManager {

    //region private

    private const val ID_MAIN = "MAIN"
    private const val ID_PROFILE_FULL_CONFIG = "PROFILE_FULL_CONFIG"
    private const val ID_SERVER_RAW = "SERVER_RAW"
    private const val ID_SERVER_AFF = "SERVER_AFF"
    private const val ID_SUB = "SUB"
    private const val ID_ASSET = "ASSET"
    private const val ID_SETTING = "SETTING"
    private const val KEY_SELECTED_SERVER = "SELECTED_SERVER"
    val SYSTEM_REMARKS = setOf(
        "SilcoNG Psiphon", "SilcoNG WARP", "SilcoNG WARP Aether", "SilcoNG WARP MASQUE",
        "SilcoNG Psiphon → Config", "SilcoNG WARP → Config", "Config → SilcoNG WARP"
    )
    private const val KEY_ANG_CONFIGS = "ANG_CONFIGS"
    private const val KEY_SUB_SERVER_PREFIX = "SUB_SERVERS_"
    private const val KEY_SUB_IDS = "SUB_IDS"
    private const val KEY_WEBDAV_CONFIG = "WEBDAV_CONFIG"

    private val recoveryHandler = object : MMKVHandler {
        override fun onMMKVCRCCheckFail(mmapID: String) =
            recoverFromStorageError(mmapID, "CRC check")

        override fun onMMKVFileLengthError(mmapID: String) =
            recoverFromStorageError(mmapID, "file length check")

        override fun wantLogRedirecting(): Boolean = false

        override fun mmkvLog(
            level: MMKVLogLevel,
            file: String,
            line: Int,
            function: String,
            message: String
        ) = Unit
    }

    private val mainStorage by lazy { MMKV.mmkvWithID(ID_MAIN, MMKV.MULTI_PROCESS_MODE) }
    private val profileFullStorage by lazy { MMKV.mmkvWithID(ID_PROFILE_FULL_CONFIG, MMKV.MULTI_PROCESS_MODE) }
    private val serverRawStorage by lazy { MMKV.mmkvWithID(ID_SERVER_RAW, MMKV.MULTI_PROCESS_MODE) }
    private val serverAffStorage by lazy { MMKV.mmkvWithID(ID_SERVER_AFF, MMKV.MULTI_PROCESS_MODE) }
    private val subStorage by lazy { MMKV.mmkvWithID(ID_SUB, MMKV.MULTI_PROCESS_MODE) }
    private val assetStorage by lazy { MMKV.mmkvWithID(ID_ASSET, MMKV.MULTI_PROCESS_MODE) }
    private val settingsStorage by lazy { MMKV.mmkvWithID(ID_SETTING, MMKV.MULTI_PROCESS_MODE) }

    private inline fun <T> withProfileIndexLock(block: () -> T): T {
        return synchronized(mainStorage) {
            mainStorage.lock()
            try {
                block()
            } finally {
                mainStorage.unlock()
            }
        }
    }

    private fun removeProfilePayloads(guids: Collection<String>) {
        if (guids.isEmpty()) return
        val keys = guids.toTypedArray()
        profileFullStorage.removeValuesForKeys(keys)
        serverAffStorage.removeValuesForKeys(keys)
        serverRawStorage.removeValuesForKeys(keys)
    }

    private fun requireStorageWrite(success: Boolean, message: String) {
        if (!success) throw ProfileStorageException(message)
    }

    private fun persistServerList(serverList: List<String>, subscriptionId: String): Boolean {
        // Pinned configs stay on top of their group: a newly added
        // config (inserted at 0), a sort or a manual move must
        // never displace them.
        val ordered = PinnedManager.applyOrder(subscriptionId, serverList)
        return mainStorage.encode(serverListKey(subscriptionId), JsonUtil.toJson(ordered))
    }

    private fun serverListKey(subscriptionId: String): String {
        return "$KEY_SUB_SERVER_PREFIX${getSubscriptionId(subscriptionId)}"
    }

    /**
     * Returns every server referenced outside the target group, or null if the raw indexes
     * cannot provide a complete view.
     */
    private fun decodeServersReferencedByOtherGroups(subscriptionId: String): Set<String>? {
        val targetKey = serverListKey(subscriptionId)
        val keys = mainStorage.allKeys() ?: return null
        if (targetKey !in keys) return null

        val referencedServers = mutableSetOf<String>()
        for (key in keys) {
            if (!key.startsWith(KEY_SUB_SERVER_PREFIX) || key == targetKey) continue

            val json = mainStorage.decodeString(key)
            if (json.isNullOrBlank()) return null
            val serverIds = JsonUtil.fromJsonSafe(json, Array<String>::class.java) ?: return null
            referencedServers.addAll(serverIds)
        }
        return referencedServers
    }

    //endregion

    /**
     * Initializes MMKV with best-effort recovery so a damaged store is not silently discarded.
     */
    fun initialize(context: Context) {
        val logLevel = if (BuildConfig.DEBUG) {
            MMKVLogLevel.LevelDebug
        } else {
            MMKVLogLevel.LevelInfo
        }
        MMKV.initialize(
            context,
            context.filesDir.resolve("mmkv").absolutePath,
            null,
            logLevel,
            recoveryHandler
        )
    }

    private fun recoverFromStorageError(mmapID: String, error: String): MMKVRecoverStrategic {
        Log.e(TAG, "MMKV $error failed for $mmapID; attempting data recovery")
        return MMKVRecoverStrategic.OnErrorRecover
    }

    //region Server

    /**
     * Reads the legacy server list from KEY_ANG_CONFIGS for migration.
     * This method is for migration purposes only.
     *
     * @return The JSON string of legacy server list, or null if not exists.
     */
    fun readLegacyServerList(): String? {
        return mainStorage.decodeString(KEY_ANG_CONFIGS)
    }


    /**
     * Gets the selected server GUID.
     *
     * @return The selected server GUID.
     */
    fun getSelectServer(): String? {
        return mainStorage.decodeString(KEY_SELECTED_SERVER)
    }

    /**
     * Sets the selected server GUID.
     *
     * @param guid The server GUID.
     */
    fun setSelectServer(guid: String) {
        withProfileIndexLock {
            mainStorage.encode(KEY_SELECTED_SERVER, guid)
        }
        DataChangeBus.notify(DataChangeBus.Reason.SELECTION)
    }

    /**
     * Encodes the server list for a given subscription.
     * Saves to the subscription's serverList (including default subscription for ungrouped servers).
     *
     * @param serverList The list of server GUIDs.
     * @param subscriptionId The subscription ID.
     */
    fun encodeServerList(serverList: MutableList<String>, subscriptionId: String) {
        withProfileIndexLock {
            persistServerList(serverList, subscriptionId)
        }
        DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
    }

    /** Reorder the complete stored index without replacing it with a filtered or stale UI snapshot. */
    internal fun moveServerInGroup(groupId: String, fromGuid: String, toGuid: String): List<String>? =
        withProfileIndexLock {
            val order = decodeServerList(groupId)
            if (!order.moveGuid(fromGuid, toGuid)) return@withProfileIndexLock null
            requireStorageWrite(persistServerList(order, groupId), "Failed to save profile order")
            order
        }


    /**
     * Decodes the server list for a given subscription.
     * If subscriptionId is empty, returns ungrouped servers.
     * Otherwise, returns servers from the specified subscription's serverList.
     *
     * @param subscriptionId The subscription ID.
     * @return The list of server GUIDs.
     */
    fun decodeServerList(subscriptionId: String): MutableList<String> {
        val json = mainStorage.decodeString(serverListKey(subscriptionId))
        return if (json.isNullOrBlank()) {
            mutableListOf()
        } else {
            // A duplicated GUID in a stored index crashed list UIs
            // (duplicate LazyColumn keys); first occurrence wins.
            JsonUtil.fromJsonSafe(json, Array<String>::class.java)
                ?.distinct()?.toMutableList() ?: mutableListOf()
        }
    }

    /**
     * Decodes all server list (merged from all subscriptions including default subscription).
     * Use this when you need the complete server list.
     *
     * @return The list of all server GUIDs.
     */
    fun decodeAllServerList(): MutableList<String> {
        val allServers = mutableListOf<String>()
        val subsList = decodeSubsList()

        // If DEFAULT_SUBSCRIPTION_ID is not in the subscriptions list, add its servers
        if (!subsList.contains(DEFAULT_SUBSCRIPTION_ID)) {
            allServers.addAll(decodeServerList(DEFAULT_SUBSCRIPTION_ID))
        }

        // Add servers from all subscriptions
        subsList.forEach { guid ->
            allServers.addAll(decodeServerList(guid))
        }

        // Same GUID indexed by two groups must appear once.
        return allServers.distinct().toMutableList()
    }


    /**
     * Decodes the server configuration.
     *
     * @param guid The server GUID.
     * @return The server configuration.
     */
    fun decodeServerConfig(guid: String): ProfileItem? {
        if (guid.isBlank()) {
            return null
        }
        val json = profileFullStorage.decodeString(guid)
        if (json.isNullOrBlank()) {
            return null
        }
        return JsonUtil.fromJsonSafe(json, ProfileItem::class.java)?.apply {
            if (configType == EConfigType.POLICYGROUP) {
                policyGroupType = BalancerStrategyType.normalizeStoredValue(policyGroupType)
            }
        }
    }


    /**
     * Encodes the server configuration.
     *
     * @param guid The server GUID.
     * @param config The server configuration.
     * @return The server GUID.
     */
    fun encodeServerConfig(guid: String, config: ProfileItem): String {
        config.remarks = VeloceLogic.sanitizeName(config.remarks)
        // Re-adding the same config to the same group updates it in
        // place (same GUID/ping/selection) instead of duplicating.
        val key = guid.ifBlank {
            val groupId = getSubscriptionId(config.subscriptionId)
            decodeServerList(groupId).firstOrNull { existing ->
                decodeServerConfig(existing)?.duplicateIdentity() == config.duplicateIdentity()
            } ?: Utils.getUuid()
        }
        var isNewProfile = false
        var preservedDelay = false
        withProfileIndexLock {
            // A profile stored under a fresh GUID inherits the ping result of the
            // same config; an existing result of its own is never overwritten.
            val preservedDelays = if ((decodeServerAffiliationInfo(key)?.testDelayMillis ?: 0L) == 0L) {
                preservedTestDelays(mapOf(key to config), emptyList())
            } else {
                emptyMap()
            }
            preservedDelay = preservedDelays.isNotEmpty()
            requireStorageWrite(
                profileFullStorage.encode(key, JsonUtil.toJson(config)),
                "Failed to save profile payload",
            )
            encodePreservedTestDelays(preservedDelays)

            // Use default subscription for servers without subscription
            val subId = getSubscriptionId(config.subscriptionId)
            val serverList = decodeServerList(subId)

            if (!serverList.contains(key)) {
                isNewProfile = true
                serverList.add(0, key)
                requireStorageWrite(
                    persistServerList(serverList, subId),
                    "Failed to publish profile index",
                )
                if (getSelectServer().isNullOrBlank()) {
                    requireStorageWrite(
                        mainStorage.encode(KEY_SELECTED_SERVER, key),
                        "Failed to update selected profile",
                    )
                }
            }
        }

        DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
        // Auto real-delay after adding a single config (manual, file,
        // QR): only a genuinely new, testable profile with no
        // inherited ping. Edits and system profiles never queue.
        // A new profile that queues no auto batch (preserved ping or
        // not testable) still sorts its group by preserved delays
        // when Auto sort is on; enqueue does the same when the auto
        // test switch is off.
        if (isNewProfile) {
            val groupId = getSubscriptionId(config.subscriptionId)
            if (!preservedDelay && AutoRealDelay.isTestable(config)) {
                AutoRealDelay.enqueue(
                    AutoRealDelay.Batch(
                        groupId = groupId,
                        guids = listOf(key),
                        kind = AutoRealDelay.Kind.CONFIGS
                    )
                )
            } else if (config.systemProfile != true &&
                config.remarks !in SYSTEM_REMARKS
            ) {
                // System/lane profiles never reorder the group.
                AutoRealDelay.sortGroupIfNoAutoBatch(groupId)
            }
        }
        return key
    }

    /**
     * Saves a profile batch before publishing its group index and removing replaced payloads.
     *
     * @param profiles Generated GUIDs and parsed profiles, in insertion order.
     * @param rawConfigs Optional raw configuration payloads keyed by profile GUID.
     * @param subscriptionId The destination subscription ID.
     * @param append Whether to append to the existing group index.
     */
    internal fun saveServerProfiles(
        profiles: Map<String, ProfileItem>,
        rawConfigs: Map<String, String>,
        subscriptionId: String,
        append: Boolean,
    ) {
        if (profiles.isEmpty()) return

        var autoBatch: AutoRealDelay.Batch? = null
        withProfileIndexLock {
            val existingGroupServers = decodeServerList(subscriptionId).toList()
            // Append dedupe: an identical config already in the group
            // (or earlier in this batch) is updated under its existing
            // GUID, keeping ping and selection; no duplicate row.
            val effectiveProfiles: Map<String, ProfileItem>
            val effectiveRaw: Map<String, String>
            if (append) {
                profiles.values.forEach {
                    it.remarks = VeloceLogic.sanitizeName(it.remarks)
                }
                val existing = existingGroupServers.associateWith { decodeServerConfig(it) }
                // Emergency: identical configs under different sub
                // brackets are different quotas, never one row.
                val resolved = VeloceLogic.dedupeGuids(
                    profiles, existing,
                    preserveEmergencyBrackets = isEmergencySubscription(
                        decodeSubscription(subscriptionId)
                    )
                )
                val merged = LinkedHashMap<String, ProfileItem>()
                val mergedRaw = HashMap<String, String>()
                profiles.forEach { (guid, profile) ->
                    val target = resolved[guid] ?: guid
                    // Mother-file copy resolved to its bracketed
                    // twin: keep the bracketed row exactly as-is,
                    // never overwrite/strip it, no duplicate row.
                    val existingProfile = existing[target]
                    if (existingProfile != null &&
                        VeloceLogic.emergencyBracketNumber(profile.remarks) == null &&
                        VeloceLogic.emergencyBracketNumber(
                            existingProfile.remarks
                        ) != null &&
                        VeloceLogic.emergencyIdentity(profile) ==
                        VeloceLogic.emergencyIdentity(existingProfile)
                    ) {
                        return@forEach
                    }
                    if (target in existingGroupServers) {
                        profile.addedTime = existing[target]?.addedTime ?: profile.addedTime
                    }
                    merged[target] = profile
                    rawConfigs[guid]?.let { mergedRaw[target] = it }
                }
                effectiveProfiles = merged
                effectiveRaw = mergedRaw
            } else {
                profiles.values.forEach {
                    it.remarks = VeloceLogic.sanitizeName(it.remarks)
                }
                effectiveProfiles = profiles
                effectiveRaw = rawConfigs
            }
            val replacedServers = if (append) {
                emptyList()
            } else {
                existingGroupServers
            }
            // Snapshot ping results by config identity before the replaced payloads
            // (and their GUID-keyed results) are removed below. This is what keeps
            // pings alive across a subscription add, refresh or import: only a ping
            // test run by the user may replace a result.
            val preservedDelays = preservedTestDelays(effectiveProfiles, existingGroupServers)
            // Auto real-delay: only really-new configs of THIS group.
            // Identity already in the group, or a ping inherited by
            // identity, means not new: its ping stays untouched.
            val newGuids = AutoRealDelay.selectNewGuids(
                incoming = effectiveProfiles,
                existingProfiles = existingGroupServers.map { decodeServerConfig(it) },
                preservedGuids = preservedDelays.keys
            )
            if (newGuids.isNotEmpty()) {
                val groupId = getSubscriptionId(subscriptionId)
                autoBatch = AutoRealDelay.Batch(
                    groupId = groupId,
                    guids = newGuids,
                    kind = if (groupId == DEFAULT_SUBSCRIPTION_ID) {
                        AutoRealDelay.Kind.CONFIGS
                    } else {
                        AutoRealDelay.Kind.SUBSCRIPTION
                    }
                )
            }
            val previousSelection = getSelectServer()
            val selectedProfile = if (!append &&
                previousSelection != null &&
                previousSelection in replacedServers
            ) {
                decodeServerConfig(previousSelection)
            } else {
                null
            }
            val replacementSelection = ProfileReplacement.findSelectedReplacement(
                profiles = effectiveProfiles,
                currentSelection = previousSelection,
                selectedProfile = selectedProfile,
            )

            effectiveProfiles.forEach { (guid, profile) ->
                requireStorageWrite(
                    profileFullStorage.encode(guid, JsonUtil.toJson(profile)),
                    "Failed to save profile payload",
                )
                effectiveRaw[guid]?.let { raw ->
                    requireStorageWrite(
                        serverRawStorage.encode(guid, raw),
                        "Failed to save raw profile payload",
                    )
                }
            }
            encodePreservedTestDelays(preservedDelays)

            val serverList = if (append) {
                decodeServerList(subscriptionId)
            } else {
                ProfileReplacement.findKeptGroups(
                    replacedProfiles = replacedServers.associateWith(::decodeServerConfig),
                    profiles = effectiveProfiles.values,
                ).toMutableList()
            }
            val indexedServers = serverList.toHashSet()
            effectiveProfiles.keys.forEach { guid ->
                if (indexedServers.add(guid)) {
                    serverList.add(0, guid)
                }
            }
            requireStorageWrite(
                persistServerList(serverList, subscriptionId),
                "Failed to publish profile index",
            )
            replacementSelection?.let { guid ->
                requireStorageWrite(
                    mainStorage.encode(KEY_SELECTED_SERVER, guid),
                    "Failed to update selected profile",
                )
            }
            if (replacedServers.isEmpty()) return@withProfileIndexLock

            val protectedServer = replacementSelection ?: previousSelection
            val referencedByOtherGroups = decodeServersReferencedByOtherGroups(subscriptionId)
            val removablePayloads = ProfileReplacement.findRemovablePayloads(
                replacedServers = replacedServers,
                replacementServers = serverList.toSet(),
                protectedServer = protectedServer,
                serversReferencedByOtherGroups = referencedByOtherGroups,
            )
            removeProfilePayloads(removablePayloads)
        }
        DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
        // No auto batch (nothing really new: every ping preserved,
        // or only untestable configs): sort the group by its
        // preserved delays when Auto sort is on, instead of leaving
        // the import/refresh order unsorted. Enqueue covers the
        // auto-test-off case the same way.
        val batch = autoBatch
        if (batch != null) {
            AutoRealDelay.enqueue(batch)
        } else {
            AutoRealDelay.sortGroupIfNoAutoBatch(getSubscriptionId(subscriptionId))
        }
    }

    /**
     * Removes the server configuration.
     *
     * @param guid The server GUID.
     */
    /** SilcoNG internal lane profiles are system/locked: visible in
     *  the list, no edit/share. Cleanup, subscription sync and bulk
     *  delete never remove them; only an explicit confirmed user
     *  delete (or identity reset) passes force=true, and the profile
     *  is recreated on the next connection. */
    internal fun canRemoveServer(isSystem: Boolean, force: Boolean): Boolean =
        force || !isSystem
    fun isSystemProfile(guid: String): Boolean {
        val p = decodeServerConfig(guid) ?: return false
        return p.systemProfile == true || p.remarks in SYSTEM_REMARKS
    }

    // Emergency configs are share-locked forever: connect/ping/delete stay,
    // but no share/copy/QR/export/backup path may reveal them.
    const val EMERGENCY_SUBSCRIPTION_NAME = "Silco Emergency"
    private val EMERGENCY_BRACKET = Regex(
        """\(SilcoNG Emergency(?:\s*[\u2070\u00B9\u00B2\u00B3\u2074-\u2079 0-9]+)?\)\s*$"""
    )

    internal fun hasEmergencyBracket(remarks: String): Boolean =
        EMERGENCY_BRACKET.containsMatchIn(remarks.trim())

    /** Remarks without the Emergency suffix, for a plain copy. */
    fun stripEmergencyBracket(remarks: String): String =
        EMERGENCY_BRACKET.replace(remarks.trim(), "").trim()

    fun isEmergencySubscription(item: SubscriptionItem?): Boolean =
        item?.remarks == EMERGENCY_SUBSCRIPTION_NAME

    fun isEmergencyProfile(profile: ProfileItem?): Boolean {
        if (profile == null) return false
        if (hasEmergencyBracket(profile.remarks)) return true
        val subId = profile.subscriptionId
        return subId.isNotBlank() && isEmergencySubscription(decodeSubscription(subId))
    }

    fun isShareLockedProfile(profile: ProfileItem?): Boolean =
        profile != null && (profile.systemProfile == true ||
            profile.remarks in SYSTEM_REMARKS || isEmergencyProfile(profile))

    fun isShareLockedProfile(guid: String): Boolean =
        isShareLockedProfile(decodeServerConfig(guid))

    fun isShareLockedSubscription(item: SubscriptionItem?): Boolean =
        isEmergencySubscription(item)

    fun isShareLockedSubscriptionUrl(url: String): Boolean {
        if (url.isBlank()) return false
        // Copy-all passes several links in one string; a locked URL
        // anywhere in it locks the whole copy.
        val candidates = url.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return decodeSubscriptions().any { sub ->
            isEmergencySubscription(sub.subscription) &&
                sub.subscription.url.isNotEmpty() &&
                sub.subscription.url in candidates
        }
    }

    /**
     * Removes every Emergency profile/subscription from a backup snapshot
     * directory (copied MMKV stores) before it is zipped/shared. Fail-closed:
     * returns false on any error so the backup is aborted, never leaked.
     */
    fun sanitizeBackupSnapshot(snapshotPath: String): Boolean = try {
        fun open(id: String) = MMKV.mmkvWithID(id, MMKV.MULTI_PROCESS_MODE, null, snapshotPath)
        val subStore = open(ID_SUB)
        val profileStore = open(ID_PROFILE_FULL_CONFIG)
        val emergencySubIds = (subStore.allKeys()?.toList().orEmpty()).filter { key ->
            val item = subStore.decodeString(key)?.let {
                JsonUtil.fromJsonSafe(it, SubscriptionItem::class.java)
            }
            isEmergencySubscription(item)
        }.toSet()
        val emergencyGuids = (profileStore.allKeys()?.toList().orEmpty()).filter { key ->
            val profile = profileStore.decodeString(key)?.let {
                JsonUtil.fromJsonSafe(it, ProfileItem::class.java)
            }
            profile != null && (profile.systemProfile == true || profile.remarks in SYSTEM_REMARKS || hasEmergencyBracket(profile.remarks) ||
                profile.subscriptionId in emergencySubIds)
        }.toSet()
        emergencyGuids.forEach { guid ->
            profileStore.remove(guid)
            open(ID_SERVER_RAW).remove(guid)
            open(ID_SERVER_AFF).remove(guid)
        }
        emergencySubIds.forEach { subStore.remove(it) }
        val main = open(ID_MAIN)
        main.allKeys()?.forEach { key ->
            when {
                key == KEY_SUB_IDS -> {
                    val ids = main.decodeString(key)?.let {
                        JsonUtil.fromJsonSafe(it, Array<String>::class.java)?.toList()
                    }.orEmpty().filter { it !in emergencySubIds }
                    main.encode(key, JsonUtil.toJson(ids))
                }
                key.startsWith(KEY_SUB_SERVER_PREFIX) -> {
                    if (key.removePrefix(KEY_SUB_SERVER_PREFIX) in emergencySubIds) {
                        main.remove(key)
                    } else {
                        val ids = main.decodeString(key)?.let {
                            JsonUtil.fromJsonSafe(it, Array<String>::class.java)?.toList()
                        }.orEmpty().filter { it !in emergencyGuids }
                        main.encode(key, JsonUtil.toJson(ids))
                    }
                }
                key == KEY_SELECTED_SERVER &&
                    main.decodeString(key) in emergencyGuids -> main.remove(key)
            }
        }
        val settings = open(ID_SETTING)
        if (settings.decodeString(CACHE_SUBSCRIPTION_ID) in emergencySubIds) {
            settings.remove(CACHE_SUBSCRIPTION_ID)
        }
        listOf(main, subStore, profileStore, settings).forEach { it.sync() }
        true
    } catch (e: Exception) {
        Log.e(TAG, "Backup sanitize failed; aborting backup", e)
        false
    }

    fun removeServer(guid: String, force: Boolean = false) {
        if (guid.isBlank()) {
            return
        }
        if (!canRemoveServer(isSystemProfile(guid), force)) return

        // Get config to determine which subscription to update
        val config = decodeServerConfig(guid)
        val subId = getSubscriptionId(config?.subscriptionId)

        // Remove from appropriate server list
        val serverList = decodeServerList(subId)
        serverList.remove(guid)
        encodeServerList(serverList, subId)

        // Clean up storage
        if (getSelectServer() == guid) {
            mainStorage.remove(KEY_SELECTED_SERVER)
        }
        profileFullStorage.remove(guid)
        serverAffStorage.remove(guid)
        // Explicit delete drops its pin; a subscription refresh
        // (removeServerViaSubid) keeps pins for re-attachment.
        PinnedManager.remove(listOf(guid))
        clearChainReferences(mapOf(guid to config))
    }

    /**
     * A deleted chain target must not leave a dangling chain: every
     * remaining profile that dialed through a removed config becomes
     * Alone (chain reference cleared), unless an identical twin of
     * the removed config still exists (Emergency dedupe), in which
     * case only the GUID is dropped and the remarks fallback
     * reattaches to the twin. Remarks-only references clear when no
     * remaining config carries that name.
     */
    private fun clearChainReferences(removed: Map<String, ProfileItem?>) {
        if (removed.isEmpty()) return
        val removedGuids = removed.keys
        val removedRemarks = removed.values.mapNotNull {
            it?.remarks?.takeIf { name -> name.isNotBlank() }
        }.toSet()
        fun identity(profile: ProfileItem): ProfileItem =
            profile.duplicateIdentity()
                .copy(chainAfterGuid = null, chainAfterRemarks = null)
        val removedIdentities = removed.values.filterNotNull()
            .map { identity(it) }.toSet()
        // Decode every remaining profile once. The old raw-JSON
        // substring pre-filter missed remarks that JSON escapes
        // (quotes, backslashes, \uXXXX), leaving dangling chains;
        // comparing decoded fields is the only reliable check, and
        // one pass replaces the old per-profile rescan.
        val remaining = decodeAllServerList()
            .filter { it !in removedGuids }
            .mapNotNull { guid -> decodeServerConfig(guid)?.let { guid to it } }
        remaining.forEach { (guid, profile) ->
            val guidRef = profile.chainAfterGuid?.takeIf { it.isNotBlank() }
            val remarksRef = profile.chainAfterRemarks?.takeIf { it.isNotBlank() }
            when {
                guidRef != null && guidRef in removedGuids -> {
                    // An identical twin still carrying the remarks
                    // name reattaches via the remarks fallback; only
                    // the dead GUID is dropped then. The profile
                    // itself never counts as its own twin/namesake.
                    val twinRemains = remarksRef != null && remaining.any {
                        it.first != guid && it.second.remarks == remarksRef &&
                            identity(it.second) in removedIdentities
                    }
                    profile.chainAfterGuid = null
                    if (!twinRemains) profile.chainAfterRemarks = null
                    profileFullStorage.encode(guid, JsonUtil.toJson(profile))
                }
                guidRef == null && remarksRef != null &&
                    remarksRef in removedRemarks &&
                    remaining.none {
                        it.first != guid && it.second.remarks == remarksRef
                    } -> {
                    profile.chainAfterRemarks = null
                    profileFullStorage.encode(guid, JsonUtil.toJson(profile))
                }
            }
        }
    }

    /**
     * Removes the server configurations via subscription ID.
     *
     * @param subscriptionId The subscription ID.
     */
    fun removeServerViaSubid(subscriptionId: String?) {
        val subId = getSubscriptionId(subscriptionId)
        val serverList = decodeServerList(subId)
        val keep = serverList.filter { isSystemProfile(it) }

        // Remove all servers in the list except locked system profiles
        (serverList - keep.toSet()).forEach { guid ->
            if (getSelectServer() == guid) {
                mainStorage.remove(KEY_SELECTED_SERVER)
            }
            profileFullStorage.remove(guid)
            serverAffStorage.remove(guid)
        }

        encodeServerList(keep.toMutableList(), subId)
    }

    /**
     * Removes multiple server configurations from a subscription.
     *
     * @param guids The list of server GUIDs.
     * @param subscriptionId The subscription ID.
     */
    fun removeServers(guidsIn: List<String>, subscriptionId: String) {
        val guids = guidsIn.filter { !isSystemProfile(it) }
        if (guids.isEmpty()) return
        val removedProfiles = guids.associateWith { decodeServerConfig(it) }
        val subId = getSubscriptionId(subscriptionId)
        val serverList = decodeServerList(subId)
        if (serverList.removeAll(guids)) {
            encodeServerList(serverList, subId)
        }

        val selectedServer = getSelectServer()
        guids.forEach { guid ->
            if (selectedServer == guid) {
                mainStorage.remove(KEY_SELECTED_SERVER)
            }
            profileFullStorage.remove(guid)
            serverAffStorage.remove(guid)
            serverRawStorage.remove(guid)
        }
        PinnedManager.remove(guids)
        clearChainReferences(removedProfiles)
    }

    /**
     * Decodes the server affiliation information.
     *
     * @param guid The server GUID.
     * @return The server affiliation information.
     */
    fun decodeServerAffiliationInfo(guid: String): ServerAffiliationInfo? {
        if (guid.isBlank()) {
            return null
        }
        val json = serverAffStorage.decodeString(guid)
        if (json.isNullOrBlank()) {
            return null
        }
        return JsonUtil.fromJsonSafe(json, ServerAffiliationInfo::class.java)
    }

    /**
     * Finds stored ping results that [profiles] inherit by config identity.
     *
     * Only profiles holding a result are decoded, so the scan stays proportional to
     * the number of tested servers, not the size of the whole archive. Profiles in
     * [preferredGuids] (the group being replaced or appended to) win over identical
     * configs stored in other groups.
     */
    private fun preservedTestDelays(
        profiles: Map<String, ProfileItem>,
        preferredGuids: Collection<String>,
    ): Map<String, Long> {
        val testedGuids = serverAffStorage.allKeys()?.toSet().orEmpty()
        if (testedGuids.isEmpty()) return emptyMap()

        val existingProfiles = linkedMapOf<String, ProfileItem?>()
        val existingDelays = linkedMapOf<String, Long>()
        (preferredGuids + testedGuids).distinct().forEach { guid ->
            if (guid !in testedGuids || guid in profiles) return@forEach
            val delay = decodeServerAffiliationInfo(guid)?.testDelayMillis ?: return@forEach
            if (delay == 0L) return@forEach
            existingDelays[guid] = delay
            existingProfiles[guid] = decodeServerConfig(guid)
        }
        return ProfileReplacement.findPreservedTestDelays(existingProfiles, existingDelays, profiles)
    }

    /** Stores ping results carried over by config identity under the new GUIDs. */
    private fun encodePreservedTestDelays(preservedDelays: Map<String, Long>) {
        preservedDelays.forEach { (guid, delay) ->
            requireStorageWrite(
                serverAffStorage.encode(guid, JsonUtil.toJson(ServerAffiliationInfo(delay))),
                "Failed to preserve ping result",
            )
        }
    }

    /**
     * Encodes the server test delay in milliseconds.
     *
     * @param guid The server GUID.
     * @param testResult The test delay in milliseconds.
     */
    fun encodeServerTestDelayMillis(
        guid: String,
        testResult: Long,
        recordHealth: Boolean = true
    ) {
        if (guid.isBlank()) {
            return
        }
        val aff = decodeServerAffiliationInfo(guid) ?: ServerAffiliationInfo()
        aff.testDelayMillis = testResult
        serverAffStorage.encode(guid, JsonUtil.toJson(aff))
        // Real measured ping feeds config health (never invented),
        // recorded once in the main process: the :tasks test service
        // passes recordHealth=false and the main-process consumer of
        // the same result records it, so failures never double-count.
        if (recordHealth) {
            decodeServerConfig(guid)?.let {
                ConfigHealthManager.recordPing(it, testResult)
            }
        }
    }

    /**
     * Clears all test delay results.
     *
     * @param keys The list of server GUIDs.
     */
    fun clearAllTestDelayResults(keys: List<String>?) {
        keys?.forEach { key ->
            decodeServerAffiliationInfo(key)?.let { aff ->
                aff.testDelayMillis = 0
                serverAffStorage.encode(key, JsonUtil.toJson(aff))
            }
        }
    }

    /**
     * Removes all server configurations.
     *
     * @return The number of server configurations removed.
     */
    fun removeAllServer(): Int {
        val all = decodeAllServerList()
        val keep = all.filter { isShareLockedProfile(decodeServerConfig(it)) }.toSet()
        val removed = all.filter { it !in keep }
        // Snapshot before deletion: kept (locked) profiles chained
        // through a removed config must become Alone, not dangle.
        val removedProfiles = removed.associateWith { decodeServerConfig(it) }
        removed.forEach { guid ->
            profileFullStorage.remove(guid)
            serverAffStorage.remove(guid)
            serverRawStorage.remove(guid)
        }
        decodeSubscriptions().forEach { sub ->
            encodeServerList(decodeServerList(sub.guid).filter { it in keep }.toMutableList(), sub.guid)
        }
        if (getSelectServer() !in keep) setSelectServer(keep.firstOrNull().orEmpty())
        clearChainReferences(removedProfiles)
        return removed.size
    }

    /**
     * Removes invalid server configurations.
     *
     * @param guid The server GUID.
     * @return The number of server configurations removed.
     */
    fun removeInvalidServer(guid: String): Int {
        if (guid.isNotEmpty()) {
            val aff = decodeServerAffiliationInfo(guid) ?: return 0
            if (aff.testDelayMillis >= 0L || isSystemProfile(guid)) return 0
            removeServer(guid)
            return 1
        }
        // Batched by group: one removeServer per invalid config was
        // O(n^2) on a 1,000-config archive (list rewrite + full
        // chain-reference scan per config).
        val invalid = serverAffStorage.allKeys().orEmpty().filter { key ->
            val aff = decodeServerAffiliationInfo(key)
            aff != null && aff.testDelayMillis < 0L && !isSystemProfile(key)
        }
        invalid.groupBy { key ->
            getSubscriptionId(decodeServerConfig(key)?.subscriptionId)
        }.forEach { (subId, guids) -> removeServers(guids, subId) }
        return invalid.size
    }

    /**
     * Encodes the raw server configuration.
     *
     * @param guid The server GUID.
     * @param config The raw server configuration.
     */
    fun encodeServerRaw(guid: String, config: String) {
        serverRawStorage.encode(guid, config)
    }

    /**
     * Decodes the raw server configuration.
     *
     * @param guid The server GUID.
     * @return The raw server configuration.
     */
    fun decodeServerRaw(guid: String): String? {
        return serverRawStorage.decodeString(guid)
    }

    /**
     * Removes profile payloads that are provably absent from their raw SUB_SERVERS_* index.
     *
     * SUB_IDS and SUB are intentionally ignored: either store can be missing after MMKV
     * recovery while the group indexes still identify live profiles. If any group index or
     * profile payload needed for a decision is unreadable, that data is preserved.
     *
     * @return The number of profile payloads removed, or null if cleanup could not run safely.
     */
    internal fun removeOrphanedServerProfiles(): Int? = synchronized(mainStorage) {
        mainStorage.lock()
        try {
            val indexedServersBySubscription = mainStorage.allKeys().orEmpty()
                .asSequence()
                .filter { key -> key.startsWith(KEY_SUB_SERVER_PREFIX) }
                .associate { key ->
                    val subscriptionId = key.removePrefix(KEY_SUB_SERVER_PREFIX)
                    val json = mainStorage.decodeString(key)
                    val serverIds = if (json.isNullOrBlank()) {
                        null
                    } else {
                        JsonUtil.fromJsonSafe(json, Array<String>::class.java)?.toSet()
                    }
                    subscriptionId to serverIds
                }

            val profiles = profileFullStorage.allKeys().orEmpty().map { guid ->
                StoredProfileReference(
                    guid = guid,
                    subscriptionId = decodeServerConfig(guid)?.subscriptionId,
                )
            }
            val orphans = OrphanProfileCleaner.findOrphans(
                profiles = profiles,
                indexedServersBySubscription = indexedServersBySubscription,
                selectedServer = getSelectServer(),
            ) ?: return@synchronized null

            if (orphans.isNotEmpty()) {
                // Snapshot before deletion so profiles chained
                // through an orphan become Alone, not dangling.
                val removedProfiles = orphans.associateWith {
                    decodeServerConfig(it)
                }
                val keys = orphans.toTypedArray()
                profileFullStorage.removeValuesForKeys(keys)
                serverAffStorage.removeValuesForKeys(keys)
                serverRawStorage.removeValuesForKeys(keys)
                clearChainReferences(removedProfiles)
            }
            orphans.size
        } finally {
            mainStorage.unlock()
        }
    }

    //endregion

    //region Subscriptions

    private fun getSubscriptionId(subscriptionId: String?): String {
        return subscriptionId?.ifEmpty { DEFAULT_SUBSCRIPTION_ID } ?: DEFAULT_SUBSCRIPTION_ID
    }

    /**
     * Initializes the subscription list.
     */
    private fun initSubsList() {
        val subsList = decodeSubsList()
        if (subsList.isNotEmpty()) {
            return
        }
        subStorage.allKeys()?.forEach { key ->
            subsList.add(key)
        }
        encodeSubsList(subsList)
    }

    /**
     * Decodes the subscriptions.
     *
     * @return The list of subscriptions.
     */
    fun decodeSubscriptions(): List<SubscriptionCache> {
        initSubsList()

        val subscriptions = mutableListOf<SubscriptionCache>()
        decodeSubsList().forEach { key ->
            val json = subStorage.decodeString(key)
            if (!json.isNullOrBlank()) {
                val item = JsonUtil.fromJsonSafe(json, SubscriptionItem::class.java) ?: SubscriptionItem()
                subscriptions.add(SubscriptionCache(key, item))
            }
        }
        return subscriptions
    }

    /**
     * Removes the subscription.
     *
     * @param subid The subscription ID.
     */
    fun removeSubscription(subid: String) {
        // Explicit subscription delete: configs chained through its
        // profiles become Alone (system profiles survive the removal
        // and are excluded).
        val removedProfiles = decodeServerList(getSubscriptionId(subid))
            .filter { !isSystemProfile(it) }
            .associateWith { decodeServerConfig(it) }
        subStorage.remove(subid)
        val subsList = decodeSubsList()
        subsList.remove(subid)
        encodeSubsList(subsList)

        removeServerViaSubid(subid)
        clearChainReferences(removedProfiles)
    }

    /**
     * Encodes the subscription.
     *
     * @param guid The subscription GUID.
     * @param subItem The subscription item.
     */
    fun encodeSubscription(guid: String, subItem: SubscriptionItem) {
        val key = guid.ifBlank { Utils.getUuid() }
        subStorage.encode(key, JsonUtil.toJson(subItem))

        val subsList = decodeSubsList()
        if (!subsList.contains(key)) {
            subsList.add(key)
            encodeSubsList(subsList)
            // A newly added subscription (manual, import, Emergency) becomes
            // the selected tab immediately; MainViewModel also switches the
            // live UI when it sees the new group. The auto-created Default
            // group is not a user addition and never steals the selection.
            if (key != DEFAULT_SUBSCRIPTION_ID) {
                encodeSettings(CACHE_SUBSCRIPTION_ID, key)
            }
        }
        DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
    }

    /**
     * Decodes the subscription.
     *
     * @param subscriptionId The subscription ID.
     * @return The subscription item.
     */
    fun decodeSubscription(subscriptionId: String): SubscriptionItem? {
        val json = subStorage.decodeString(subscriptionId) ?: return null
        return JsonUtil.fromJsonSafe(json, SubscriptionItem::class.java)
    }

    /**
     * Persists the last traffic-proven connection on its subscription.
     * System/lane profiles in the Default group have no subscription
     * panel, so they record nothing. Returns true when stored.
     */
    fun recordProvenConnection(guid: String?, atMillis: Long = System.currentTimeMillis()): Boolean {
        val serverGuid = guid?.takeIf { it.isNotBlank() } ?: return false
        val profile = decodeServerConfig(serverGuid) ?: return false
        val subId = profile.subscriptionId.takeIf {
            it.isNotBlank() && it != DEFAULT_SUBSCRIPTION_ID
        } ?: return false
        val sub = decodeSubscription(subId) ?: return false
        sub.recordProvenConnection(serverGuid, profile.remarks, atMillis)
        encodeSubscription(subId, sub)
        return true
    }

    /**
     * Encodes the subscription list.
     *
     * @param subsList The list of subscription IDs.
     */
    fun encodeSubsList(subsList: MutableList<String>) {
        mainStorage.encode(KEY_SUB_IDS, JsonUtil.toJson(subsList))
        DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
    }

    /**
     * Decodes the subscription list.
     *
     * @return The list of subscription IDs.
     */
    fun decodeSubsList(): MutableList<String> {
        val json = mainStorage.decodeString(KEY_SUB_IDS)
        return if (json.isNullOrBlank()) {
            mutableListOf()
        } else {
            // Keep the first occurrence so a damaged index cannot produce duplicate Compose keys.
            JsonUtil.fromJsonSafe(json, Array<String>::class.java)?.distinct()?.toMutableList() ?: mutableListOf()
        }
    }

    //endregion

    //region Asset

    /**
     * Decodes the asset URLs.
     *
     * @return The list of asset URLs.
     */
    fun decodeAssetUrls(): List<AssetUrlCache> {
        val assetUrlItems = mutableListOf<AssetUrlCache>()
        assetStorage.allKeys()?.forEach { key ->
            val json = assetStorage.decodeString(key)
            if (!json.isNullOrBlank()) {
                val item = JsonUtil.fromJsonSafe(json, AssetUrlItem::class.java) ?: AssetUrlItem()
                assetUrlItems.add(AssetUrlCache(key, item))
            }
        }
        return assetUrlItems.sortedBy { it.assetUrl.addedTime }
    }

    /**
     * Removes the asset URL.
     *
     * @param assetid The asset ID.
     */
    fun removeAssetUrl(assetid: String) {
        assetStorage.remove(assetid)
    }

    /**
     * Encodes the asset.
     *
     * @param assetid The asset ID.
     * @param assetItem The asset item.
     */
    fun encodeAsset(assetid: String, assetItem: AssetUrlItem): Boolean {
        val key = assetid.ifBlank { Utils.getUuid() }
        return assetStorage.encode(key, JsonUtil.toJson(assetItem))
    }

    /**
     * Decodes the asset.
     *
     * @param assetid The asset ID.
     * @return The asset item.
     */
    fun decodeAsset(assetid: String): AssetUrlItem? {
        val json = assetStorage.decodeString(assetid) ?: return null
        return JsonUtil.fromJsonSafe(json, AssetUrlItem::class.java)
    }

    //endregion

    //region Routing

    /**
     * Decodes the routing rulesets.
     *
     * @return The list of routing rulesets.
     */
    fun decodeRoutingRulesets(): MutableList<RulesetItem>? {
        val ruleset = settingsStorage.decodeString(PREF_ROUTING_RULESET)
        if (ruleset.isNullOrEmpty()) return null
        return JsonUtil.fromJsonSafe(ruleset, Array<RulesetItem>::class.java)?.toMutableList() ?: mutableListOf()
    }

    /**
     * Encodes the routing rulesets.
     *
     * @param rulesetList The list of routing rulesets.
     * @return Whether the encoding was successful.
     */
    fun encodeRoutingRulesets(rulesetList: MutableList<RulesetItem>?): Boolean {
        return if (rulesetList.isNullOrEmpty())
            encodeSettings(PREF_ROUTING_RULESET, "")
        else
            encodeSettings(PREF_ROUTING_RULESET, JsonUtil.toJson(rulesetList))
    }

    //endregion

    //region settings
    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: String?): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Int): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Long): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Float): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Boolean): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: MutableSet<String>): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Decodes the settings string.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun removeSettings(key: String) {
        settingsStorage.remove(key)
    }

    /** Keys a settings reset removes: everything except [preserve]. */
    internal fun settingsKeysToRemove(
        keys: Collection<String>,
        preserve: Set<String>
    ): List<String> = keys.filter { it !in preserve }

    /**
     * Clears the SETTING store except [preserve] keys (identity,
     * favourites, migration markers, learned data). Configs,
     * subscriptions and Emergency live in other stores and are
     * never touched here. Returns how many keys were removed.
     */
    fun clearSettingsExcept(preserve: Set<String>): Int {
        val remove = settingsKeysToRemove(settingsStorage.allKeys()?.toList().orEmpty(), preserve)
        if (remove.isNotEmpty()) {
            settingsStorage.removeValuesForKeys(remove.toTypedArray())
            settingsStorage.sync()
        }
        return remove.size
    }

    /** Keys a section-scoped reset removes: only [prefixes], minus [preserve]. */
    internal fun settingsKeysToRemoveScoped(
        keys: Collection<String>,
        prefixes: List<String>,
        preserve: Set<String>
    ): List<String> = keys.filter { key ->
        key !in preserve && prefixes.any { key.startsWith(it) }
    }

    /**
     * Clears only the SETTING keys under [prefixes] (one settings
     * section: Psiphon, WARP or CDN Fronting), keeping [preserve]
     * identity/learned keys. Every other section is untouched.
     * Returns how many keys were removed.
     */
    fun clearSettingsScoped(prefixes: List<String>, preserve: Set<String>): Int {
        val remove = settingsKeysToRemoveScoped(
            settingsStorage.allKeys()?.toList().orEmpty(), prefixes, preserve
        )
        if (remove.isNotEmpty()) {
            settingsStorage.removeValuesForKeys(remove.toTypedArray())
            settingsStorage.sync()
        }
        return remove.size
    }

    fun decodeSettingsString(key: String): String? {
        return settingsStorage.decodeString(key)
    }

    /**
     * Decodes the settings string.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsString(key: String, defaultValue: String?): String? {
        return settingsStorage.decodeString(key, defaultValue)
    }

    /**
     * Decodes the settings integer.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsInt(key: String, defaultValue: Int): Int {
        return settingsStorage.decodeInt(key, defaultValue)
    }

    /**
     * Decodes the settings long.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsLong(key: String, defaultValue: Long): Long {
        return settingsStorage.decodeLong(key, defaultValue)
    }

    /**
     * Decodes the settings float.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsFloat(key: String, defaultValue: Float): Float {
        return settingsStorage.decodeFloat(key, defaultValue)
    }

    /**
     * Decodes the settings boolean.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsBool(key: String): Boolean {
        return settingsStorage.decodeBool(key, false)
    }

    /**
     * Decodes the settings boolean.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsBool(key: String, defaultValue: Boolean): Boolean {
        return settingsStorage.decodeBool(key, defaultValue)
    }

    /**
     * Decodes the settings string set.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsStringSet(key: String): MutableSet<String>? {
        return settingsStorage.decodeStringSet(key)
    }


    /**
     * Encodes the start on boot setting.
     *
     * @param startOnBoot Whether to start on boot.
     */
    fun encodeStartOnBoot(startOnBoot: Boolean) {
        encodeSettings(PREF_IS_BOOTED, startOnBoot)
    }

    /**
     * Decodes the start on boot setting.
     *
     * @return Whether to start on boot.
     */
    fun decodeStartOnBoot(): Boolean {
        return decodeSettingsBool(PREF_IS_BOOTED, false)
    }

    //endregion

    //region WebDAV

    /**
     * Encodes the WebDAV config as JSON into storage.
     */
    fun encodeWebDavConfig(config: WebDavConfig): Boolean {
        return mainStorage.encode(KEY_WEBDAV_CONFIG, JsonUtil.toJson(config))
    }

    /**
     * Decodes the WebDAV config from storage.
     */
    fun decodeWebDavConfig(): WebDavConfig? {
        val json = mainStorage.decodeString(KEY_WEBDAV_CONFIG) ?: return null
        return JsonUtil.fromJsonSafe(json, WebDavConfig::class.java)
    }

    //endregion

    //region Compose helpers for Settings

    // Persist-on-set state: the old snapshotFlow+LaunchedEffect per
    // setting meant ~70 coroutines/collectors spun up on Settings open
    // (visible lag on Helio G99/4GB). MMKV encode is a fast mmap write;
    // doing it in the setter keeps identical persist+notify semantics
    // (only on real change, never for the initial value).
    private class MmkvState<T>(
        initial: T,
        private val persist: (T) -> Unit
    ) : MutableState<T> {
        private val backing = mutableStateOf(initial)
        override var value: T
            get() = backing.value
            set(newValue) {
                if (backing.value == newValue) return
                backing.value = newValue
                persist(newValue)
            }
        override fun component1(): T = value
        override fun component2(): (T) -> Unit = { value = it }
    }

    /**
     * MMKV-backed String state, auto-persists and notifies on change.
     */
    @Composable
    fun rememberMmkvString(
        key: String,
        default: String = ""
    ): MutableState<String> = remember(key) {
        MmkvState(decodeSettingsString(key, default) ?: default) { value ->
            encodeSettings(key, value)
            SettingsChangeManager.notifySettingChanged(key)
        }
    }

    /**
     * MMKV-backed Boolean state, auto-persists and notifies on change.
     */
    @Composable
    fun rememberMmkvBool(
        key: String,
        default: Boolean = false
    ): MutableState<Boolean> = remember(key) {
        MmkvState(decodeSettingsBool(key, default)) { value ->
            encodeSettings(key, value)
            SettingsChangeManager.notifySettingChanged(key)
        }
    }

    //endregion
}
