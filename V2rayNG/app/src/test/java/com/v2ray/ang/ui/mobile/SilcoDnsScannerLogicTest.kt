package com.v2ray.ang.ui.mobile
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
class SilcoDnsScannerLogicTest {
    @Test fun parseIpsAndCidr() {
        assertEquals(listOf("1.1.1.1","8.8.8.8"), SilcoDnsScannerLogic.parseTargets("1.1.1.1\n8.8.8.8, bad 999.1.1.1"))
        val cidr = SilcoDnsScannerLogic.parseTargets("10.0.0.5/30")
        assertEquals(listOf("10.0.0.4","10.0.0.5","10.0.0.6","10.0.0.7"), cidr)
        assertTrue(SilcoDnsScannerLogic.parseTargets("10.0.0.0/8").size <= SilcoDnsScannerLogic.MAX_TARGETS)
        assertTrue(SilcoDnsScannerLogic.AUTO_RESOLVERS.size >= 50)
        assertTrue(SilcoDnsScannerLogic.AUTO_RESOLVERS.all { SilcoDnsScannerLogic.ipv4ToLong(it) != null })
    }
}
