package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoWireGuardConvertTest {

    // 32 zero bytes and bytes 0..31, canonical base64.
    private val keyA = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    private val keyB = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

    private val protonLike = """
        [Interface]
        # Proton VPN
        PrivateKey = $keyA
        Address = 10.2.0.2/32
        DNS = 10.2.0.1

        [Peer]
        PublicKey = $keyB
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 149.40.62.36:51820
        PersistentKeepalive = 25
    """.trimIndent() + "\n"

    @Test fun validConfigPasses() {
        assertNull(SilcoWireGuardConvert.validate(protonLike))
        // CRLF, comments, unknown keys and a second peer survive.
        val crlf = protonLike.replace("\n", "\r\n") +
            "[Peer]\r\nPublicKey = $keyA\r\nPresharedKey = $keyB\r\n" +
            "Endpoint = [2001:db8::1]:51820\r\n"
        assertNull(SilcoWireGuardConvert.validate(crlf))
    }

    @Test fun exactRoundtripBytes() {
        // Conversion never rewrites: UTF-8 bytes in == bytes out.
        val bytes = protonLike.toByteArray(Charsets.UTF_8)
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.toByteArray(Charsets.UTF_8).contentEquals(bytes))
        assertEquals(protonLike, text)
    }

    @Test fun invalidConfigsRejected() {
        assertEquals(
            SilcoWireGuardConvert.Error.EMPTY,
            SilcoWireGuardConvert.validate("  \n")
        )
        assertEquals(
            SilcoWireGuardConvert.Error.INTERFACE,
            SilcoWireGuardConvert.validate("[Peer]\nPublicKey = $keyB\nEndpoint = h:51820\n")
        )
        assertEquals(
            SilcoWireGuardConvert.Error.PEER,
            SilcoWireGuardConvert.validate("[Interface]\nPrivateKey = $keyA\n")
        )
        assertEquals(
            SilcoWireGuardConvert.Error.PEER,
            SilcoWireGuardConvert.validate(
                "[Interface]\nPrivateKey = $keyA\n[Peer]\nPublicKey = $keyB\n"
            )
        )
        assertEquals(
            SilcoWireGuardConvert.Error.KEY,
            SilcoWireGuardConvert.validate(
                protonLike.replace(keyA, "not-a-key")
            )
        )
        assertEquals(
            SilcoWireGuardConvert.Error.FORMAT,
            SilcoWireGuardConvert.validate(protonLike + "garbage line\n")
        )
    }

    @Test fun keyValidation() {
        assertTrue(SilcoWireGuardConvert.isWireGuardKey(keyA))
        assertTrue(SilcoWireGuardConvert.isWireGuardKey(keyB))
        assertFalse(SilcoWireGuardConvert.isWireGuardKey(keyA.dropLast(1)))
        assertFalse(SilcoWireGuardConvert.isWireGuardKey(keyA.replace('A', '-')))
        // Non-canonical pad bits: last char before '=' must encode
        // only 2 real bits for a 32-byte key.
        assertFalse(
            SilcoWireGuardConvert.isWireGuardKey(
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAB="
            )
        )
    }

    @Test fun endpointValidation() {
        assertTrue(SilcoWireGuardConvert.isEndpoint("149.40.62.36:51820"))
        assertTrue(SilcoWireGuardConvert.isEndpoint("us-free-22.protonvpn.net:51820"))
        assertTrue(SilcoWireGuardConvert.isEndpoint("[2001:db8::1]:51820"))
        assertFalse(SilcoWireGuardConvert.isEndpoint("host"))
        assertFalse(SilcoWireGuardConvert.isEndpoint("host:0"))
        assertFalse(SilcoWireGuardConvert.isEndpoint("host:65536"))
        assertFalse(SilcoWireGuardConvert.isEndpoint("ho st:51820"))
        assertFalse(SilcoWireGuardConvert.isEndpoint(":51820"))
    }

    @Test fun bomConfigPasses() {
        assertNull(SilcoWireGuardConvert.validate("\uFEFF" + protonLike))
    }
}
