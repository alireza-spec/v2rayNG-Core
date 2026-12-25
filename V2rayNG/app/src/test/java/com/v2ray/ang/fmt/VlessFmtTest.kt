package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VlessFmtTest {

    @Test
    fun parseVlessWithQueryParams() {
        val uri = "vless://12345678-1234-1234-1234-1234567890ab@vless.example.com:443?type=ws&security=tls&sni=vless.example.com&encryption=none&path=%2Fvless#MyVless"
        val profile = VlessFmt.parse(uri)

        assertNotNull(profile)
        profile!!
        assertEquals(EConfigType.VLESS, profile.configType)
        assertEquals("vless.example.com", profile.server)
        assertEquals("443", profile.serverPort)
        assertEquals("12345678-1234-1234-1234-1234567890ab", profile.password)
        assertEquals("none", profile.method)
        assertEquals("ws", profile.network)
        assertEquals("tls", profile.security)
        assertEquals("vless.example.com", profile.sni)
        assertEquals("/vless", profile.path)
        assertEquals("MyVless", profile.remarks)
    }

    @Test
    fun parseVlessWithoutQueryParamsReturnsNull() {
        val uri = "vless://12345678-1234-1234-1234-1234567890ab@vless.example.com:443"
        val profile = VlessFmt.parse(uri)

        assertNull(profile)
    }

    @Test
    fun plainWs80EncryptionVariantsNormalizeToNone() {
        for (encryption in listOf("", "auto", "NONE", " none ")) {
            val uri = "vless://12345678-1234-1234-1234-1234567890ab@ws.example.com:80" +
                "?type=ws&security=none&encryption=${encryption.replace(" ", "%20")}&host=ws.example.com&path=%2Fws#Plain"
            val profile = VlessFmt.parse(uri)
            assertNotNull(profile, encryption)
            assertEquals("none", profile!!.method, encryption)
            assertEquals("ws", profile.network)
            assertNull(profile.security)
        }
        // Missing encryption param is plain VLESS too.
        val noEncryption = VlessFmt.parse(
            "vless://12345678-1234-1234-1234-1234567890ab@ws.example.com:80?type=ws&security=none#Plain"
        )
        assertEquals("none", noEncryption!!.method)
        // A real post-quantum encryption string passes through untouched.
        assertEquals(
            "mlkem768x25519plus.native.0rtt.ABC",
            VlessFmt.normalizeEncryption(" mlkem768x25519plus.native.0rtt.ABC ")
        )
    }

    @Test
    fun vlessUriRoundTrip() {
        val original = ProfileItem.create(EConfigType.VLESS).apply {
            server = "vless.example.com"
            serverPort = "443"
            password = "uuid-test-1234"
            method = "none"
            network = "ws"
            security = "tls"
            sni = "vless.example.com"
            path = "/ws-vless"
            remarks = "Vless RoundTrip"
        }

        val exportedUri = AppConfig.VLESS + VlessFmt.toUri(original)
        val reparsed = VlessFmt.parse(exportedUri)

        assertNotNull(reparsed)
        reparsed!!
        assertEquals(original.server, reparsed.server)
        assertEquals(original.serverPort, reparsed.serverPort)
        assertEquals(original.password, reparsed.password)
        assertEquals(original.method, reparsed.method)
        assertEquals(original.network, reparsed.network)
        assertEquals(original.security, reparsed.security)
        assertEquals(original.sni, reparsed.sni)
        assertEquals(original.path, reparsed.path)
        assertEquals(original.remarks, reparsed.remarks)
    }
}
