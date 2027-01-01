package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RealDelayTimeoutTest {

    @Test
    fun defaultKeepsPreviousFixedCap() {
        assertEquals("45", AppConfig.DEFAULT_REAL_DELAY_TEST_TIMEOUT)
        assertEquals(45, SettingsManager.normalizeRealDelayTestTimeout(45))
    }

    @Test
    fun dropdownValuesPassThrough() {
        for (value in SettingsManager.REAL_DELAY_TEST_TIMEOUT_ALLOWED) {
            assertEquals(value, SettingsManager.normalizeRealDelayTestTimeout(value))
        }
    }

    @Test
    fun storedValuesNormalizeToNearestDropdownValue() {
        assertEquals(5, SettingsManager.normalizeRealDelayTestTimeout(1))
        assertEquals(5, SettingsManager.normalizeRealDelayTestTimeout(7))
        // Tie (7.5 would be exact middle of 5/10; 25 of 20/30):
        // ties take the lower, lighter value.
        assertEquals(20, SettingsManager.normalizeRealDelayTestTimeout(25))
        assertEquals(30, SettingsManager.normalizeRealDelayTestTimeout(37))
        assertEquals(45, SettingsManager.normalizeRealDelayTestTimeout(52))
        assertEquals(60, SettingsManager.normalizeRealDelayTestTimeout(600))
        assertEquals(5, SettingsManager.normalizeRealDelayTestTimeout(-3))
    }
}
