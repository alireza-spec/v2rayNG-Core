package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class SilcoLaneSettingsTest {

    @Test
    fun flagEmojiFromRegionCode() {
        assertEquals("🇩🇪", SilcoLaneSettings.flagEmoji("DE"))
        assertEquals("🇺🇸", SilcoLaneSettings.flagEmoji("us"))
        assertEquals("", SilcoLaneSettings.flagEmoji(""))
    }

    @Test
    fun regionNamesResolve() {
        assertEquals("Germany", SilcoLaneSettings.regionName("DE"))
        assertEquals("XX", SilcoLaneSettings.regionName("XX"))
    }

    @Test
    fun warpCandidatesRetryEndpointsPortsMtuDns() {
        val primary = SilcoConnect.WarpCandidate(
            "engage.cloudflareclient.com", 2408, 1280, "1.1.1.1,1.0.0.1"
        )
        val lastGood = SilcoConnect.WarpCandidate("162.159.193.1", 500, 1180, "8.8.8.8,8.8.4.4")
        val candidates = SilcoConnect.warpCandidates(primary, lastGood)
        assertEquals(primary, candidates.first())
        assertEquals(lastGood, candidates[1])
        assertEquals(candidates.distinct(), candidates)
        assertTrue(candidates.size in 8..20)
        // Other published ports, endpoint IPs, MTU and DNS variants all appear.
        assertTrue(candidates.any { it.port == 4500 })
        assertTrue(candidates.any { it.host == "188.114.96.1" })
        assertTrue(candidates.any { it.mtu == 1024 })
        assertTrue(candidates.any { it.dns.startsWith("9.9.9.9") })
        // Survivable ports + noise variant the phone log never reached.
        assertTrue(candidates.any { it.port == 4443 })
        assertTrue(candidates.any { it.port == 8443 })
        assertTrue(candidates.any { it.port == 8095 })
        assertTrue(candidates.any { it.noise })
        assertEquals(lastGood, SilcoConnect.WarpCandidate.parse(lastGood.serialize()))
        // Old 4-field serialization still parses (noise off).
        assertEquals(
            SilcoConnect.WarpCandidate("162.159.193.1", 500, 1180, "8.8.8.8,8.8.4.4"),
            SilcoConnect.WarpCandidate.parse("162.159.193.1|500|1180|8.8.8.8,8.8.4.4")
        )
        assertEquals(null, SilcoConnect.WarpCandidate.parse("junk"))
    }

    @Test
    fun masqueCandidatesCoverH3H2FragmentAltPorts() {
        val candidates = SilcoConnect.masqueCandidates("162.159.198.1")
        assertEquals(candidates.distinct(), candidates)
        // Auto: H2/TCP 443 first (UDP-filter proof), fragment next, H3 later.
        assertTrue(!candidates[0].h3 && candidates[0].host == "162.159.198.2" && candidates[0].port == 443)
        assertTrue(candidates[1].sni.startsWith("zt-masque"))
        assertTrue(candidates.take(6).any { it.fragment })
        assertTrue(candidates.any { it.h3 && it.host == "162.159.198.1" })
        assertTrue(candidates.any { it.fragment })
        assertTrue(candidates.any { it.sni.startsWith("zt-masque") })
        assertTrue(candidates.any { !it.h3 && it.port == 8443 })
        // Blank/garbage registered host falls back to the known H3 edge.
        assertTrue(SilcoConnect.masqueCandidates("").any { it.h3 && it.host == "162.159.198.1" })
        // Pinned modes stay pinned; custom clean IP first; fragment off honored.
        val h2 = SilcoConnect.masqueCandidates(
            "162.159.198.1", SilcoLaneSettings.WarpMasqueMode.H2,
            customHost = "162.159.198.10", fragment = false
        )
        assertTrue(h2.none { it.h3 } && h2.none { it.fragment })
        assertEquals("162.159.198.10", h2.first().host)
        val h3 = SilcoConnect.masqueCandidates(
            "162.159.198.1", SilcoLaneSettings.WarpMasqueMode.H3
        )
        assertTrue(h3.all { it.h3 } && h3.first().host == "162.159.198.1")
    }

    @Test
    fun warpReservedValidation() {
        assertEquals(listOf(1, 2, 3), SilcoLaneSettings.validReserved("1,2,3"))
        assertEquals(null, SilcoLaneSettings.validReserved("0,0,0"))
        assertEquals(null, SilcoLaneSettings.validReserved("1,2"))
        assertEquals(null, SilcoLaneSettings.validReserved("1,2,999"))
        assertEquals(null, SilcoLaneSettings.validReserved("junk"))
    }

    @Test
    fun plainVlessPublicIpAllowedByDefault() {
        fun vless(server: String, security: String? = null, method: String? = "none") =
            ProfileItem(configType = EConfigType.VLESS).apply {
                this.server = server; this.security = security; this.method = method
            }
        // Plain VLESS to a public IP is allowed by default (toggle on).
        assertTrue(SilcoConnect.isConnectableProfile(vless("203.0.113.7"), allowPlain = true))
        assertFalse(SilcoConnect.isConnectableProfile(vless("203.0.113.7"), allowPlain = false))
        assertTrue(SilcoConnect.isConnectableProfile(vless("8.8.8.8", security = "none"), allowPlain = true))
        // TLS/REALITY, VLESS encryption, domain and private IP stay.
        assertTrue(SilcoConnect.isConnectableProfile(vless("203.0.113.7", security = "tls"), allowPlain = false))
        assertTrue(SilcoConnect.isConnectableProfile(vless("203.0.113.7", security = "reality"), allowPlain = false))
        assertTrue(SilcoConnect.isConnectableProfile(vless("203.0.113.7", method = "mlkem768x25519plus"), allowPlain = false))
        assertTrue(SilcoConnect.isConnectableProfile(vless("example.com"), allowPlain = false))
        assertTrue(SilcoConnect.isConnectableProfile(vless("192.168.1.5"), allowPlain = false))
        assertTrue(SilcoConnect.isConnectableProfile(vless("10.0.0.2"), allowPlain = false))
        // Other protocols untouched.
        assertTrue(
            SilcoConnect.isConnectableProfile(
                ProfileItem(configType = EConfigType.SHADOWSOCKS).apply { server = "203.0.113.7" },
                allowPlain = false
            )
        )
    }

    @Test
    fun wildAttemptsCycleEveryTransportFamily() {
        val attempts = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "", lastWin = null to ""
        )
        assertEquals(11, attempts.size)
        // User settings first, capped so the sweep stays bounded.
        assertEquals(
            SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS, attempts.first().strategy
        )
        // First attempt is bounded short: direct/fronted, no WebRTC churn.
        assertEquals(45, attempts.first().timeoutSec)
        // Widest last: no protocol limit (tactics), all regions.
        assertEquals(
            SilcoLaneSettings.PsiWildStrategy.ALL_MAX, attempts.last().strategy
        )
        assertEquals(null, attempts.last().protocols)
        assertEquals("", attempts.last().region)
        // Near-Iran regions sweep in V2rayAG order.
        assertEquals(
            listOf("DE", "NL", "GB", "FR", "AT", "CH", "SE", "PL"),
            attempts.drop(1).take(8).map { it.region }
        )
        // Every transport family reachable by name, incl. inproxy.
        val named = attempts.flatMap { it.protocols.orEmpty() }.toSet()
        assertTrue(named.all { it in SilcoLaneSettings.KNOWN_PROTOCOLS })
        listOf(
            "SSH", "QUIC-OSSH", "FRONTED-MEEK-OSSH", "UNFRONTED-MEEK-OSSH",
            "SHADOWSOCKS-OSSH", "CONJURE-OSSH", "INPROXY-WEBRTC-SSH"
        ).forEach { assertTrue(it in named, it) }
        assertTrue(attempts.count { it.inproxy } >= 3)
        assertTrue(attempts.count { it.fragment } >= 6)
        assertTrue(attempts.any { it.aggressiveFragment })
        assertTrue(attempts.all { it.timeoutSec in 35..90 })
        // One established tunnel on EVERY attempt, user-settings
        // first included (v1.0.5 built three tunnels).
        assertTrue(attempts.all { it.tunnelPool == 1 })
        // Direct/fronted first: no inproxy attempt before the
        // direct, meek, QUIC and Shadowsocks families had a chance,
        // and tactics are off there so they cannot force inproxy
        // or raise the pool. Inproxy/widest keep tactics.
        val firstInproxy = attempts.indexOfFirst { it.inproxy }
        assertTrue(firstInproxy >= 5)
        assertTrue(attempts.take(firstInproxy).all { it.disableTactics })
        assertTrue(attempts.filter { it.inproxy }.none { it.disableTactics })
        assertTrue(
            attempts.first().protocols.orEmpty()
                .none { it.startsWith("INPROXY-") }
        )
        assertTrue(attempts.last().workers > attempts.first().workers)
    }

    @Test
    fun wildPinnedRegionAndLastWin() {
        // Pinned country: every attempt stays in it, sweep or not.
        val pinned = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "de", lastWin = null to ""
        )
        assertTrue(pinned.all { it.region == "DE" })
        // Remembered winner first; its duplicate leaves the sweep.
        val withWin = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "",
            lastWin = SilcoLaneSettings.PsiWildStrategy.QUIC to "GB"
        )
        assertEquals(SilcoLaneSettings.PsiWildStrategy.QUIC, withWin.first().strategy)
        assertEquals("GB", withWin.first().region)
        assertEquals(11, withWin.size)
        assertEquals(
            1, withWin.count {
                it.strategy == SilcoLaneSettings.PsiWildStrategy.QUIC && it.region == "GB"
            }
        )
        // A winner outside the pinned country is not reused.
        val pinVsWin = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "NL",
            lastWin = SilcoLaneSettings.PsiWildStrategy.QUIC to "GB"
        )
        assertTrue(pinVsWin.all { it.region == "NL" })
        assertEquals(
            SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS, pinVsWin.first().strategy
        )
    }

    @Test
    fun protocolModeFamilies() {
        // AUTO leaves the preset/inproxy toggle in charge.
        assertEquals(
            null,
            SilcoLaneSettings.psiModeProtocols(SilcoLaneSettings.PsiProtocolMode.AUTO)
        )
        val normal = SilcoLaneSettings.psiModeProtocols(
            SilcoLaneSettings.PsiProtocolMode.NORMAL
        ).orEmpty()
        assertTrue(normal.isNotEmpty())
        assertTrue(normal.none { it.contains("MEEK") || it.contains("INPROXY") })
        val conduit = SilcoLaneSettings.psiModeProtocols(
            SilcoLaneSettings.PsiProtocolMode.CONDUIT
        ).orEmpty()
        assertTrue(conduit.isNotEmpty() && conduit.all { it.startsWith("INPROXY-") })
        // CDN fronting carriers: TLS / HTTP / QUIC fronted-meek.
        assertEquals(
            listOf("FRONTED-MEEK-OSSH"),
            SilcoLaneSettings.psiModeProtocols(
                SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING,
                SilcoLaneSettings.PsiCdnTransport.TLS
            )
        )
        assertEquals(
            listOf("FRONTED-MEEK-HTTP-OSSH"),
            SilcoLaneSettings.psiModeProtocols(
                SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING,
                SilcoLaneSettings.PsiCdnTransport.HTTP
            )
        )
        assertEquals(
            listOf("FRONTED-MEEK-QUIC-OSSH"),
            SilcoLaneSettings.psiModeProtocols(
                SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING,
                SilcoLaneSettings.PsiCdnTransport.QUIC
            )
        )
        assertEquals(
            3,
            SilcoLaneSettings.psiModeProtocols(
                SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING,
                SilcoLaneSettings.PsiCdnTransport.ALL
            )?.size
        )
        SilcoLaneSettings.PsiProtocolMode.entries.forEach { mode ->
            SilcoLaneSettings.psiModeProtocols(mode)?.forEach { protocol ->
                assertTrue(protocol in SilcoLaneSettings.KNOWN_PROTOCOLS, protocol)
            }
        }
    }

    @Test
    fun wildStaysInsidePinnedProtocolMode() {
        for (mode in listOf(
            SilcoLaneSettings.PsiProtocolMode.NORMAL,
            SilcoLaneSettings.PsiProtocolMode.CONDUIT,
            SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING
        )) {
            val attempts = SilcoLaneSettings.psiWildAttempts(
                userTimeoutSec = 120, userPool = 3, userWorkers = 60,
                pinnedRegion = "", lastWin = null to "", mode = mode,
                cdnTransport = SilcoLaneSettings.PsiCdnTransport.QUIC,
                carriers = setOf(SilcoLaneSettings.PsiCdnTransport.QUIC)
            )
            val family = SilcoLaneSettings.psiModeProtocols(
                mode, SilcoLaneSettings.PsiCdnTransport.QUIC
            )
            // Every attempt, user-settings first included, stays in family.
            assertTrue(attempts.all { it.protocols == family }, mode.name)
            assertEquals(
                SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS,
                attempts.first().strategy
            )
            // Still aggressive: region diagonal, fragment escalation,
            // widest (all regions, max workers) last.
            assertTrue(attempts.size >= 9, mode.name)
            assertTrue(attempts.any { it.aggressiveFragment }, mode.name)
            assertEquals("", attempts.last().region)
            assertEquals(160, attempts.last().workers)
            assertEquals(
                mode == SilcoLaneSettings.PsiProtocolMode.CONDUIT,
                attempts.all { it.inproxy }
            )
        }
        // A winner from another family is not reused in a pinned sweep.
        val crossWin = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "",
            lastWin = SilcoLaneSettings.PsiWildStrategy.QUIC to "GB",
            mode = SilcoLaneSettings.PsiProtocolMode.CONDUIT
        )
        assertEquals(
            SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS,
            crossWin.first().strategy
        )
    }

    @Test
    fun cdnCarriersMultiSelect() {
        assertEquals(
            listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-QUIC-OSSH"),
            SilcoLaneSettings.psiCarrierProtocols(
                setOf(
                    SilcoLaneSettings.PsiCdnTransport.TLS,
                    SilcoLaneSettings.PsiCdnTransport.QUIC
                )
            )
        )
        // Empty selection falls back to all carriers, never none.
        assertEquals(3, SilcoLaneSettings.psiCarrierProtocols(emptySet()).size)
        assertEquals(
            listOf("FRONTED-MEEK-HTTP-OSSH"),
            SilcoLaneSettings.psiModeProtocols(
                SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING,
                setOf(SilcoLaneSettings.PsiCdnTransport.HTTP)
            )
        )
    }

    @Test
    fun transportPresetsUseKnownProtocols() {
        SilcoLaneSettings.PsiTransport.entries.forEach { transport ->
            transport.protocols?.forEach { protocol ->
                assertTrue(protocol in SilcoLaneSettings.KNOWN_PROTOCOLS, protocol)
            }
        }
        // Auto-all and custom lift / replace the limit instead of naming one.
        assertEquals(null, SilcoLaneSettings.PsiTransport.AUTO_ALL.protocols)
    }

    @Test
    fun explicitInproxyGoesEarlyAndWinnerRules() {
        // Explicit inproxy toggle: inproxy right after user settings.
        val explicit = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "", lastWin = null to "", inproxyToggle = true
        )
        assertEquals(
            SilcoLaneSettings.PsiWildStrategy.ALL_INPROXY_FRAGMENT,
            explicit[1].strategy
        )
        assertTrue(explicit.all { it.tunnelPool == 1 })
        // AUTO_ALL preset is explicit too.
        val autoAll = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "", lastWin = null to "",
            transport = SilcoLaneSettings.PsiTransport.AUTO_ALL
        )
        assertTrue(autoAll[1].inproxy)
        // An inproxy winner without explicit choice waits behind
        // direct/fronted instead of replaying WebRTC first.
        val inproxyWin = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "",
            lastWin = SilcoLaneSettings.PsiWildStrategy.ALL_INPROXY_FRAGMENT to "AT"
        )
        assertFalse(inproxyWin.first().inproxy)
        assertTrue(inproxyWin.indexOfFirst { it.inproxy } >= 5)
        assertEquals(11, inproxyWin.size)
        // A user-settings winner replays its proven exit region.
        val userWin = SilcoLaneSettings.psiWildAttempts(
            userTimeoutSec = 120, userPool = 3, userWorkers = 60,
            pinnedRegion = "",
            lastWin = SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS to "US"
        )
        assertEquals("US", userWin.first().region)
        assertEquals(
            SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS,
            userWin.first().strategy
        )
    }

    @Test
    fun aetherGatewayMemoryKeepsSeveralWinners() {
        // Old single-gateway value parses as a one-entry list.
        assertEquals(
            listOf(
                SilcoLaneSettings.AetherGateway(
                    "masque", "h2", "162.159.199.253:443"
                )
            ),
            SilcoLaneSettings.parseAetherGateways(
                "masque|h2|162.159.199.253:443"
            )
        )
        // Garbage lines never reach argv; duplicates collapse.
        val parsed = SilcoLaneSettings.parseAetherGateways(
            "masque|h2|162.159.199.253:443\n" +
                "junk\n" +
                "auto|h2|162.159.198.2:443\n" +
                "masque|h2|not-an-ip:443\n" +
                "masque|h2|162.159.199.253:443\n" +
                "wg|h2|162.159.192.1:2408"
        )
        assertEquals(2, parsed.size)
        // New winner goes first, cap four, same gateway not doubled.
        var gateways = parsed
        repeat(4) { i ->
            gateways = SilcoLaneSettings.mergeAetherGateways(
                gateways,
                SilcoLaneSettings.AetherGateway(
                    "masque", "h2", "162.159.198.${10 + i}:443"
                )
            )
        }
        assertEquals(4, gateways.size)
        assertEquals("162.159.198.13:443", gateways.first().peer)
        val remerged = SilcoLaneSettings.mergeAetherGateways(
            gateways, gateways.last()
        )
        assertEquals(4, remerged.size)
        assertEquals(gateways.last(), remerged.first())
    }

    @Test
    fun smartEmergencyConnectsFirstWhenConfigsPresent() {
        val now = 10_000_000L
        // 217 present, stale sync: background, never blocking.
        assertEquals(
            SilcoConnect.SmartSyncMode.BACKGROUND,
            SilcoConnect.smartEmergencySyncMode(217, false, 0L, now)
        )
        // Fresh: no sync at all.
        assertEquals(
            SilcoConnect.SmartSyncMode.SKIP,
            SilcoConnect.smartEmergencySyncMode(217, true, 0L, now)
        )
        // Recent background attempt (weak net): throttled.
        assertEquals(
            SilcoConnect.SmartSyncMode.SKIP,
            SilcoConnect.smartEmergencySyncMode(
                217, false, now - 5 * 60_000L, now
            )
        )
        assertEquals(
            SilcoConnect.SmartSyncMode.BACKGROUND,
            SilcoConnect.smartEmergencySyncMode(
                217, false, now - 31 * 60_000L, now
            )
        )
        // Nothing present: blocking sync is the only way.
        assertEquals(
            SilcoConnect.SmartSyncMode.BLOCKING,
            SilcoConnect.smartEmergencySyncMode(0, false, 0L, now)
        )
    }

    @Test
    fun laneUiStateAndRemarks() {
        val connected = SilcoConnect.Status(
            SilcoConnect.Lane.PSIPHON, connected = true, message = "x",
            countryCode = "CA"
        )
        assertEquals(
            SilcoConnect.LaneUiState.CONNECTED,
            SilcoConnect.laneUiState(connected, SilcoConnect.Lane.PSIPHON)
        )
        // The other lane never shows this lane's connected card.
        assertEquals(
            SilcoConnect.LaneUiState.DISCONNECTED,
            SilcoConnect.laneUiState(connected, SilcoConnect.Lane.WARP)
        )
        val connecting = SilcoConnect.Status(
            SilcoConnect.Lane.WARP, connecting = true, message = "x"
        )
        assertEquals(
            SilcoConnect.LaneUiState.CONNECTING,
            SilcoConnect.laneUiState(connecting, SilcoConnect.Lane.WARP)
        )
        assertEquals(
            SilcoConnect.Lane.PSIPHON,
            SilcoConnect.laneForRemarks("SilcoNG Psiphon")
        )
        assertEquals(
            SilcoConnect.Lane.WARP,
            SilcoConnect.laneForRemarks("SilcoNG WARP MASQUE")
        )
        assertEquals(
            SilcoConnect.Lane.NONE,
            SilcoConnect.laneForRemarks("Mine")
        )
    }
}
