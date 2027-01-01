package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SilcoCdnFrontingTest {

    private fun cdnProfile(
        type: EConfigType = EConfigType.VLESS,
        network: String? = "ws",
        security: String? = "tls",
        server: String? = "cdn.example.com",
        host: String? = null,
        sni: String? = null,
        authority: String? = null
    ) = ProfileItem(
        configType = type,
        remarks = "test",
        server = server,
        serverPort = "443",
        network = network,
        security = security,
        host = host,
        sni = sni,
        authority = authority
    )

    @Test
    fun eligibilityMatchesV2rayAgCdnTypes() {
        for (network in listOf("ws", "grpc", "httpupgrade", "xhttp", "splithttp", "h2")) {
            assertTrue(SilcoCdnFronting.isCdnProfile(cdnProfile(network = network)), network)
        }
        assertFalse(SilcoCdnFronting.isCdnProfile(cdnProfile(network = "tcp")))
        assertFalse(SilcoCdnFronting.isCdnProfile(cdnProfile(security = "reality")))
        assertFalse(SilcoCdnFronting.isCdnProfile(cdnProfile(security = "")))
        assertFalse(
            SilcoCdnFronting.isCdnProfile(
                cdnProfile(type = EConfigType.WIREGUARD)
            )
        )
        assertFalse(
            SilcoCdnFronting.isCdnProfile(
                cdnProfile(type = EConfigType.SOCKS)
            )
        )
        // Trojan implies TLS when security is blank, like V2rayAG.
        assertTrue(
            SilcoCdnFronting.isCdnProfile(
                cdnProfile(type = EConfigType.TROJAN, security = "")
            )
        )
        assertTrue(
            SilcoCdnFronting.isCdnProfile(
                cdnProfile(type = EConfigType.VMESS, network = "grpc")
            )
        )
    }

    @Test
    fun cleanIpPreservesHostAndSni() {
        val profile = cdnProfile(host = "real.example.com", sni = "real.example.com")
        val out = SilcoCdnFronting.applyToProfile(profile, "104.16.1.2", "")
        assertEquals("104.16.1.2", out.server)
        assertEquals("real.example.com", out.host)
        assertEquals("real.example.com", out.sni)
        // Stored profile untouched.
        assertEquals("cdn.example.com", profile.server)
    }

    @Test
    fun cleanIpFillsEmptySniAndHostFromOriginal() {
        val out = SilcoCdnFronting.applyToProfile(cdnProfile(), "104.16.1.2", "")
        assertEquals("104.16.1.2", out.server)
        assertEquals("cdn.example.com", out.sni)
        assertEquals("cdn.example.com", out.host)
    }

    @Test
    fun cleanIpFillsSniFromHostWhenSniEmpty() {
        val out = SilcoCdnFronting.applyToProfile(
            cdnProfile(host = "ws.example.com"), "104.16.1.2", ""
        )
        assertEquals("ws.example.com", out.sni)
        assertEquals("ws.example.com", out.host)
    }

    @Test
    fun frontHostOverridesSniOnly() {
        val profile = cdnProfile(host = "real.example.com", sni = "real.example.com")
        val out = SilcoCdnFronting.applyToProfile(profile, "", "speed.cloudflare.com")
        assertEquals("cdn.example.com", out.server)
        assertEquals("speed.cloudflare.com", out.sni)
        assertEquals("real.example.com", out.host)
    }

    @Test
    fun cleanIpAndFrontHostTogether() {
        val out = SilcoCdnFronting.applyToProfile(
            cdnProfile(), "172.64.1.2", "discord.com"
        )
        assertEquals("172.64.1.2", out.server)
        assertEquals("discord.com", out.sni)
        // Host was filled from the original name before the SNI override.
        assertEquals("cdn.example.com", out.host)
    }

    @Test
    fun grpcAuthorityPreservedAfterAddressSwap() {
        val out = SilcoCdnFronting.applyToProfile(
            cdnProfile(network = "grpc"), "104.16.1.2", ""
        )
        assertEquals("104.16.1.2", out.server)
        assertEquals("cdn.example.com", out.authority)

        val kept = SilcoCdnFronting.applyToProfile(
            cdnProfile(network = "grpc", authority = "grpc.example.com"),
            "104.16.1.2", "discord.com"
        )
        assertEquals("grpc.example.com", kept.authority)
        assertEquals("discord.com", kept.sni)
    }

    @Test
    fun noOpCasesReturnSameProfile() {
        val profile = cdnProfile()
        assertSame(profile, SilcoCdnFronting.applyToProfile(profile, "", ""))
        assertSame(profile, SilcoCdnFronting.applyToProfile(profile, "not an ip", ""))
        assertSame(profile, SilcoCdnFronting.applyToProfile(profile, "", "not a host"))
        val reality = cdnProfile(security = "reality")
        assertSame(
            reality,
            SilcoCdnFronting.applyToProfile(reality, "104.16.1.2", "discord.com")
        )
    }

    @Test
    fun validationMirrorsV2rayAg() {
        assertTrue(SilcoCdnFronting.isValidFrontHost(""))
        assertTrue(SilcoCdnFronting.isValidFrontHost("speed.cloudflare.com"))
        assertTrue(SilcoCdnFronting.isValidFrontHost("one.one.one.one"))
        assertFalse(SilcoCdnFronting.isValidFrontHost("-bad.com"))
        assertFalse(SilcoCdnFronting.isValidFrontHost("bad-.com"))
        assertFalse(SilcoCdnFronting.isValidFrontHost("localhost"))
        assertFalse(SilcoCdnFronting.isValidFrontHost("a b.com"))
        assertFalse(SilcoCdnFronting.isValidFrontHost("example.c"))
        assertTrue(SilcoCdnFronting.isValidCleanIp(""))
        assertTrue(SilcoCdnFronting.isValidCleanIp("104.16.1.2"))
        assertFalse(SilcoCdnFronting.isValidCleanIp("104.16.1.256"))
        assertFalse(SilcoCdnFronting.isValidCleanIp("010.16.1.2"))
        assertFalse(SilcoCdnFronting.isValidCleanIp("example.com"))
    }

    @Test
    fun randomIpStaysInsideRange() {
        val random = Random(42)
        repeat(500) {
            val ip = SilcoCdnFronting.randomIpIn("104.16.0.0/13", random)
            assertTrue(SilcoCdnFronting.isIpv4(ip), ip)
            val octets = ip.split('.').map { it.toInt() }
            assertEquals(104, octets[0])
            assertTrue(octets[1] in 16..23, ip)
        }
        repeat(100) {
            val ip = SilcoCdnFronting.randomIpIn("188.114.96.0/20", random)
            val octets = ip.split('.').map { it.toInt() }
            assertEquals(listOf(188, 114), octets.take(2))
            assertTrue(octets[2] in 96..111, ip)
        }
    }

    @Test
    fun frontHostListIsTheAuditedV2rayAgList() {
        assertEquals(83, SilcoCdnFronting.FRONT_HOSTS.size)
        assertEquals(
            SilcoCdnFronting.FRONT_HOSTS.size,
            SilcoCdnFronting.FRONT_HOSTS.distinct().size
        )
        assertTrue(SilcoCdnFronting.FRONT_HOSTS.all {
            SilcoCdnFronting.isValidFrontHost(it)
        })
        assertEquals(15, SilcoCdnFronting.CF_RANGES.size)
    }

    @Test
    fun httpTransportEligibilityAndApply() {
        val plain = cdnProfile(security = "")
        assertFalse(SilcoCdnFronting.isCdnProfile(plain))
        assertTrue(
            SilcoCdnFronting.isCdnProfile(
                plain, SilcoCdnFronting.CdnTransport.HTTP
            )
        )
        // TLS configs and Trojan do not qualify for plain HTTP.
        assertFalse(
            SilcoCdnFronting.isCdnProfile(
                cdnProfile(), SilcoCdnFronting.CdnTransport.HTTP
            )
        )
        assertFalse(
            SilcoCdnFronting.isCdnProfile(
                cdnProfile(type = EConfigType.TROJAN, security = ""),
                SilcoCdnFronting.CdnTransport.HTTP
            )
        )
        val out = SilcoCdnFronting.applyToProfile(
            plain,
            SilcoCdnFronting.CdnOptions(
                cleanIp = "23.32.1.2",
                transport = SilcoCdnFronting.CdnTransport.HTTP,
                skipCert = true
            )
        )
        assertEquals("23.32.1.2", out.server)
        // Host filled from the original name; no SNI invented, and
        // skip-cert does not leak into a plain-HTTP profile.
        assertEquals("cdn.example.com", out.host)
        assertEquals(null, out.sni)
        assertEquals(null, out.insecure)
    }

    @Test
    fun sniModesSkipCertAndTlsProfile() {
        val profile = cdnProfile(host = "real.example.com", sni = "real.example.com")
        val preserved = SilcoCdnFronting.applyToProfile(
            profile,
            SilcoCdnFronting.CdnOptions(
                frontHost = "discord.com",
                sniMode = SilcoCdnFronting.SniMode.PRESERVE
            )
        )
        assertSame(profile, preserved)
        val noSni = SilcoCdnFronting.applyToProfile(
            profile,
            SilcoCdnFronting.CdnOptions(
                cleanIp = "104.16.1.2",
                sniMode = SilcoCdnFronting.SniMode.NO_SNI,
                skipCert = true,
                tlsProfile = SilcoCdnFronting.TlsProfile.CHROME,
                alpnMode = SilcoCdnFronting.AlpnMode.H2_HTTP11
            )
        )
        assertEquals(SilcoCdnFronting.NO_SNI_SENTINEL, noSni.sni)
        assertEquals("real.example.com", noSni.host)
        assertEquals(true, noSni.insecure)
        assertEquals("chrome", noSni.fingerPrint)
        assertEquals("h2,http/1.1", noSni.alpn)
        // The outbound builder must emit no serverName for no-SNI,
        // not back-fill the Host.
        val stream = com.v2ray.ang.dto.V2rayConfig.OutboundBean.StreamSettingsBean()
        CoreOutboundBuilder.populateTlsSettings(stream, noSni, "real.example.com")
        assertEquals(null, stream.tlsSettings?.serverName)
        assertEquals(true, stream.tlsSettings?.allowInsecure)
        assertEquals("chrome", stream.tlsSettings?.fingerprint)
    }

    @Test
    fun cdnTypesHaveRangesHostsAndProbe() {
        for (type in SilcoCdnFronting.CdnType.entries) {
            if (type == SilcoCdnFronting.CdnType.CUSTOM) continue
            assertTrue(SilcoCdnFronting.rangesFor(type).isNotEmpty(), type.name)
            assertTrue(
                SilcoCdnFronting.BUILTIN_HOSTS[type].orEmpty().isNotEmpty(), type.name
            )
            assertTrue(SilcoCdnFronting.probeHostFor(type).isNotEmpty(), type.name)
            SilcoCdnFronting.rangesFor(type).forEach { cidr ->
                assertTrue(SilcoCdnFronting.parseCidrs(cidr).isNotEmpty(), cidr)
            }
        }
        assertEquals(
            listOf("203.0.113.0/24"),
            SilcoCdnFronting.parseCidrs("203.0.113.0/24 junk 999.1.1.0/24 10.0.0.0/33")
        )
        val random = Random(7)
        repeat(200) {
            val ip = SilcoCdnFronting.pickWeightedIp(
                SilcoCdnFronting.AKAMAI_RANGES, random
            )
            assertTrue(SilcoCdnFronting.isIpv4(ip), ip)
        }
    }

    @Test
    fun commaHostAndPortNeverBecomeSniOrAuthority() {
        val p = cdnProfile(network = "grpc", host = "real.example.com,other.example.com:443")
        val out = SilcoCdnFronting.applyToProfile(p, "104.16.0.1", "")
        assertEquals("104.16.0.1", out.server)
        assertEquals("real.example.com", out.sni)
        assertEquals("real.example.com", out.authority)
    }

    @Test
    fun cleanIpNotAppliedWithoutAnyRealName() {
        // Address already an IP, SNI/Host/authority blank: swapping
        // would leave the CDN nothing to route by.
        val p = cdnProfile(server = "203.0.113.7")
        val out = SilcoCdnFronting.applyToProfile(p, "104.16.0.1", "")
        assertEquals("203.0.113.7", out.server)
    }

    @Test
    fun exportUriCarriesFrontingAndStripsNoSni() {
        val profile = cdnProfile(
            host = "real.example.com", sni = "real.example.com"
        ).apply {
            password = "00000000-0000-0000-0000-000000000001"
            path = "/ws"
        }
        val uri = SilcoCdnFronting.exportUri(
            profile,
            SilcoCdnFronting.CdnOptions(
                cleanIp = "104.16.1.2",
                frontHost = "discord.com",
                skipCert = true,
                tlsProfile = SilcoCdnFronting.TlsProfile.FIREFOX
            )
        ).orEmpty()
        assertTrue(uri.startsWith("vless://"), uri)
        assertTrue(uri.contains("104.16.1.2"), uri)
        assertTrue(uri.contains("sni=discord.com"), uri)
        assertTrue(uri.contains("host=real.example.com"), uri)
        assertTrue(uri.contains("fp=firefox"), uri)
        val noSniUri = SilcoCdnFronting.exportUri(
            profile,
            SilcoCdnFronting.CdnOptions(
                cleanIp = "104.16.1.2",
                sniMode = SilcoCdnFronting.SniMode.NO_SNI
            )
        ).orEmpty()
        assertFalse(noSniUri.contains("sni=%20"), noSniUri)
        assertFalse(noSniUri.contains("sni= "), noSniUri)
    }

    @Test
    fun aesExportRoundTrip() {
        val plain = "vless://uuid@104.16.1.2:443?sni=discord.com#CDN"
        val payload = SilcoCdnFronting.aesEncrypt(plain, "correct horse")
        assertTrue(payload.startsWith(SilcoCdnFronting.AES_PREFIX))
        assertFalse(payload.contains("104.16.1.2"))
        assertEquals(plain, SilcoCdnFronting.aesDecrypt(payload, "correct horse"))
        assertEquals(null, SilcoCdnFronting.aesDecrypt(payload, "wrong"))
        assertEquals(null, SilcoCdnFronting.aesDecrypt("vless://plain", "correct horse"))
        assertEquals(null, SilcoCdnFronting.aesDecrypt(payload, ""))
    }
}
