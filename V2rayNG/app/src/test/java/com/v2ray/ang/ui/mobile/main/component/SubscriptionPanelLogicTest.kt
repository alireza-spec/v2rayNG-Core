package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubscriptionPanelLogicTest {

    @Test
    fun panelLanguageDefaultsToEnglish() {
        assertFalse(panelIsFa(null))
        assertFalse(panelIsFa("en"))
        assertFalse(panelIsFa("garbage"))
        assertTrue(panelIsFa("fa"))
    }

    @Test
    fun percentOneDecimalBothLanguages() {
        assertEquals("11.3%", formatPanelPercent(0.1128f, fa = false))
        assertEquals("۱۱٫۳٪", formatPanelPercent(0.1128f, fa = true))
        assertEquals("100.0%", formatPanelPercent(1.5f, fa = false))
        assertEquals("0.0%", formatPanelPercent(-0.2f, fa = false))
    }

    @Test
    fun trafficTwoDecimalsTrimmed() {
        assertEquals("0.23 GB", formatPanelTraffic(242_203_929L, fa = false))
        assertEquals("2 GB", formatPanelTraffic(2_147_483_648L, fa = false))
        assertEquals("۱٫۷۷ GB", formatPanelTraffic(1_905_279_719L, fa = true))
    }

    @Test
    fun ringColorGradientGreenYellowRed() {
        assertEquals(Color(0xFF30A46C), usageBarColor(0f, expired = false))
        assertEquals(Color(0xFFF5D90A), usageBarColor(0.7f, expired = false))
        assertEquals(Color(0xFFE5484D), usageBarColor(1f, expired = false))
        assertEquals(Color(0xFFE5484D), usageBarColor(0.1f, expired = true))
    }
}
