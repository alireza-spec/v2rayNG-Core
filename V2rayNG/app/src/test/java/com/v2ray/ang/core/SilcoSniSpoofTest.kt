package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SilcoSniSpoofTest {
    private fun profile() = ProfileItem(configType = EConfigType.VLESS).apply {
        server = "real.example.com"; serverPort = "443"
        security = "tls"; sni = "real.example.com"
        spoofSni = "allowed.example.org"
    }

    @Test fun tlsFakeOnWireRealVerified() {
        val e = SilcoSniSpoof.effective(profile(), "tls", "ws", "real.example.com")
        assertEquals("allowed.example.org", e?.fakeSni)
        assertEquals("real.example.com", e?.verifyName)
    }

    @Test fun realityNeverSpoofed() {
        assertNull(SilcoSniSpoof.effective(profile(), "reality", "tcp", "real.example.com"))
    }

    @Test fun udpTransportNeverSpoofed() {
        assertNull(SilcoSniSpoof.effective(profile(), "tls", "kcp", "real.example.com"))
    }

    @Test fun echSkipsSpoof() {
        val p = profile().apply { echConfigList = "abc" }
        assertNull(SilcoSniSpoof.effective(p, "tls", "tcp", "real.example.com"))
    }

    @Test fun invalidOrSameFakeIgnored() {
        val p = profile().apply { spoofSni = "not a domain" }
        assertNull(SilcoSniSpoof.effective(p, "tls", "tcp", "real.example.com"))
        val q = profile().apply { spoofSni = "real.example.com" }
        assertNull(SilcoSniSpoof.effective(q, "tls", "tcp", "real.example.com"))
    }

    @Test fun noRealNameNoSpoofUnlessInsecureOrPinned() {
        val p = profile().apply { server = "1.2.3.4"; sni = null; host = null }
        assertNull(SilcoSniSpoof.effective(p, "tls", "tcp", null))
        p.insecure = true
        assertEquals("allowed.example.org",
            SilcoSniSpoof.effective(p, "tls", "tcp", null)?.fakeSni)
    }

    @Test fun fragmentDefaultOnWithSpoof() {
        assertEquals(true,
            SilcoSniSpoof.wantsFragment(profile(), "tls", "tcp", "real.example.com"))
        val p = profile().apply { spoofSniFragment = false }
        assertEquals(false,
            SilcoSniSpoof.wantsFragment(p, "tls", "tcp", "real.example.com"))
    }
}
