package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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
        assertTrue(candidates.size in 8..16)
        // Other published ports, endpoint IPs, MTU and DNS variants all appear.
        assertTrue(candidates.any { it.port == 4500 })
        assertTrue(candidates.any { it.host == "188.114.96.1" })
        assertTrue(candidates.any { it.mtu == 1024 })
        assertTrue(candidates.any { it.dns.startsWith("9.9.9.9") })
        assertEquals(lastGood, SilcoConnect.WarpCandidate.parse(lastGood.serialize()))
        assertEquals(null, SilcoConnect.WarpCandidate.parse("junk"))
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
        assertEquals(90, attempts.first().timeoutSec)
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
        assertTrue(attempts.all { it.timeoutSec in 45..90 })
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
                cdnTransport = SilcoLaneSettings.PsiCdnTransport.QUIC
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
            assertEquals(200, attempts.last().workers)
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
    fun transportPresetsUseKnownProtocols() {
        SilcoLaneSettings.PsiTransport.entries.forEach { transport ->
            transport.protocols?.forEach { protocol ->
                assertTrue(protocol in SilcoLaneSettings.KNOWN_PROTOCOLS, protocol)
            }
        }
        // Auto-all and custom lift / replace the limit instead of naming one.
        assertEquals(null, SilcoLaneSettings.PsiTransport.AUTO_ALL.protocols)
    }
}
