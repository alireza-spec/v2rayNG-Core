package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoPlainVlessTest {

    @Test
    fun everyIpLiteralNeedsTransform() {
        // Private/CGNAT/link-local included: which ranges the core
        // counts as private is its own definition, and the redirect
        // dials the same address either way.
        assertTrue(CoreConfigManager.isIpLiteral("195.201.233.48"))
        assertTrue(CoreConfigManager.isIpLiteral("8.8.8.8"))
        assertTrue(CoreConfigManager.isIpLiteral("127.0.0.1"))
        assertTrue(CoreConfigManager.isIpLiteral("10.0.0.5"))
        assertTrue(CoreConfigManager.isIpLiteral("100.64.0.1"))
        assertTrue(CoreConfigManager.isIpLiteral("169.254.1.1"))
        assertTrue(CoreConfigManager.isIpLiteral("::1"))
        assertTrue(CoreConfigManager.isIpLiteral("fe80::1"))
    }

    @Test
    fun domainsDoNot() {
        assertFalse(CoreConfigManager.isIpLiteral("example.com"))
        assertFalse(CoreConfigManager.isIpLiteral("999.1.1.1"))
        assertFalse(CoreConfigManager.isIpLiteral(""))
    }

    @Test
    fun plainToggleOffRefusesEveryPlainVless() {
        fun vless(server: String, security: String?) = ProfileItem(
            configType = EConfigType.VLESS, server = server,
            serverPort = "443", security = security, method = "none"
        )
        // Default ON: plain candidates allowed everywhere.
        assertTrue(SilcoConnect.isConnectableProfile(vless("example.com", null), allowPlain = true))
        assertTrue(SilcoConnect.isConnectableProfile(vless("8.8.8.8", ""), allowPlain = true))
        // OFF: refused on domain, private and public hosts alike.
        assertFalse(SilcoConnect.isConnectableProfile(vless("example.com", null), allowPlain = false))
        assertFalse(SilcoConnect.isConnectableProfile(vless("192.168.1.1", ""), allowPlain = false))
        assertFalse(SilcoConnect.isConnectableProfile(vless("8.8.8.8", "none"), allowPlain = false))
        // TLS/REALITY stay eligible either way.
        assertTrue(SilcoConnect.isConnectableProfile(vless("example.com", "tls"), allowPlain = false))
        assertTrue(SilcoConnect.isConnectableProfile(vless("example.com", "reality"), allowPlain = false))
    }

    @Test
    fun udpProfilesSkipTcpSweep() {
        fun profile(type: EConfigType, network: String? = null) = ProfileItem(
            configType = type, server = "example.com",
            serverPort = "443", network = network
        )
        assertTrue(SilcoConnect.isUdpProfile(profile(EConfigType.HYSTERIA2)))
        assertTrue(SilcoConnect.isUdpProfile(profile(EConfigType.WIREGUARD)))
        assertTrue(SilcoConnect.isUdpProfile(profile(EConfigType.VLESS, "kcp")))
        assertTrue(SilcoConnect.isUdpProfile(profile(EConfigType.VMESS, "quic")))
        assertFalse(SilcoConnect.isUdpProfile(profile(EConfigType.VLESS, "tcp")))
        assertFalse(SilcoConnect.isUdpProfile(profile(EConfigType.TROJAN)))
    }

    @Test
    fun twentyNewEmergencyLinksGetFreshNumbers() {
        val registry = (13..22).joinToString("\n") { "$it https://old.example/$it" }
        val links = (1..20).map { "https://new.example/$it" }
        val numbers = SilcoConnect.emergencyNumbers(links, registry)
        assertEquals((23..42).toList(), links.map { numbers[it] })
        assertFalse(SilcoConnect.emergencyRegistryCoversAll(links, registry))
    }
}
