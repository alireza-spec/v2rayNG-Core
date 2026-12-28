package com.v2ray.ang.handler

import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AngConfigManagerTest {

    @Test
    fun unsupportedAndCustomTypesAreNotExportable() {
        // These used to export as "<scheme>kotlin.Unit" garbage in
        // bulk export; they must export as "" and be filtered out.
        assertFalse(AngConfigManager.isExportableConfigType(EConfigType.CUSTOM))
        assertFalse(AngConfigManager.isExportableConfigType(EConfigType.POLICYGROUP))
        assertFalse(AngConfigManager.isExportableConfigType(EConfigType.PROXYCHAIN))
        assertFalse(AngConfigManager.isExportableConfigType(EConfigType.CUSTOM_OUTBOUND))
        assertTrue(AngConfigManager.isExportableConfigType(EConfigType.VLESS))
        assertTrue(AngConfigManager.isExportableConfigType(EConfigType.VMESS))
        assertTrue(AngConfigManager.isExportableConfigType(EConfigType.WIREGUARD))
        assertTrue(AngConfigManager.isExportableConfigType(EConfigType.HYSTERIA2))
    }

    @Test
    fun blankExportBodyIsEmptyLinkAndFilteredFromBulk() {
        assertEquals("", AngConfigManager.exportableShareLink("vless://", ""))
        assertEquals("", AngConfigManager.exportableShareLink("vless://", null))
        assertEquals("", AngConfigManager.exportableShareLink("vless://", "  "))
        assertEquals(
            "vless://abc",
            AngConfigManager.exportableShareLink("vless://", "abc")
        )
        assertEquals(
            listOf("vless://a", "trojan://b"),
            AngConfigManager.joinExportableLinks(
                listOf("vless://a", "", "  ", "trojan://b")
            )
        )
        assertEquals(
            emptyList<String>(),
            AngConfigManager.joinExportableLinks(listOf("", ""))
        )
    }

    @Test
    fun subscriptionFragmentLabelIsStrippedAndDeduped() {
        assertEquals(
            listOf("https://b.example/sub?x=1"),
            AngConfigManager.selectNewSubscriptionUrls(
                listOf(
                    "https://a.example/sub#My Label",
                    "https://b.example/sub?x=1#label",
                    "https://b.example/sub?x=1#other"
                ),
                setOf("https://a.example/sub#old")
            )
        )
    }

    @Test
    fun importSelectsOnlyNewSubscriptionUrls() {
        val existing = setOf("https://a.example/sub")
        assertEquals(
            listOf("https://b.example/sub", "https://c.example/sub"),
            AngConfigManager.selectNewSubscriptionUrls(
                listOf(
                    "https://a.example/sub",
                    "https://b.example/sub",
                    "https://b.example/sub",
                    "https://c.example/sub"
                ),
                existing
            )
        )
        // Re-importing only known links fetches nothing.
        assertEquals(
            emptyList<String>(),
            AngConfigManager.selectNewSubscriptionUrls(
                listOf("https://a.example/sub"), existing
            )
        )
    }
}
