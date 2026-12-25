package com.v2ray.ang.dto.entities

data class SubscriptionItem(
    var remarks: String = "",
    var url: String = "",
    var enabled: Boolean = true,
    val addedTime: Long = System.currentTimeMillis(),
    var lastUpdated: Long = -1,
    var autoUpdate: Boolean = false,
    var updateInterval: Long = 1440, // in minutes, default to 24 hours
    var prevProfile: String? = null,
    var nextProfile: String? = null,
    var filter: String? = null,
    var allowInsecureUrl: Boolean = false,
    var userAgent: String? = null,
    var requestHeaders: String? = null,
    var usageInfo: SubscriptionUsageInfo? = null,
    /** Local named group with no subscription URL; never auto-updated. */
    var isLocal: Boolean = false,
    /** Last proven-traffic connection using a config of this subscription
     *  (epoch millis); 0 = never recorded, shown nowhere. */
    var lastConnectedAt: Long = 0,
    /** Remarks of the config that last proved traffic; null = unknown. */
    var lastConnectedConfig: String? = null,
    /** GUID of that config (identity, survives renames). */
    var lastConnectedGuid: String? = null,
) {
    /** Records a real, traffic-proven connection. Never called on core-up alone. */
    fun recordProvenConnection(guid: String, configRemarks: String, atMillis: Long) {
        if (guid.isBlank() || atMillis <= 0) return
        lastConnectedAt = atMillis
        lastConnectedConfig = configRemarks.ifBlank { null }
        lastConnectedGuid = guid
    }
}

