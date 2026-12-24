package com.v2ray.ang.handler

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Live data-change signal for every section of the app.
 *
 * Server/subscription storage ([MmkvManager]) notifies here on every write,
 * and Silco flows (Emergency sync, WARP/Psiphon profile creation, sub import)
 * notify when they finish. Screens collect [changes] and reload immediately,
 * so a change made in one section (e.g. Emergency servers fetched from the
 * drawer) is visible in the Config list, group tabs and subscription list
 * without creating a subscription or restarting the app first.
 *
 * This is a UI-process signal only; it carries no data, just a revision.
 * Collectors debounce/coalesce bursts (bulk imports emit per write).
 */
object DataChangeBus {

    enum class Reason { SERVERS, SUBSCRIPTIONS, SELECTION }

    data class Change(val revision: Long, val reason: Reason)

    private val _changes = MutableStateFlow(Change(0L, Reason.SERVERS))
    val changes: StateFlow<Change> = _changes.asStateFlow()

    fun notify(reason: Reason) {
        _changes.update { Change(it.revision + 1, reason) }
    }
}
