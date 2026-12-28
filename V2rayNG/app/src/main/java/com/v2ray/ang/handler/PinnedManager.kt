package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.JsonUtil

/**
 * Pinned configs (user order 2026-12-28): a config pinned inside
 * one group (Default, a subscription, Favourites) stays at the
 * top of that group in pin order. Sorting by ping, auto-sort and
 * newly added configs never displace it; pinned configs are still
 * ping-tested like every other config, only their place is fixed.
 * Unpinning returns them to normal ordering.
 *
 * Storage: one settings entry, JSON list of [Entry]. The remarks
 * ride along so a subscription refresh that churns GUIDs can
 * re-attach the pin to the same-named config in the same group
 * instead of silently dropping it.
 */
object PinnedManager {

    const val KEY = "silco_pinned_configs"

    data class Entry(
        var groupId: String = "",
        var guid: String = "",
        var remarks: String = "",
    )

    @Volatile
    private var cache: List<Entry>? = null

    private fun stored(): List<Entry> {
        cache?.let { return it }
        val json = runCatching { MmkvManager.decodeSettingsString(KEY) }.getOrNull()
        val parsed = if (json.isNullOrBlank()) emptyList()
        else JsonUtil.fromJsonSafe(json, Array<Entry>::class.java)?.toList().orEmpty()
        val clean = parsed.filter { it.guid.isNotBlank() }
            .distinctBy { it.groupId to it.guid }
        cache = clean
        return clean
    }

    private fun save(entries: List<Entry>) {
        val clean = entries.distinctBy { it.groupId to it.guid }
        cache = clean
        MmkvManager.encodeSettings(KEY, JsonUtil.toJson(clean))
    }

    /** Canonical group key: blank/Default collapse to Default. */
    internal fun groupKey(groupId: String): String =
        if (groupId.isBlank()) AppConfig.DEFAULT_SUBSCRIPTION_ID else groupId

    /** Pinned GUIDs of [groupId], in pin order. */
    fun pinnedGuids(groupId: String): List<String> {
        val key = groupKey(groupId)
        return stored().filter { it.groupId == key }.map { it.guid }
    }

    fun pinnedSet(groupId: String): Set<String> = pinnedGuids(groupId).toSet()

    fun allPinnedGuids(): Set<String> = stored().map { it.guid }.toSet()

    fun isPinned(groupId: String, guid: String): Boolean =
        guid in pinnedSet(groupId)

    /**
     * Pins [guids] in [groupId] (already-pinned keep their place,
     * new pins append in the given order), or unpins them all when
     * every one is already pinned. Returns true when pinned after.
     */
    fun toggle(groupId: String, guids: List<String>): Boolean {
        val key = groupKey(groupId)
        val wanted = guids.filter { it.isNotBlank() }.distinct()
        if (wanted.isEmpty()) return false
        val current = stored()
        val pinnedHere = current.filter { it.groupId == key }.map { it.guid }.toSet()
        return if (wanted.all { it in pinnedHere }) {
            save(current.filterNot { it.groupId == key && it.guid in wanted })
            false
        } else {
            val added = wanted.filter { it !in pinnedHere }.map { guid ->
                Entry(
                    groupId = key,
                    guid = guid,
                    remarks = MmkvManager.decodeServerConfig(guid)?.remarks.orEmpty(),
                )
            }
            save(current + added)
            true
        }
    }

    fun remove(guids: Collection<String>) {
        if (guids.isEmpty()) return
        val current = stored()
        val kept = current.filter { it.guid !in guids }
        if (kept.size != current.size) save(kept)
    }

    /** Pins of [guids] follow them into [groupId]. */
    fun moveToGroup(guids: Collection<String>, groupId: String) {
        if (guids.isEmpty()) return
        val key = groupKey(groupId)
        val current = stored()
        if (current.none { it.guid in guids }) return
        save(current.map {
            if (it.guid in guids) it.copy(groupId = key) else it
        })
    }

    fun removeGroup(groupId: String) {
        val key = groupKey(groupId)
        val current = stored()
        val kept = current.filter { it.groupId != key }
        if (kept.size != current.size) save(kept)
    }

    /**
     * [guids] with this group's pinned configs first, in pin
     * order; the rest keep their incoming relative order. A pin
     * whose GUID vanished (subscription refresh) re-attaches to
     * the first same-remarks config not already claimed, and the
     * stored GUID is updated. Pins with no match stay stored (the
     * config may return on a later refresh) but claim no slot.
     */
    fun applyOrder(groupId: String, guids: List<String>): List<String> {
        val key = groupKey(groupId)
        val pins = stored().filter { it.groupId == key }
        if (pins.isEmpty() || guids.isEmpty()) return guids
        return applyOrderPure(guids, pins) { guid ->
            MmkvManager.decodeServerConfig(guid)?.remarks
        }.also { (ordered, remapped) ->
            if (remapped.isNotEmpty()) {
                save(stored().map { entry ->
                    remapped[entry.guid]?.let { entry.copy(guid = it) } ?: entry
                })
            }
            ordered
        }.first
    }

    /**
     * Pure core of [applyOrder]: returns the reordered list and
     * old-GUID -> new-GUID remaps from remarks re-attachment.
     */
    internal fun applyOrderPure(
        guids: List<String>,
        pins: List<Entry>,
        remarksOf: (String) -> String?,
    ): Pair<List<String>, Map<String, String>> {
        if (pins.isEmpty() || guids.isEmpty()) return guids to emptyMap()
        val present = guids.toSet()
        val claimed = LinkedHashSet<String>()
        val remapped = mutableMapOf<String, String>()
        for (pin in pins) {
            when {
                pin.guid in present && pin.guid !in claimed ->
                    claimed += pin.guid
                pin.remarks.isNotBlank() -> {
                    val match = guids.firstOrNull { guid ->
                        guid !in claimed && remarksOf(guid) == pin.remarks
                    }
                    if (match != null) {
                        claimed += match
                        remapped[pin.guid] = match
                    }
                }
            }
        }
        if (claimed.isEmpty()) return guids to remapped
        return (claimed.toList() + guids.filter { it !in claimed }) to remapped
    }

    /**
     * Sort-by-delay that never moves pinned configs: pinned stay
     * on top in pin order (still tested, ping shown), the rest
     * sort best-first / dead-last via [sortRest].
     */
    internal fun sortKeepingPinned(
        groupId: String,
        guids: List<String>,
        sortRest: (List<String>) -> List<String>,
    ): List<String> {
        val ordered = applyOrder(groupId, guids)
        val pinned = pinnedSet(groupId)
        // Remapped pins claim slots under their new GUIDs; the
        // pinned block is exactly the leading claimed segment.
        val pinCount = ordered.takeWhile { guid ->
            guid in pinned || guid in remappedGuids(groupId, guids)
        }.size
        if (pinCount == 0) return sortRest(guids)
        val head = ordered.take(pinCount)
        val tail = ordered.drop(pinCount)
        return head + sortRest(tail)
    }

    private fun remappedGuids(groupId: String, guids: List<String>): Set<String> {
        val key = groupKey(groupId)
        val pins = stored().filter { it.groupId == key }
        return applyOrderPure(guids, pins) { guid ->
            MmkvManager.decodeServerConfig(guid)?.remarks
        }.second.values.toSet()
    }
}
