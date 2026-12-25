package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.isGroupType

internal object ProfileReplacement {

    /**
     * Finds the profile that should become selected after publishing a replacement batch.
     * The first profile becomes selected when the store has no current selection.
     */
    fun findSelectedReplacement(
        profiles: Map<String, ProfileItem>,
        currentSelection: String?,
        selectedProfile: ProfileItem?,
    ): String? {
        if (profiles.isEmpty()) return null
        if (currentSelection.isNullOrBlank()) return profiles.keys.first()
        if (selectedProfile == null) return null

        if (selectedProfile.remarks.isNotBlank()) {
            profiles.entries.firstOrNull { (_, candidate) ->
                isSameText(candidate.remarks, selectedProfile.remarks) &&
                        isSameText(candidate.server, selectedProfile.server) &&
                        isSameText(candidate.serverPort, selectedProfile.serverPort) &&
                        isSameText(candidate.password, selectedProfile.password)
            }?.key?.let { return it }

            profiles.entries.firstOrNull { (_, candidate) ->
                isSameText(candidate.remarks, selectedProfile.remarks)
            }?.key?.let { return it }
        }

        profiles.entries.firstOrNull { (_, candidate) ->
            isSameText(candidate.server, selectedProfile.server) &&
                    isSameText(candidate.serverPort, selectedProfile.serverPort) &&
                    isSameText(candidate.password, selectedProfile.password)
        }?.key?.let { return it }

        profiles.entries.firstOrNull { (_, candidate) ->
            isSameText(candidate.server, selectedProfile.server) &&
                    isSameText(candidate.serverPort, selectedProfile.serverPort)
        }?.key?.let { return it }

        profiles.entries.firstOrNull { (_, candidate) ->
            isSameText(candidate.server, selectedProfile.server)
        }?.key?.let { return it }

        return profiles.keys.firstOrNull()
    }

    /**
     * Finds replaced payloads that are safe to remove.
     *
     * A null cross-group reference set means that at least one raw group index could not
     * be read. In that case deletion fails closed.
     */
    fun findRemovablePayloads(
        replacedServers: Collection<String>,
        replacementServers: Set<String>,
        protectedServer: String?,
        serversReferencedByOtherGroups: Set<String>?,
    ): Set<String> {
        if (serversReferencedByOtherGroups == null) return emptySet()

        return replacedServers.filterTo(linkedSetOf()) { guid ->
            guid != protectedServer &&
                    guid !in replacementServers &&
                    guid !in serversReferencedByOtherGroups
        }
    }

    /**
     * Finds the replaced group profiles that stay in the replaced group index.
     *
     * Groups are kept so that groups created by hand survive a subscription update. A group
     * that the batch imports again (same type and remarks) is dropped: share links such as
     * v2rayn:// create it with a new GUID on every update, so keeping it would add a copy.
     */
    fun findKeptGroups(
        replacedProfiles: Map<String, ProfileItem?>,
        profiles: Collection<ProfileItem>,
    ): List<String> {
        val importedGroups = profiles
            .filter { it.configType.isGroupType() }
            .mapTo(hashSetOf()) { it.configType to it.remarks }

        return replacedProfiles.filter { (_, profile) ->
            profile != null &&
                    profile.configType.isGroupType() &&
                    (profile.configType to profile.remarks) !in importedGroups
        }.keys.toList()
    }

