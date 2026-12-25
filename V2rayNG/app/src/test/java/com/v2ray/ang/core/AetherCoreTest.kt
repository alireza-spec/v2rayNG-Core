package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AetherCoreTest {

    @Test
    fun cliMappingMasqueH2() {
        val args = AetherCore.Settings(
            protocol = "masque", scan = "thorough", ip = "both",
            transport = "h2", noize = "gfw", ech = true, fragment = true,
            peer = "162.159.198.2:443", exitLoc = "de,se",
            dns = "1.1.1.1,2606:4700:4700::1111", keepalive = 15,
        ).args(10820, "/data/aether/aether.toml")
        assertEquals(
            listOf(
                "--bind", "127.0.0.1:10820",
                "--config", "/data/aether/aether.toml",
                "--scan", "thorough",
                "--ip", "both",
                "--protocol", "masque",
                "--h2",
                "--noize", "gfw",
                "--ech", "auto",
                "--fragment",
                "--peer", "162.159.198.2:443",
                "--exit-loc", "DE,SE",
                "--dns", "1.1.1.1,2606:4700:4700::1111",
                "--keepalive", "15",
            ),
            args
        )
    }

    @Test
    fun cliMappingNestedModes() {
        val classic = AetherCore.Settings(
            protocol = "gool-classic", peer = "162.159.198.2:443,162.159.198.3:8443"
        ).args(1, "c.toml")
        assertTrue("--gool-classic" in classic)
        assertFalse("--protocol" in classic)
        assertTrue("--wiw-peers" in classic)
        assertFalse("--h2" in classic || "--h3" in classic)

        val gool = AetherCore.Settings(
            protocol = "gool", transport = "h3",
            peer = "162.159.198.2:443", nat64 = "NL,GB"
        ).args(1, "c.toml")
        assertTrue("--gool-peer" in gool)
        assertTrue("--h3" in gool)
        assertEquals("NL,GB", gool[gool.indexOf("--nat64") + 1])

        val mim = AetherCore.Settings(
            protocol = "mim", peer = "162.159.198.2:443,162.159.198.3:443"
        ).args(1, "c.toml")
        assertTrue("--mim-peers" in mim)
        // NAT64 is gool-only and never leaks into other modes.
        assertFalse("--nat64" in mim)

        val wg = AetherCore.Settings(protocol = "wg").args(1, "c.toml")
        assertFalse("--h2" in wg || "--h3" in wg)
    }

    @Test
    fun validationRejectsBadValues() {
        assertEquals("", AetherCore.validate(AetherCore.Settings()))
        assertEquals(
            "protocol",
            AetherCore.validate(AetherCore.Settings(protocol = "tor"))
        )
        assertEquals(
            "peer",
            AetherCore.validate(
                AetherCore.Settings(protocol = "masque", peer = "example.com:443")
            )
        )
        assertEquals(
            "peer",
            AetherCore.validate(
                AetherCore.Settings(
                    protocol = "mim",
                    peer = "162.159.198.2:443,162.159.198.2:443"
                )
            )
        )
        assertEquals(
            "exitLoc",
            AetherCore.validate(AetherCore.Settings(exitLoc = "DEU"))
        )
        assertEquals("", AetherCore.validate(AetherCore.Settings(exitLoc = "!IR,AZ")))
        assertEquals(
            "dns",
            AetherCore.validate(AetherCore.Settings(dns = "dns.google"))
        )
        assertEquals(
            "keepalive",
            AetherCore.validate(AetherCore.Settings(keepalive = 9999))
        )
        assertEquals(
            "",
            AetherCore.validate(
                AetherCore.Settings(nat64 = "2606:4700:4700::/96")
            )
        )
    }

    @Test
    fun autoPlanPutsMasqueH2AndNestedBeforeRawWireGuard() {
        val plan = AetherCore.autoPlan(AetherCore.Settings(fragment = true, ech = true))
        assertEquals(
            listOf("masque", "masque", "gool", "mim", "masque", "wg"),
            plan.map { it.protocol }
        )
        assertEquals("h2", plan[0].transport)
        assertTrue(plan[0].fragment)
        // ECH-off fallback: provisioning must survive a dead DNS.
        assertTrue(plan.drop(1).none { it.ech })
        assertEquals("h3", plan[4].transport)
        // ECH off (the settings default) dedupes the first two
        // attempts into one first-round MASQUE H2.
        val echOff = AetherCore.autoPlan(AetherCore.Settings(fragment = true))
        assertEquals(
            listOf("masque", "gool", "mim", "masque", "wg"),
            echOff.map { it.protocol }
        )
        assertTrue(echOff.none { it.ech })
        // Fragment off is respected, never forced back on.
        assertTrue(
            AetherCore.autoPlan(AetherCore.Settings()).none { it.fragment }
        )
        // A pinned protocol is respected exactly: one attempt.
        val pinned = AetherCore.autoPlan(AetherCore.Settings(protocol = "wg"))
        assertEquals(1, pinned.size)
        assertEquals("wg", pinned[0].protocol)
        // A pair peer only fits the nested modes.
        val pair = AetherCore.autoPlan(
            AetherCore.Settings(peer = "162.159.198.2:443,162.159.198.3:443")
        )
        assertEquals(listOf("mim", "gool-classic"), pair.map { it.protocol })
    }

    @Test
    fun endpointScanParsing() {
        assertEquals(
            "162.159.198.2:443",
            AetherCore.scannedEndpoint(
                "masque",
                listOf("INFO selected MASQUE gateway 162.159.198.2:443 (rtt 40ms)")
            )
        )
        assertEquals(
            "162.159.198.3:8443",
            AetherCore.scannedEndpoint(
                "wg",
                listOf(
                    "selected WireGuard endpoint 162.159.198.2:443",
                    "using cloudflare edge 162.159.198.3:8443"
                )
            )
        )
        assertEquals(
            "162.159.198.3:443",
            AetherCore.scannedEndpoint(
                "gool",
                listOf("gool ready: masque 162.159.198.2:443 carries wireguard 162.159.198.3:443")
            )
        )
        assertEquals(
            "162.159.198.2:443,162.159.198.3:443",
            AetherCore.scannedEndpoint(
                "mim",
                listOf(
                    "masque-in-masque ready: 162.159.198.2:443 (outer) and " +
                        "162.159.198.3:443 (inner)"
                )
            )
        )
        assertNull(AetherCore.scannedEndpoint("masque", listOf("scanning...")))
    }

    @Test
    fun abiSupportAndKeyFiles() {
        assertTrue(AetherCore.cpuSupported(listOf("arm64-v8a", "armeabi-v7a")))
        assertTrue(AetherCore.cpuSupported(listOf("x86_64")))
        // No upstream 32-bit x86 binary: honest fallback territory.
        assertFalse(AetherCore.cpuSupported(listOf("x86")))
        assertEquals(
            listOf("aether-masque.toml", "aether-masque-gool.toml"),
            AetherCore.keyFiles("gool")
        )
        assertNull(AetherCore.keyFiles("bogus"))
    }

    @Test
    fun logSanitizingHidesSecrets() {
        val line = AetherCore.sanitizeLogLine(
            "registered private_key=ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789 token: abc123"
        )
        assertFalse("ABCDEFGHIJKLMNOP" in line)
        assertFalse("abc123" in line)
        assertTrue("private_key=•••" in line)
    }

    @Test
    fun warpAttemptNumberingIsUnified() {
        val attempts = SilcoConnect.WarpAttempts(37)
        assertEquals(1 to 37, attempts.next())
        assertEquals(2 to 37, attempts.next())
        attempts.total += 6
        assertEquals(3 to 43, attempts.next())
    }

    @Test
    fun masquePrecheckOrdering() {
        val consumer = SilcoConnect.MasqueCandidate("162.159.198.2", 443, h3 = false)
        val zt = SilcoConnect.MasqueCandidate(
            "162.159.198.2", 443, h3 = false, sni = "zt-masque.cloudflareclient.com"
        )
        val dead = SilcoConnect.MasqueCandidate("162.159.198.10", 443, h3 = false)
        val h3 = SilcoConnect.MasqueCandidate("162.159.198.1", 443, h3 = true)
        val ordered = SilcoConnect.orderMasqueCandidates(
            listOf(consumer, zt, dead, h3),
            mapOf(
                consumer.precheckKey to SilcoConnect.MasquePrecheck("tls", 300),
                zt.precheckKey to SilcoConnect.MasquePrecheck("ok", 120),
                dead.precheckKey to SilcoConnect.MasquePrecheck("tcp", 2500),
            )
        )
        // Reachable first, TLS-dead next, TCP-dead after, H3 last.
        assertEquals(listOf(zt, consumer, dead, h3), ordered)
    }

    @Test
    fun masqueCandidatesCarrySniAndFingerprintVariantsEarly() {
        val candidates = SilcoConnect.masqueCandidates("162.159.198.1")
        val head = candidates.take(7)
        assertTrue(head.any { it.sni == "zt-masque.cloudflareclient.com" })
        assertTrue(head.any { it.sni == "www.cloudflare.com" })
        assertTrue(head.any { !it.h3 && !it.fingerprint })
        assertTrue(head.any { it.fragment })
        assertTrue(head.none { it.h3 })
    }

    @Test
    fun sessionDeathIsVisibleAndStopKills() {
        val process = ProcessBuilder("sleep", "30").start()
        val session = AetherCore.Session(
            process, 10820, AetherCore.Settings(protocol = "masque")
        ) {}
        assertTrue(session.alive())
        session.stop()
        assertFalse(session.alive())
        assertNull(session.exitCode()?.takeIf { it == 0 })
    }
}
