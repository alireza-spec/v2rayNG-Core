package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsSearchTest {

    @Test
    fun singleWordMatchesTitleLive() {
        assertTrue(SettingsSearch.matches("dns", "VPN DNS", null, "VPN"))
        assertTrue(SettingsSearch.matches("dn", "VPN DNS", null, "VPN"))
        assertFalse(SettingsSearch.matches("warp", "VPN DNS", null, "VPN"))
    }

    @Test
    fun descriptionAndSectionAreSearchable() {
        assertTrue(
            SettingsSearch.matches(
                "سرعت",
                "نمایش سرعت",
                "سرعت دانلود و آپلود را نشان بده",
                "رابط کاربری"
            )
        )
        assertTrue(SettingsSearch.matches("chain", "Max hops", null, "Chain & subscriptions"))
    }

    @Test
    fun persianVariantsAndZwnjAreFolded() {
        // Arabic yeh/kaf typed, Persian text stored, with ZWNJ.
        assertTrue(SettingsSearch.matches("مي‌خواهم", "میخواهم", null, ""))
        assertEquals("میخواهم", SettingsSearch.normalize("مي‌خواهم"))
    }

    @Test
    fun everyTypedWordMustMatch() {
        assertTrue(SettingsSearch.matches("vpn dns", "VPN DNS", null, "VPN"))
        assertFalse(SettingsSearch.matches("vpn warp", "VPN DNS", null, "VPN"))
        assertFalse(SettingsSearch.matches("", "VPN DNS", null, "VPN"))
    }

    @Test
    fun englishTechnicalTermsMatchInPersianMode() {
        assertTrue(
            SettingsSearch.matches(
                "mtu", "MTU شبکه خصوصی", null, "تنظیمات VPN",
                keywords = "VPN MTU VPN Settings"
            )
        )
        assertTrue(
            SettingsSearch.matches(
                "fragment", "فرگمنت", null, "فرگمنت",
                keywords = "Fragment length Fragment"
            )
        )
        assertTrue(SettingsSearch.entries.any { "SOCKS" in it.keywords })
        assertTrue(SettingsSearch.entries.any { "DNS" in it.keywords })
    }

    @Test
    fun indexCoversAllSections() {
        assertEquals(85, SettingsSearch.entries.size)
        assertEquals((0..8).toSet(), SettingsSearch.entries.map { it.section }.toSet())
    }

    @Test
    fun laneSearchCoversEachSectionIncludingCollapsedOptions() {
        // Every section has its own index; collapsed-card options are
        // indexed too, and scopes never leak into each other.
        for (scope in SilcoLaneSearch.Scope.entries) {
            val entries = SilcoLaneSearch.entriesFor(scope)
            assertTrue(entries.isNotEmpty(), scope.name)
            assertTrue(entries.all { it.scope == scope })
            assertTrue(entries.all { it.keywords.isNotBlank() })
        }
        assertTrue(
            SilcoLaneSearch.entriesFor(SilcoLaneSearch.Scope.PSIPHON)
                .any { "Psiphon" in it.keywords || "inproxy" in it.keywords.lowercase() }
        )
        assertTrue(
            SilcoLaneSearch.entriesFor(SilcoLaneSearch.Scope.WARP)
                .any { "MASQUE" in it.keywords || "WARP" in it.keywords }
        )
        assertTrue(
            SilcoLaneSearch.entriesFor(SilcoLaneSearch.Scope.CDN)
                .any { "CDN" in it.keywords || "Cloudflare" in it.keywords }
        )
        // Live single-word match through English keywords (Persian mode).
        val warp = SilcoLaneSearch.entriesFor(SilcoLaneSearch.Scope.WARP)
        assertTrue(warp.any { SettingsSearch.matches("masque", "x", null, "", it.keywords) })
        // Tools: search only, all six collapsed groups indexed,
        // live English technical terms match in Persian mode.
        val tools = SilcoLaneSearch.entriesFor(SilcoLaneSearch.Scope.TOOLS)
        assertEquals(88, tools.size)
        assertEquals(
            setOf("connection", "network", "text", "qr", "config", "diagnostics"),
            tools.map { it.group }.toSet()
        )
        assertTrue(tools.any { SettingsSearch.matches("dns hunter", "x", null, "", it.keywords) })
        assertTrue(tools.any { SettingsSearch.matches("base64", "x", null, "", it.keywords) })
        assertTrue(tools.any { SettingsSearch.matches("ech", "x", null, "", it.keywords) })
        assertTrue(tools.any { SettingsSearch.matches("wireguard conf", "x", null, "", it.keywords) })
        assertTrue(tools.any { SettingsSearch.matches("openvpn ovpn", "x", null, "", it.keywords) })

    }
}