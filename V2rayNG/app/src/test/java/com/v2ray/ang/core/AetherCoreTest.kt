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
        // ECH off (the settings default): quick turbo MASQUE scan
        // first, then the full balanced scan, then the other
        // protocols on turbo only -- never the 2100-candidate
        // balanced sweep repeated per protocol.
        val echOff = AetherCore.autoPlan(AetherCore.Settings(fragment = true))
        assertEquals(
            listOf("masque", "masque", "gool", "mim", "masque", "wg"),
            echOff.map { it.protocol }
        )
        assertEquals(
            listOf("turbo", "balanced", "turbo", "turbo", "turbo", "turbo"),
            echOff.map { it.scan }
        )
        // A heavier scan mode the user picked is never downgraded.
        val thorough = AetherCore.autoPlan(
            AetherCore.Settings(scan = "thorough")
        )
        assertTrue(thorough.all { it.scan == "thorough" })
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
    fun autoPlanTriesRememberedGatewayFirstThenScans() {
        // Phone winner 2026-12-26: remembered MASQUE gateway first
        // (no scan), ECH off, then the normal auto-scan plan.
        val plan = AetherCore.autoPlan(
            AetherCore.Settings(fragment = true, ech = true),
            rememberedPeer = "162.159.199.253:443",
            rememberedProtocol = "masque",
            rememberedTransport = "h2"
        )
        assertEquals("masque", plan[0].protocol)
        assertEquals("162.159.199.253:443", plan[0].peer)
        assertFalse(plan[0].ech)
        assertTrue(plan.drop(1).any { it.peer.isBlank() })
        // Manual peer wins: remembered gateway is ignored.
        val manual = AetherCore.autoPlan(
            AetherCore.Settings(peer = "162.159.198.9:443"),
            rememberedPeer = "162.159.199.253:443",
            rememberedProtocol = "masque",
            rememberedTransport = "h2"
        )
        assertTrue(manual.none { it.peer == "162.159.199.253:443" })
        // Pinned protocol reuses only its own remembered gateway,
        // then falls back to a scan in the same protocol.
        val pinned = AetherCore.autoPlan(
            AetherCore.Settings(protocol = "masque"),
            rememberedPeer = "162.159.199.253:443",
            rememberedProtocol = "masque",
            rememberedTransport = "h2"
        )
        assertEquals(2, pinned.size)
        assertEquals("162.159.199.253:443", pinned[0].peer)
        assertEquals("", pinned[1].peer)
        val pinnedOther = AetherCore.autoPlan(
            AetherCore.Settings(protocol = "wg"),
            rememberedPeer = "162.159.199.253:443",
            rememberedProtocol = "masque",
            rememberedTransport = "h2"
        )
        assertEquals(1, pinnedOther.size)
        assertEquals("", pinnedOther[0].peer)
        // Garbage remembered values never reach argv.
        val garbage = AetherCore.autoPlan(
            AetherCore.Settings(),
            rememberedPeer = "not-an-ip:443",
            rememberedProtocol = "masque",
            rememberedTransport = "h2"
        )
        assertTrue(garbage.none { it.peer.isNotBlank() })
    }

    @Test
    fun autoPlanRetriesSeveralRememberedGatewaysBeforeScanning() {
        val gateways = listOf(
            AetherCore.RememberedGateway("masque", "h2", "162.159.199.253:443"),
            AetherCore.RememberedGateway("masque", "h2", "162.159.198.2:443"),
            AetherCore.RememberedGateway("wg", "h2", "162.159.192.1:2408"),
            AetherCore.RememberedGateway("masque", "h2", "162.159.198.3:443"),
            // Duplicate of the first: never retried twice.
            AetherCore.RememberedGateway("masque", "h2", "162.159.199.253:443"),
        )
        val plan = AetherCore.autoPlan(AetherCore.Settings(), gateways)
        // Newest three pinned first (no scan), then scan attempts.
        assertEquals(
            listOf(
                "162.159.199.253:443", "162.159.198.2:443",
                "162.159.192.1:2408"
            ),
            plan.take(3).map { it.peer }
        )
        assertTrue(plan.drop(3).all { it.peer.isBlank() })
        // Pinned protocol reuses only its own gateways, then scans.
        val pinned = AetherCore.autoPlan(
            AetherCore.Settings(protocol = "masque"), gateways
        )
        assertEquals(
            listOf("162.159.199.253:443", "162.159.198.2:443", ""),
            pinned.map { it.peer }
        )
        assertTrue(pinned.all { it.scan == "balanced" })
    }

    @Test
    fun warpAttemptBudgetsAreBounded() {
        // Dead remembered gateway: seconds, not a minute.
        assertEquals(
            18_000L,
            AetherCore.attemptTimeoutMs(
                AetherCore.Settings(
                    protocol = "masque", peer = "162.159.198.2:443"
                ),
                rememberedAttempt = true
            )
        )
        // Manual peer keeps a generous budget.
        assertEquals(
            45_000L,
            AetherCore.attemptTimeoutMs(
                AetherCore.Settings(
                    protocol = "masque", peer = "162.159.198.2:443"
                ),
                rememberedAttempt = false
            )
        )
        assertEquals(
            40_000L,
            AetherCore.attemptTimeoutMs(
                AetherCore.Settings(protocol = "masque", scan = "turbo"),
                rememberedAttempt = false
            )
        )
        assertEquals(
            130_000L,
            AetherCore.attemptTimeoutMs(
                AetherCore.Settings(protocol = "masque", scan = "balanced"),
                rememberedAttempt = false
            )
        )
        // Whole plan capped; heavier user scan mode gets more.
        assertEquals(270_000L, AetherCore.totalBudgetMs(AetherCore.Settings()))
        assertEquals(
            360_000L,
            AetherCore.totalBudgetMs(AetherCore.Settings(scan = "ironclad"))
        )
        // Worst auto plan fits the cap with room for proofs:
        // 3 remembered + turbo + balanced + 4 turbo fallbacks.
        val worst = 3 * 18_000L + 40_000L + 130_000L + 4 * 40_000L
        assertTrue(worst > AetherCore.totalBudgetMs(AetherCore.Settings()))
    }

    @Test
    fun warpReconnectBackoffAndThreshold() {
        assertEquals(2_000L, SilcoConnect.warpReconnectBackoffMs(1))
        assertEquals(4_000L, SilcoConnect.warpReconnectBackoffMs(2))
        assertEquals(32_000L, SilcoConnect.warpReconnectBackoffMs(5))
        assertEquals(32_000L, SilcoConnect.warpReconnectBackoffMs(99))
        // A few probe failures never tear WARP down.
        assertEquals(5, SilcoConnect.warpProbeFailThreshold(3))
        assertEquals(8, SilcoConnect.warpProbeFailThreshold(8))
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
    fun identitySwapIsAllOrNothing() {
        val dir = java.nio.file.Files.createTempDirectory("aether-id").toFile()
        val scratch = java.nio.file.Files.createTempDirectory("aether-new").toFile()
        try {
            java.io.File(dir, "aether.toml").writeText("old-wg")
            java.io.File(dir, "aether-masque.toml").writeText("old-masque")
            java.io.File(scratch, "aether.toml").writeText("new-wg")
            java.io.File(scratch, "aether-masque.toml").writeText("new-masque")
            assertTrue(AetherCore.swapIdentityFiles(
                dir, scratch, listOf("aether.toml", "aether-masque.toml")))
            assertEquals("new-wg", java.io.File(dir, "aether.toml").readText())
            assertEquals("new-masque", java.io.File(dir, "aether-masque.toml").readText())
            // Missing second file: complete old identity restored.
            java.io.File(scratch, "aether-masque.toml").delete()
            assertFalse(AetherCore.swapIdentityFiles(
                dir, scratch, listOf("aether.toml", "aether-masque.toml")))
            assertEquals("new-wg", java.io.File(dir, "aether.toml").readText())
            assertEquals("new-masque", java.io.File(dir, "aether-masque.toml").readText())
            assertTrue(dir.listFiles().orEmpty().none {
                it.name.contains(".bak-") || it.name.contains(".new-")
            })
        } finally {
            dir.deleteRecursively(); scratch.deleteRecursively()
        }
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
