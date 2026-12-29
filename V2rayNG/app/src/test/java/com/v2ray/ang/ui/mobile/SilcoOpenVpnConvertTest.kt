package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoOpenVpnConvertTest {

    private val protonLike = """
        client
        dev tun
        proto udp
        remote 149.40.62.36 51820
        resolv-retry infinite
        nobind
        persist-key
        persist-tun
        auth-user-pass
        remote-cert-tls server
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIBszCCAVmgAwIBAgIUaGVsbG8=
        -----END CERTIFICATE-----
        </ca>
        <tls-auth>
        -----BEGIN OpenVPN Static key V1-----
        aabbccdd
        -----END OpenVPN Static key V1-----
        </tls-auth>
        key-direction 1
    """.trimIndent() + "\n"

    @Test fun validConfigPasses() {
        assertNull(SilcoOpenVpnConvert.validate(protonLike))
        assertNull(
            SilcoOpenVpnConvert.validate(
                protonLike.replace("\n", "\r\n") + "# comment\r\nremote backup.example.com 443 tcp\r\n"
            )
        )
    }

    @Test fun exactRoundtripBytes() {
        val bytes = protonLike.toByteArray(Charsets.UTF_8)
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.toByteArray(Charsets.UTF_8).contentEquals(bytes))
        assertEquals(protonLike, text)
    }

    @Test fun invalidConfigsRejected() {
        assertEquals(
            SilcoOpenVpnConvert.Error.EMPTY,
            SilcoOpenVpnConvert.validate(" \n")
        )
        assertEquals(
            SilcoOpenVpnConvert.Error.REMOTE,
            SilcoOpenVpnConvert.validate("client\ndev tun\n")
        )
        assertEquals(
            SilcoOpenVpnConvert.Error.REMOTE,
            SilcoOpenVpnConvert.validate("client\nremote host 99999\n")
        )
        assertEquals(
            SilcoOpenVpnConvert.Error.BLOCK,
            SilcoOpenVpnConvert.validate(protonLike.replace("</ca>", ""))
        )
        assertEquals(
            SilcoOpenVpnConvert.Error.BLOCK,
            SilcoOpenVpnConvert.validate("remote h 1194\n<ca>\n</ca>\n")
        )
    }

    @Test fun connectionBlockAndBomPass() {
        val text = "\uFEFFclient\ndev tun\n<connection>\n" +
            "remote vpn.example.com 1194 udp\n</connection>\n" +
            "<ca>\ncert\n</ca>\n"
        assertNull(SilcoOpenVpnConvert.validate(text))
    }
}
