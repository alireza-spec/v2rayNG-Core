package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType

/**
 * Per-config Chain resolution (pure, testable).
 *
 * "This config after the other": exit is this config, it dials through
 * the chosen config, which may itself chain further. Default Alone.
 * Loop-safe (visited set), depth-capped, system profiles (Psiphon/WARP)
 * and complex types can never be a hop. A missing/invalid target falls
 * back to Alone instead of breaking the connection.
 */
object SilcoChain {
    /** Hard cap on chain hops (configs dialed through), not entries:
     *  maxHops = 1 means [exit, hop1]; 0 means Alone. */
    const val MAX_DEPTH = 4
    const val MAX_HOPS = MAX_DEPTH

    /** Explicit Alone marker for chainAfterRemarks: the user picked
     *  Alone in the editor, so subscription neighbour chaining must
     *  not override it. Blank/null = no per-config choice made. */
    const val ALONE_MARKER = "__silco_alone__"

    fun isExplicitAlone(entry: ProfileEntry): Boolean =
        entry.profile.chainAfterRemarks == ALONE_MARKER

    /** Any per-config chain choice at all (target or explicit Alone). */
    fun hasExplicitChoice(entry: ProfileEntry): Boolean =
        isExplicitAlone(entry) ||
            !entry.profile.chainAfterGuid.isNullOrBlank() ||
            !entry.profile.chainAfterRemarks.isNullOrBlank()

    fun isChainable(entry: ProfileEntry): Boolean =
        !entry.profile.configType.isComplexType() &&
            entry.profile.configType != EConfigType.CUSTOM &&
            entry.profile.systemProfile != true &&
            !entry.profile.server.isNullOrBlank()

    /**
     * Resolve [entry] plus its chain hops, exit first:
     * [entry, hop1, hop2, ...] for dialerProxy wiring.
     * [maxDepth] is the maximum number of HOPS after [entry]
     * (the Settings "Maximum chain hops" value): 0 = Alone,
     * 1 = [entry, hop1], capped at [MAX_HOPS].
     * [lookup] resolves a target by GUID, remarks only as fallback.
     */
    fun resolve(
        entry: ProfileEntry,
        maxDepth: Int = MAX_DEPTH,
        lookup: (guid: String?, remarks: String?) -> ProfileEntry?,
    ): List<ProfileEntry> {
        if (!isChainable(entry) || isExplicitAlone(entry)) return listOf(entry)
        val maxHops = maxDepth.coerceIn(0, MAX_HOPS)
        val result = mutableListOf(entry)
        val visited = mutableSetOf(entry.guid)
        // A copied profile (same server/credentials, new GUID) is
        // still the same hop: chaining through a copy of itself is
        // a duplicate hop, not a second server.
        val visitedIdentities = mutableSetOf(identityOf(entry))
        var current = entry
        while (result.size - 1 < maxHops) {
            if (isExplicitAlone(current)) break
            val guid = current.profile.chainAfterGuid?.takeIf { it.isNotBlank() }
            val remarks = current.profile.chainAfterRemarks
                ?.takeIf { it.isNotBlank() && it != ALONE_MARKER }
            if (guid == null && remarks == null) break
            val next = lookup(guid, remarks) ?: break
            if (next.guid in visited || !isChainable(next)) break
            if (!visitedIdentities.add(identityOf(next))) break
            visited.add(next.guid)
            result.add(next)
            current = next
        }
        return result
    }

    /** Connection identity ignoring chain pointers and metadata. */
    private fun identityOf(entry: ProfileEntry): String =
        entry.profile.duplicateIdentity()
            .copy(chainAfterGuid = null, chainAfterRemarks = null)
            .toString()
}
