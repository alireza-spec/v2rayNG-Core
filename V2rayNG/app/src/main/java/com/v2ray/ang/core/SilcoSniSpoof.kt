package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.NetworkType

/**
 * SNI spoofing, only where it mechanically works:
 *  - TLS security only. REALITY's serverName must match the dest's
 *    allowed names, a fake one breaks authentication, so never there.
 *  - TCP-based transports only (tcp/ws/httpupgrade/xhttp/h2/grpc):
 *    they carry a TLS ClientHello whose SNI can be fragmented.
 *  - The fake name goes on the wire as serverName; the certificate is
 *    still verified against the REAL name via verifyPeerCertByName
 *    (or an existing pin / explicit allowInsecure). Without a real
 *    name to verify against, spoofing is not applied at all, because
 *    it would only break the handshake.
 *  - ECH encrypts the real SNI already; spoofing on top is a no-op
 *    conflict, so it is skipped when an ECH config list is set.
 * The server must still accept the fake SNI (shared/CDN endpoints
 * usually do, SNI-routed ones may not); the real-traffic proof gate
 * decides connected, never this code.
 */
object SilcoSniSpoof {

    data class Effective(val fakeSni: String, val verifyName: String?)

    // Own check (not android.util.Patterns) so unit tests run it too.
    private val domainRegex =
        Regex("^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
    private fun isDomain(v: String?): Boolean =
        v != null && domainRegex.matches(v.trim().lowercase())

    private val tcpTransports = setOf(
        NetworkType.TCP.type, NetworkType.WS.type,
        NetworkType.HTTP_UPGRADE.type, NetworkType.XHTTP.type,
        NetworkType.H2.type, NetworkType.GRPC.type
    )

    fun effective(
        profile: ProfileItem,
        security: String?,
        network: String?,
        realSni: String?
    ): Effective? {
        if (security != AppConfig.TLS) return null
        if ((network ?: NetworkType.TCP.type) !in tcpTransports) return null
        if (!profile.echConfigList.isNullOrBlank()) return null
        val fake = profile.spoofSni?.trim()?.lowercase().orEmpty()
        if (fake.isEmpty() || !isDomain(fake)) return null
        if (fake == realSni?.trim()?.lowercase()) return null
        val verify = profile.verifyPeerCertByName?.trim()?.takeIf { it.isNotEmpty() }
            ?: realSni?.trim()?.takeIf { isDomain(it) }
            ?: profile.host?.split(",")?.firstOrNull()?.trim()
                ?.takeIf { isDomain(it) }
            ?: profile.server?.trim()?.takeIf { isDomain(it) }
        val certCovered = verify != null ||
            !profile.pinnedCA256.isNullOrBlank() ||
            profile.insecure == true
        if (!certCovered) return null
        return Effective(fake, verify)
    }

    /** Fragment the ClientHello for this profile (per-config opt-in). */
    fun wantsFragment(profile: ProfileItem, security: String?, network: String?, realSni: String?): Boolean =
        profile.spoofSniFragment != false &&
            effective(profile, security, network, realSni) != null
}
