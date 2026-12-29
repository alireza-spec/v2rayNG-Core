package com.v2ray.ang.handler

import com.v2ray.ang.ui.mobile.main.component.MainMoreMenuAction

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.HttpFmt
import com.v2ray.ang.fmt.HysteriaFmt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VeloceLogicTest {

    private fun profile(remarks: String, server: String = "example.com") =
        ProfileItem(
            configType = EConfigType.VLESS,
            remarks = remarks,
            server = server,
            serverPort = "443",
            password = "uuid-1",
            security = "tls"
        )

    @Test
    fun sanitizeStripsControlAndBidiKeepsDuplicates() {
        assertEquals("abc", VeloceLogic.sanitizeName("a\u202Eb\u0007c"))
        assertEquals("same", VeloceLogic.sanitizeName("same"))
        assertEquals(120, VeloceLogic.sanitizeName("x".repeat(300)).length)
    }

    @Test
    fun dedupeReusesExistingAndBatchGuids() {
        val existing = mapOf("old" to profile("a"))
        val incoming = linkedMapOf(
            "fresh" to profile("renamed"),
            "new1" to profile("b", "other.com"),
            "new2" to profile("b2", "other.com")
        )
        val resolved = VeloceLogic.dedupeGuids(incoming, existing)
        assertEquals("old", resolved["fresh"])
        assertEquals("new1", resolved["new1"])
        assertEquals("new1", resolved["new2"])
    }

    @Test
    fun dedupeEmergencyBracketsNeverStealAnotherSubsRow() {
        // Same config under sub ¹; sub ²'s identical raw config is
        // a second quota and must land as its own row, not reuse
        // (and overwrite) sub ¹'s bracketed row.
        val existing = mapOf("old" to profile("Tun (SilcoNG Emergency ¹)"))
        val incoming = linkedMapOf("fresh" to profile("Tun"))
        val resolved = VeloceLogic.dedupeGuids(
            incoming, existing, preserveEmergencyBrackets = true
        )
        assertEquals("fresh", resolved["fresh"])
        // Same bracket still dedupes; unbracketed twin dedupes
        // with an unbracketed row (merged-first import).
        val sameBracket = VeloceLogic.dedupeGuids(
            linkedMapOf("x" to profile("Tun (SilcoNG Emergency ¹)")),
            existing, preserveEmergencyBrackets = true
        )
        assertEquals("old", sameBracket["x"])
        val unbracketed = VeloceLogic.dedupeGuids(
            incoming, mapOf("old" to profile("Tun")),
            preserveEmergencyBrackets = true
        )
        assertEquals("old", unbracketed["fresh"])
    }

    @Test
    fun motherCopyResolvesToBracketedTwinLoosely() {
        // Mother-file copy parses with different defaults than
        // the sub import; it must still match its bracketed
        // twin so no suffix-less duplicate row is created.
        val bracketed = profile("Tun PRO (SilcoNG Emergency \u00b3\u2074)")
            .apply {
                network = "ws"; host = "HelixGaming.IR"
                security = "none"; headerType = "none"
                alpn = "h2,http/1.1"
            }
        val mother = profile("Tun PRO").apply {
            network = "ws"; host = "helixgaming.ir"
            security = ""; headerType = null
            alpn = "http/1.1,h2"
        }
        assertEquals(
            VeloceLogic.emergencyIdentity(bracketed),
            VeloceLogic.emergencyIdentity(mother)
        )
        val resolved = VeloceLogic.dedupeGuids(
            linkedMapOf("fresh" to mother),
            mapOf("old" to bracketed),
            preserveEmergencyBrackets = true
        )
        assertEquals("old", resolved["fresh"])
        // Different credential = different quota, never merged.
        val other = profile("Tun PRO").apply {
            network = "ws"; host = "helixgaming.ir"
            password = "11111111-2222-3333-4444-555555555555"
        }
        val kept = VeloceLogic.dedupeGuids(
            linkedMapOf("fresh" to other),
            mapOf("old" to bracketed),
            preserveEmergencyBrackets = true
        )
        assertEquals("fresh", kept["fresh"])
    }

    @Test
    fun lanPortsBindAndQr() {
        assertEquals(
            listOf("socks" to 10808, "http" to 10809),
            VeloceLogic.lanPorts(VeloceLogic.LanMode.MIXED, 10808)
        )
        assertEquals(
            listOf("http" to 8080),
            VeloceLogic.lanPorts(VeloceLogic.LanMode.HTTP, 8080)
        )
        assertEquals("192.168.1.5", VeloceLogic.resolveBind("lan", "192.168.1.5"))
        assertEquals("0.0.0.0", VeloceLogic.resolveBind("all", "192.168.1.5"))
        assertNull(VeloceLogic.resolveBind("lan", null))
        assertNull(VeloceLogic.resolveBind("999.1.1.1", "192.168.1.5"))
        assertTrue(VeloceLogic.isPrivateLanIp("172.16.0.2"))
        assertFalse(VeloceLogic.isPrivateLanIp("8.8.8.8"))
        assertEquals(
            "socks5://u:p%40ss@192.168.1.5:10808#SilcoNG-LAN",
            VeloceLogic.lanQrPayload(
                VeloceLogic.LanMode.MIXED, "192.168.1.5", 10808, "u", "p@ss"
            )
        )
    }

    @Test
    fun warmReportsOnlySecond() {
        var calls = 0
        assertEquals(42L, VeloceLogic.warmResult(900L) { calls++; 42L })
        assertEquals(1, calls)
        assertEquals(-1L, VeloceLogic.warmResult(-1L) { calls++; 42L })
        assertEquals(1, calls)
    }

    @Test
    fun routingValidation() {
        assertNull(
            VeloceLogic.routingError(
                RulesetItem(
                    remarks = "r", domain = listOf("domain:example.com"),
                    outboundTag = "proxy"
                )
            )
        )
        assertEquals(
            "domain",
            VeloceLogic.routingError(
                RulesetItem(
                    remarks = "r", domain = listOf("bad domain"),
                    outboundTag = "proxy"
                )
            )
        )
        assertEquals(
            "ip",
            VeloceLogic.routingError(
                RulesetItem(
                    remarks = "r", ip = listOf("999.0.0.0/8"),
                    outboundTag = "direct"
                )
            )
        )
        assertNull(
            VeloceLogic.routingError(
                RulesetItem(
                    remarks = "r", ip = listOf("10.0.0.0/8", "geoip:ir"),
                    port = "80,443,8000-9000",
                    process = listOf("org.telegram.messenger"),
                    outboundTag = "block"
                )
            )
        )
        assertEquals(
            "port",
            VeloceLogic.routingError(
                RulesetItem(remarks = "r", port = "70000", outboundTag = "proxy")
            )
        )
        assertEquals(
            "condition",
            VeloceLogic.routingError(
                RulesetItem(remarks = "r", outboundTag = "proxy")
            )
        )
    }

    @Test
    fun selectionToggleExportDeletePartitions() {
        var selected = setOf("a")
        selected = VeloceLogic.toggleSelection(selected, "b")
        assertEquals(setOf("a", "b"), selected)
        selected = VeloceLogic.toggleSelection(selected, "a")
        assertEquals(setOf("b"), selected)

        val (exportable, skipped) = VeloceLogic.partitionExportable(
            listOf("a", "sys", "emg")
        ) { it != "a" }
        assertEquals(listOf("a"), exportable)
        assertEquals(listOf("sys", "emg"), skipped)

        val (normal, system) = VeloceLogic.partitionDeletable(
            listOf("a", "sys")
        ) { it == "sys" }
        assertEquals(listOf("a"), normal)
        assertEquals(listOf("sys"), system)
    }

    @Test
    fun selectConfigsMenuEntrySitsAboveFindSelected() {
        val entries = MainMoreMenuAction.entries
        assertEquals(
            entries.indexOf(MainMoreMenuAction.LocateSelected) - 1,
            entries.indexOf(MainMoreMenuAction.SelectConfigs)
        )
    }

    @Test
    fun httpAndHysteriaShareLinksRoundTrip() {
        val http = HttpFmt.parse("http://user:pass@proxy.example.com:8080#My%20HTTP")
        assertEquals("proxy.example.com", http?.server)
        assertEquals("user", http?.username)
        val httpLink = "http://" + HttpFmt.toUri(http!!)
        assertEquals("pass", HttpFmt.parse(httpLink)?.password)
        // Bare subscription URL is not a proxy config.
        assertNull(HttpFmt.parse("http://example.com/sub?token=abc"))

        val hy = HysteriaFmt.parse(
            "hysteria://hy.example.com:443?protocol=udp&auth=secret" +
                "&peer=sni.example.com&insecure=1&upmbps=50&downmbps=100#HY1"
        )
        assertEquals("secret", hy?.password)
        assertEquals("sni.example.com", hy?.sni)
        val hyLink = "hysteria://" + HysteriaFmt.toUri(hy!!)
        val reparsed = HysteriaFmt.parse(hyLink)
        assertEquals("secret", reparsed?.password)
        assertEquals("50", reparsed?.bandwidthUp)
    }
}
