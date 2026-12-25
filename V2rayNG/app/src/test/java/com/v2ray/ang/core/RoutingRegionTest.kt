package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.RulesetItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RoutingRegionTest {

    private fun directIp(code: String) =
        RulesetItem(remarks = "ip", outboundTag = "direct", ip = listOf("geoip:$code"))

    private fun directDomain(code: String) =
        RulesetItem(remarks = "domain", outboundTag = "direct", domain = listOf("geosite:$code"))

    @Test
    fun iranCategoryPairIsDetected() {
        val rules = listOf(
            RulesetItem(remarks = "ads", outboundTag = "block", domain = listOf("geosite:category-ads-all")),
            directIp("private"),
            directDomain("private"),
            directIp("ir"),
            directDomain("category-ir"),
            RulesetItem(remarks = "rest", outboundTag = "proxy", port = "0-65535"),
        )
        assertEquals("ir", CoreConfigContextBuilder.routingRegionFromRules(rules))
    }

    @Test
    fun chinaPairStillDetected() {
        assertEquals(
            "cn",
            CoreConfigContextBuilder.routingRegionFromRules(listOf(directIp("cn"), directDomain("cn")))
        )
    }

    @Test
    fun lanPairAloneIsNotARegion() {
        assertNull(
            CoreConfigContextBuilder.routingRegionFromRules(
                listOf(directIp("private"), directDomain("private"))
            )
        )
    }

    @Test
    fun mismatchedOrProxyPairIsNotARegion() {
        assertNull(
            CoreConfigContextBuilder.routingRegionFromRules(listOf(directIp("ir"), directDomain("category-ru")))
        )
        val proxyPair = listOf(
            RulesetItem(remarks = "ip", outboundTag = "proxy", ip = listOf("geoip:ir")),
            RulesetItem(remarks = "domain", outboundTag = "proxy", domain = listOf("geosite:category-ir")),
        )
        assertNull(CoreConfigContextBuilder.routingRegionFromRules(proxyPair))
    }

    @Test
    fun disabledPairIsIgnored() {
        val rules = listOf(
            directIp("ir").copy(enabled = false),
            directDomain("category-ir"),
        )
        assertNull(CoreConfigContextBuilder.routingRegionFromRules(rules))
    }
}