    /**
     * Finds the stored ping results that incoming profiles inherit by config identity.
     *
     * A subscription add, refresh or import stores every profile under a fresh GUID, and
     * the ping result is keyed by GUID, so without this carry-over every refresh wipes
     * the pings of servers that did not change. A ping belongs to the config, not to the
     * GUID: it survives until the user runs a ping test again, which overwrites it.
     *
     * Matching is tiered, strongest first, so a provider-side tweak does not drop the
     * result either:
     * 1. exact config identity ([ProfileItem.duplicateIdentity]; remarks may differ).
     *    Identical configs share the result, so duplicates all inherit it.
     * 2. type + endpoint + password + remarks (transport parameters changed)
     * 3. type + endpoint + password (renamed)
     * 4. type + endpoint + remarks (password rotated)
     * 5. type + remarks + password (endpoint moved)
     * 6. type + remarks, only when the name is unique among the still-unmatched
     *    profiles on both sides (endpoint and password both changed)
     *
     * Tiers 2-6 consume each stored profile at most once, so one result never spreads
     * to several different configs. [existingProfiles] iteration order is the priority
     * order when several stored profiles could match. Only non-zero results are
     * preserved: 0 means "never tested", while a negative failure result is a real
     * result and is kept like any other.
     *
     * @param existingProfiles Stored profiles by GUID, in priority order.
     * @param existingDelays Stored ping results by GUID.
     * @param profiles Incoming profiles by their new GUID.
     * @return Ping results to store, keyed by incoming GUID.
     */
    fun findPreservedTestDelays(
        existingProfiles: Map<String, ProfileItem?>,
        existingDelays: Map<String, Long>,
        profiles: Map<String, ProfileItem>,
    ): Map<String, Long> {
        if (profiles.isEmpty()) return emptyMap()

        // Stored profiles that actually hold a result, in caller priority order.
        val pool = existingProfiles.entries.mapNotNull { (guid, profile) ->
            val delay = existingDelays[guid] ?: return@mapNotNull null
            if (profile == null || delay == 0L || guid in profiles) null
            else guid to (profile to delay)
        }.toMap(LinkedHashMap())
        if (pool.isEmpty()) return emptyMap()

        val preserved = linkedMapOf<String, Long>()

        // Tier 1: exact config identity. Identical configs share the result.
        val exactDelays = linkedMapOf<ProfileItem, Long>()
        pool.values.forEach { (profile, delay) ->
            if (hasExactIdentity(profile)) {
                exactDelays.putIfAbsent(profile.duplicateIdentity(), delay)
            }
        }
        profiles.forEach { (guid, profile) ->
            if (!hasExactIdentity(profile)) return@forEach
            exactDelays[profile.duplicateIdentity()]?.let { preserved[guid] = it }
        }
        // Stored profiles whose identity was claimed must not feed the looser tiers.
        if (preserved.isNotEmpty()) {
            val claimed = profiles.values
                .filter { hasExactIdentity(it) }
                .mapTo(hashSetOf()) { it.duplicateIdentity() }
            pool.entries.removeAll { (_, stored) ->
                hasExactIdentity(stored.first) && stored.first.duplicateIdentity() in claimed
            }
        }

        // Tiers 2-5 as identity keys, indexed so a large subscription refresh stays
        // linear instead of comparing every incoming profile against every stored one.
        val tiers: List<(ProfileItem) -> List<Any>?> = listOf(
            // 2. Transport parameters changed, everything else is the same config.
            { profile ->
                identityKey(
                    profile.configType, profile.server, profile.serverPort,
                    profile.password, profile.remarks,
                )
            },
            // 3. Renamed by the provider.
            { profile ->
                identityKey(
                    profile.configType, profile.server, profile.serverPort, profile.password,
                )
            },
            // 4. Password rotated.
            { profile ->
                identityKey(
                    profile.configType, profile.server, profile.serverPort, profile.remarks,
                )
            },
            // 5. Endpoint moved, name and credential kept.
            { profile ->
                identityKey(profile.configType, profile.remarks, profile.password)
            },
        )
        tiers.forEach { keyOf ->
            if (pool.isEmpty()) return@forEach
            val storedByKey = linkedMapOf<List<Any>, ArrayDeque<String>>()
            pool.forEach { (guid, stored) ->
                keyOf(stored.first)?.let { key ->
                    storedByKey.getOrPut(key) { ArrayDeque() }.addLast(guid)
                }
            }
            profiles.forEach { (guid, incoming) ->
                if (guid in preserved) return@forEach
                val queue = keyOf(incoming)?.let { storedByKey[it] } ?: return@forEach
                if (queue.isEmpty()) return@forEach
                preserved[guid] = pool.remove(queue.removeFirst())!!.second
            }
        }

        // Tier 6: name alone, only when unambiguous on both sides. Group profiles
        // (policy group / proxy chain) land here too: their member GUIDs churn on
        // every refresh, so type + remarks is the only stable identity they have.
        val unmatchedIncoming = profiles.filterKeys { it !in preserved }
        if (unmatchedIncoming.isNotEmpty() && pool.isNotEmpty()) {
            val storedByName = pool.entries.groupBy { nameKey(it.value.first) }
            val incomingByName = unmatchedIncoming.entries.groupBy { nameKey(it.value) }
            unmatchedIncoming.forEach { (guid, incoming) ->
                val key = nameKey(incoming) ?: return@forEach
                val stored = storedByName[key].orEmpty()
                if (stored.size == 1 && incomingByName[key].orEmpty().size == 1) {
                    preserved[guid] = stored.single().value.second
                }
            }
        }

        return preserved
    }

    /**
     * Whether [ProfileItem.duplicateIdentity] alone identifies this profile. Complex
     * types carry their real config outside the compared fields (raw JSON, member
     * GUIDs), and a profile without an endpoint has nothing to be identical by, so
     * both fall through to the name-based tiers instead of colliding with each other.
     */
    private fun hasExactIdentity(profile: ProfileItem): Boolean =
        !profile.configType.isComplexType() && !profile.server.isNullOrBlank()

    /**
     * Builds a tier identity key, or null when any part is blank: a blank field
     * identifies nothing and must never match another blank.
     */
    private fun identityKey(type: EConfigType, vararg parts: String?): List<Any>? {
        val normalized = parts.map { part ->
            val value = part?.trim()?.lowercase()
            if (value.isNullOrEmpty()) return null
            value
        }
        return listOf(type) + normalized
    }

    private fun nameKey(profile: ProfileItem): Pair<EConfigType, String>? {
        val remarks = profile.remarks.trim()
        if (remarks.isEmpty()) return null
        return profile.configType to remarks.lowercase()
    }

    private fun isSameText(left: String?, right: String?): Boolean {
        if (left.isNullOrBlank() || right.isNullOrBlank()) return false
        return left.trim().equals(right.trim(), ignoreCase = true)
    }
}
