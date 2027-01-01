package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.google.gson.Gson
import com.v2ray.ang.dto.V2rayConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoChainTest {
    private fun entry(guid: String, remarks: String, after: String? = null,
                      type: EConfigType = EConfigType.VLESS, system: Boolean? = null) =
        ProfileEntry(guid, ProfileItem(configType = type).apply {
            this.remarks = remarks; server = "example.com"; serverPort = "443"
            chainAfterGuid = after; systemProfile = system
        })

    @Test fun aloneByDefault() {
        val a = entry("a", "A")
        assertEquals(listOf("a"), SilcoChain.resolve(a) { _, _ -> null }.map { it.guid })
    }

    @Test fun thisAfterOtherExitFirst() {
        val b = entry("b", "B"); val a = entry("a", "A", after = "b")
        val all = mapOf("a" to a, "b" to b)
        assertEquals(listOf("a", "b"),
            SilcoChain.resolve(a) { g, _ -> all[g] }.map { it.guid })
    }

    @Test fun loopStops() {
        val a = entry("a", "A", after = "b"); val b = entry("b", "B", after = "a")
        val all = mapOf("a" to a, "b" to b)
        assertEquals(listOf("a", "b"),
            SilcoChain.resolve(a) { g, _ -> all[g] }.map { it.guid })
    }

    @Test fun missingTargetFallsBackAlone() {
        val a = entry("a", "A", after = "gone")
        assertEquals(listOf("a"), SilcoChain.resolve(a) { _, _ -> null }.map { it.guid })
    }

    @Test fun systemAndComplexNeverHop() {
        val psi = entry("p", "Psiphon", system = true)
        val a = entry("a", "A", after = "p")
        assertEquals(listOf("a"), SilcoChain.resolve(a) { _, _ -> psi }.map { it.guid })
        val grp = entry("g", "G", type = EConfigType.PROXYCHAIN)
        val c = entry("c", "C", after = "g")
        assertEquals(listOf("c"), SilcoChain.resolve(c) { _, _ -> grp }.map { it.guid })
    }

    @Test fun wireguardCleanIpAfterVless() {
        val vless = entry("v", "Fast")
        val wg = entry("w", "Proton WG", after = "v", type = EConfigType.WIREGUARD)
        assertEquals(listOf("w", "v"),
            SilcoChain.resolve(wg) { g, _ -> if (g == "v") vless else null }.map { it.guid })
    }

    @Test fun maxHopsSettingCapsChain() {
        val c = entry("c", "C"); val b = entry("b", "B", after = "c")
        val a = entry("a", "A", after = "b")
        val all = mapOf("a" to a, "b" to b, "c" to c)
        assertEquals(listOf("a", "b"),
            SilcoChain.resolve(a, maxDepth = 1) { g, _ -> all[g] }.map { it.guid })
        assertEquals(listOf("a", "b", "c"),
            SilcoChain.resolve(a, maxDepth = 99) { g, _ -> all[g] }.map { it.guid })
    }

    @Test fun copyOfSelfIsNotAHop() {
        // Same server/credentials under a new GUID = duplicate hop.
        val copy = entry("a-copy", "A copy")
        val a = entry("a", "A", after = "a-copy")
        assertEquals(listOf("a"),
            SilcoChain.resolve(a) { _, _ -> copy }.map { it.guid })
    }

    @Test fun wireguardChainUsesDialerProxyNotProxySettings() {
        val wg = V2rayConfig.OutboundBean(tag = "proxy", protocol = "wireguard")
        wg.proxySettings = V2rayConfig.OutboundBean.ProxySettingsBean(tag = "hop", transportLayer = true)
        wg.proxySettings = null
        wg.ensureSockopt().dialerProxy = "hop"
        val json = Gson().toJson(wg)
        assertTrue(json.contains("\"dialerProxy\":\"hop\""))
        assertFalse(json.contains("proxySettings"))
    }
}
