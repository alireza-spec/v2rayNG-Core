package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SilcoEmergencyNamingTest {

    @Test
    fun stripsProviderSuffixAndAppendsBracket() {
        assertEquals(
            "Tun PRO 🇩🇪 (SilcoNG Emergency ¹)",
            SilcoConnect.emergencyRemarks("Tun PRO 🇩🇪-refgift_290795587_1798114098", 1)
        )
        assertEquals(
            "CloudFlare 🟠 (SilcoNG Emergency ¹)",
            SilcoConnect.emergencyRemarks("CloudFlare 🟠-refgift_290795587_1798114098", 1)
        )
        assertEquals(
            "Tun PRO 🇩🇪 (SilcoNG Emergency ¹)",
            SilcoConnect.emergencyRemarks("Tun PRO 🇩🇪-refgift_290795587_1798114098|2GB|29D", 1)
        )
        assertEquals(
            "Tunnel ⚡ (SilcoNG Emergency ²)",
            SilcoConnect.emergencyRemarks("Tunnel ⚡-refgift_290795587_1798114098", 2)
        )
    }

    @Test
    fun keepsInitialNameUnchanged() {
        assertEquals(
            "Some Other Server (SilcoNG Emergency ³)",
            SilcoConnect.emergencyRemarks("Some Other Server", 3)
        )
    }

    @Test
    fun multiDigitSuperscript() {
        assertEquals("¹¹", SilcoConnect.superscript(11))
        assertEquals("¹⁰⁰", SilcoConnect.superscript(100))
    }

    @Test
    fun numbersNeverRestart() {
        val registry = "1\thttps://a.example/sub\n2\thttps://b.example/sub\n"
        val numbers = SilcoConnect.emergencyNumbers(
            listOf("https://c.example/sub", "https://a.example/sub"),
            registry
        )
        assertEquals(3, numbers["https://c.example/sub"])
        assertEquals(1, numbers["https://a.example/sub"])
    }
}
