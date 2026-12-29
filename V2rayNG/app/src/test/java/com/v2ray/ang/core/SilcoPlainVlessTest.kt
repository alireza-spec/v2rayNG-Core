package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoPlainVlessTest {

    @Test
    fun publicIpv4NeedsTransform() {
        assertTrue(CoreConfigManager.isPublicIpLiteral("195.201.233.48"))
        assertTrue(CoreConfigManager.isPublicIpLiteral("8.8.8.8"))
    }

    @Test
    fun privateAndDomainDoNot() {
        assertFalse(CoreConfigManager.isPublicIpLiteral("127.0.0.1"))
        assertFalse(CoreConfigManager.isPublicIpLiteral("10.0.0.5"))
        assertFalse(CoreConfigManager.isPublicIpLiteral("192.168.1.1"))
        assertFalse(CoreConfigManager.isPublicIpLiteral("172.16.0.2"))
        assertFalse(CoreConfigManager.isPublicIpLiteral("example.com"))
        assertFalse(CoreConfigManager.isPublicIpLiteral("::1"))
        assertFalse(CoreConfigManager.isPublicIpLiteral("fe80::1"))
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
