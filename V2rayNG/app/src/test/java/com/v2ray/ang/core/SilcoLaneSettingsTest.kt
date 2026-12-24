package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoLaneSettingsTest {

    @Test
    fun flagEmojiFromRegionCode() {
        assertEquals("🇩🇪", SilcoLaneSettings.flagEmoji("DE"))
        assertEquals("🇺🇸", SilcoLaneSettings.flagEmoji("us"))
        assertEquals("", SilcoLaneSettings.flagEmoji(""))
    }

    @Test
    fun regionNamesResolve() {
        assertEquals("Germany", SilcoLaneSettings.regionName("DE"))
        assertEquals("XX", SilcoLaneSettings.regionName("XX"))
    }

    @Test
    fun transportPresetsUseKnownProtocols() {
        SilcoLaneSettings.PsiTransport.entries.forEach { transport ->
            transport.protocols?.forEach { protocol ->
                assertTrue(protocol in SilcoLaneSettings.KNOWN_PROTOCOLS, protocol)
            }
        }
        // Auto-all and custom lift / replace the limit instead of naming one.
        assertEquals(null, SilcoLaneSettings.PsiTransport.AUTO_ALL.protocols)
    }
}
