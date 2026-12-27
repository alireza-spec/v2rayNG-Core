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
    const val MAX_DEPTH = 4

    fun isChainable(entry: ProfileEntry): Boolean =
        !entry.profile.configType.isComplexType() &&
            entry.profile.configType != EConfigType.CUSTOM &&
            entry.profile.systemProfile != true &&
            !entry.profile.server.isNullOrBlank()

    /**
     * Resolve [entry] plus its chain hops, exit first:
     * [entry, hop1, hop2, ...] for dialerProxy wiring.
     * [lookup] resolves a target by GUID then remarks.
     */
    fun resolve(
        entry: ProfileEntry,
        maxDepth: Int = MAX_DEPTH,
        lookup: (guid: String?, remarks: String?) -> ProfileEntry?,
    ): List<ProfileEntry> {
        if (!isChainable(entry)) return listOf(entry)
        val result = mutableListOf(entry)
        val visited = mutableSetOf(entry.guid)
        var current = entry
        while (result.size <= maxDepth.coerceIn(1, MAX_DEPTH)) {
            val guid = current.profile.chainAfterGuid?.takeIf { it.isNotBlank() }
            val remarks = current.profile.chainAfterRemarks?.takeIf { it.isNotBlank() }
            if (guid == null && remarks == null) break
            val next = lookup(guid, remarks) ?: break
            if (next.guid in visited || !isChainable(next)) break
            visited.add(next.guid)
            result.add(next)
            current = next
        }
        return result
    }
}
