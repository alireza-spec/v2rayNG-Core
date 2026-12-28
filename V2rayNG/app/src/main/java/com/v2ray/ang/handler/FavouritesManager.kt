package com.v2ray.ang.handler

/**
 * Favourites: a virtual group of starred configs (user order
 * 2026-12-26). Only the starred GUIDs are stored, in starring order,
 * in MMKV settings; the configs themselves stay in their real
 * groups, so starring never copies, pings or sorts anything. The
 * virtual group exists in the UI only while at least one starred
 * config still exists; stale GUIDs of deleted configs are pruned
 * on every read.
 */
object FavouritesManager {

    /** Virtual group id; never a stored subscription. */
    const val GROUP_ID = "__silco_favourites__"

    private const val KEY = "silco_favourite_guids"

    fun isFavouritesGroup(groupId: String): Boolean = groupId == GROUP_ID

    private fun stored(): List<String> =
        MmkvManager.decodeSettingsString(KEY).orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    private fun save(guids: List<String>) {
        MmkvManager.encodeSettings(KEY, guids.joinToString(","))
    }

    /** Starred GUIDs that still exist, pinned-in-Favourites first
     *  (pin order), then starring order. */
    fun list(): List<String> {
        val all = stored()
        val alive = pruneList(all) { MmkvManager.decodeServerConfig(it) != null }
        if (alive.size != all.size) save(alive)
        return PinnedManager.applyOrder(GROUP_ID, alive)
    }

    fun set(): Set<String> = list().toSet()

    fun isFavourite(guid: String): Boolean = guid in stored()

    fun hasAny(): Boolean = list().isNotEmpty()

    /** Stars [guid] if unstarred, unstars it if starred.
     *  Returns true when the config is a favourite afterwards. */
    fun toggle(guid: String): Boolean {
        if (guid.isBlank()) return false
        if (guid !in list() &&
            MmkvManager.decodeServerConfig(guid) == null
        ) return false
        val (next, nowFavourite) = toggleList(list(), guid)
        save(next)
        return nowFavourite
    }

    internal fun toggleList(
        current: List<String>,
        guid: String,
    ): Pair<List<String>, Boolean> =
        if (guid in current) current - guid to false
        else current + guid to true

    internal fun pruneList(
        current: List<String>,
        exists: (String) -> Boolean,
    ): List<String> = current.filter(exists)

    fun remove(guids: Collection<String>) {
        if (guids.isEmpty()) return
        val current = stored()
        val kept = current.filter { it !in guids }
        if (kept.size != current.size) save(kept)
    }

    /** Reorders favourites by stored real-delay, best first; configs
     *  without a positive ping keep their relative order at the end. */
    fun sortByTestResults() {
        // Pinned-in-Favourites keep the top; the rest sort by ping.
        val sorted = PinnedManager.sortKeepingPinned(GROUP_ID, list()) { rest ->
            rest.map { guid ->
                val delay = MmkvManager
                    .decodeServerAffiliationInfo(guid)?.testDelayMillis ?: 0L
                guid to if (delay <= 0L) Long.MAX_VALUE else delay
            }
                .sortedBy { it.second }
                .map { it.first }
        }
        save(sorted)
    }
}
