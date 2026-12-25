package com.v2ray.ang.dto.entities

/**
 * Account information a subscription panel (3x-ui, Marzban, Remnawave, ...) publishes in the
 * HTTP response headers of the subscription URL. Every field is optional because panels send
 * only the headers they have a value for.
 *
 * Persisted as JSON inside [SubscriptionItem]; only add fields, never rename or remove one.
 */
data class SubscriptionUsageInfo(
    /** Bytes uploaded, from the `Subscription-Userinfo` header. */
    val upload: Long = 0,
    /** Bytes downloaded, from the `Subscription-Userinfo` header. */
    val download: Long = 0,
    /** Traffic quota in bytes; 0 means unlimited or not provided. */
    val total: Long = 0,
    /** Expiry as Unix epoch seconds; 0 means no expiry or not provided. */
    val expire: Long = 0,
    /** Decoded `Profile-Title` header. */
    val title: String? = null,
    /** Validated `Support-Url` header (usually a Telegram link). */
    val supportUrl: String? = null,
    /** Validated `Profile-Web-Page-Url` header. */
    val webPageUrl: String? = null,
    /** When these values were last fetched from the panel (epoch millis); 0 = unknown. */
    val fetchedAt: Long = 0,
    /** Panel explicitly sent a total field (0 then means unlimited, not unknown). */
    val totalProvided: Boolean = false,
    /** Panel explicitly sent an expire field (0 then means no expiry, not unknown). */
    val expireProvided: Boolean = false,
    /** Panel explicitly sent an upload field (0 then is a real zero, not unknown). */
    val uploadProvided: Boolean = false,
    /** Panel explicitly sent a download field (0 then is a real zero, not unknown). */
    val downloadProvided: Boolean = false,
) {
    /** Bytes consumed so far (upload + download). */
    val used: Long get() = upload + download

    /** True when the panel actually sent traffic/expiry numbers (not just a title/link). */
    val hasData: Boolean
        get() = total > 0 || used > 0 || expire > 0 || uploadProvided || downloadProvided ||
            totalProvided || expireProvided

    /** Upload value is real (sent by the panel, or a positive legacy cache value). */
    val hasUpload: Boolean get() = uploadProvided || upload > 0

    /** Download value is real (sent by the panel, or a positive legacy cache value). */
    val hasDownload: Boolean get() = downloadProvided || download > 0

    /**
     * [used] is a real total only when both directions are known. A panel
     * that sent only expiry/total must not surface invented 0 B usage.
     * Legacy caches (no presence flags) keep their stored sum.
     */
    val usedKnown: Boolean
        get() = if (uploadProvided || downloadProvided) uploadProvided && downloadProvided
        else used > 0 || total > 0

    /** Volume defined by the panel (a cap, or explicitly unlimited). Legacy cache: total>0. */
    val hasVolume: Boolean get() = totalProvided || total > 0

    /** Time defined by the panel (an expiry, or explicitly none). Legacy cache: expire>0. */
    val hasTime: Boolean get() = expireProvided || expire > 0

    /** Header/panel section is shown only when volume or time is defined. */
    val isDefined: Boolean get() = hasVolume || hasTime

    /** Explicitly unlimited volume. */
    val isUnlimited: Boolean get() = hasVolume && total <= 0

    /** Remaining bytes, or null when unlimited/unknown. Never negative. */
    val remaining: Long?
        get() = if (total > 0 && usedKnown) (total - used).coerceAtLeast(0) else null

    /** Used fraction 0..1, or null when total is unlimited/unknown. Clamped. */
    val usedFraction: Float?
        get() = if (total > 0 && usedKnown) {
            (used.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()
        } else null
}
