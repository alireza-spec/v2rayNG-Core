package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoToolLogicTest {

    private val defaults = listOf(80, 443)

    @Test
    fun parseHostPortsPlainHostUsesDefaults() {
        val parsed = SilcoToolLogic.parseHostPorts("example.com", defaults)
        assertEquals("example.com", parsed.host)
        assertEquals(defaults, parsed.ports)
        assertNull(parsed.error)
    }

    @Test
    fun parseHostPortsExplicitPorts() {
        assertEquals(
            listOf(8443),
            SilcoToolLogic.parseHostPorts("example.com:8443", defaults).ports
        )
        assertEquals(
            listOf(80, 443),
            SilcoToolLogic.parseHostPorts("1.1.1.1:80,443", defaults).ports
        )
        val fromUrl = SilcoToolLogic.parseHostPorts("https://user@example.com:8443/path?x=1", defaults)
        assertEquals("example.com", fromUrl.host)
        assertEquals(listOf(8443), fromUrl.ports)
    }

    @Test
    fun parseHostPortsIpv6() {
        val bracketed = SilcoToolLogic.parseHostPorts("[2606:4700:4700::1111]:8443", defaults)
        assertEquals("2606:4700:4700::1111", bracketed.host)
        assertEquals(listOf(8443), bracketed.ports)
        val bare = SilcoToolLogic.parseHostPorts("2606:4700:4700::1111", defaults)
        assertEquals("2606:4700:4700::1111", bare.host)
        assertEquals(defaults, bare.ports)
    }

    @Test
    fun parseHostPortsRejectsBadInput() {
        assertEquals(
            SilcoToolLogic.ParseError.EMPTY,
            SilcoToolLogic.parseHostPorts("  ", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_HOST,
            SilcoToolLogic.parseHostPorts("not a host!", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_HOST,
            SilcoToolLogic.parseHostPorts("999.1.1.1", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_PORT,
            SilcoToolLogic.parseHostPorts("example.com:0", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_PORT,
            SilcoToolLogic.parseHostPorts("example.com:70000", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_PORT,
            SilcoToolLogic.parseHostPorts("example.com:abc", defaults).error
        )
    }

    @Test
    fun parseHostListDefaultsAndInvalid() {
        val (targets, invalid) = SilcoToolLogic.parseHostList("", listOf("google.com"))
        assertEquals(listOf("google.com" to 443), targets)
        assertTrue(invalid.isEmpty())

        val (targets2, invalid2) = SilcoToolLogic.parseHostList(
            "a.com, b.com:8443\nbad_host!", listOf("google.com")
        )
        assertEquals(listOf("a.com" to 443, "b.com" to 8443), targets2)
        assertEquals(listOf("bad_host!"), invalid2)
    }

    @Test
    fun parseHostListCapsAndReportsDropped() {
        // Entries past the 20-entry cap are reported, not silently dropped.
        val many = (0 until 25).joinToString(" ") { "h$it.com" }
        val (targets, invalid) = SilcoToolLogic.parseHostList(many, listOf("google.com"))
        assertEquals(20, targets.size)
        assertEquals((20 until 25).map { "h$it.com" }, invalid)

        // Expanded (host, port) targets are capped: 4 entries x 32 ports
        // would otherwise fire 128 parallel connects.
        val ports = (1000 until 1032).joinToString(",")
        val (targets2, invalid2) = SilcoToolLogic.parseHostList(
            "a.com:$ports b.com:$ports c.com:$ports d.com:$ports",
            listOf("google.com")
        )
        assertEquals(100, targets2.size)
        assertEquals(listOf("d.com:$ports"), invalid2)
    }

    @Test
    fun base64UrlSafeRoundTrip() {
        // Bytes whose standard Base64 contains '+' and '/'.
        val text = ">>>???>>>"
        val (standard, urlSafe) = SilcoToolLogic.base64Encode(text)
        assertTrue(standard.contains('+') || standard.contains('/'))
        assertTrue(!urlSafe.contains('+') && !urlSafe.contains('/') && !urlSafe.contains('='))
        assertEquals(text, SilcoToolLogic.base64Decode(standard))
        assertEquals(text, SilcoToolLogic.base64Decode(urlSafe))
        // Missing padding and stray whitespace are accepted.
        assertEquals("hello", SilcoToolLogic.base64Decode("aGVs bG8"))
        assertEquals("hello", SilcoToolLogic.base64Decode("aGVsbG8="))
    }

    @Test
    fun base64DecodeRejectsGarbage() {
        assertNull(SilcoToolLogic.base64Decode(""))
        assertNull(SilcoToolLogic.base64Decode("!!!not-base64!!!"))
        assertNull(SilcoToolLogic.base64Decode("a"))
        assertNull(SilcoToolLogic.base64Decode("ab=cd"))
    }

    @Test
    fun extractConfigsFromMessyText() {
        val text = """
            check this (vless://uuid@host.example:443?security=tls&amp;sni=a.example#My Server)
            and trojan://pass@other.example:8443#T2, plus ss://abc@1.2.3.4:8388.
            duplicate vless://uuid@host.example:443?security=tls&amp;sni=a.example#My
        """.trimIndent()
        val found = SilcoToolLogic.extractConfigs(text)
        assertEquals(3, found.size)
        assertTrue(found[0].contains("security=tls&sni=a.example"))
        assertTrue(found.none { it.endsWith(")") || it.endsWith(",") || it.endsWith(".") })
    }

    @Test
    fun extractConfigsFromBase64Blob() {
        val inner = "vless://uuid@host.example:443#One\ntrojan://pass@other.example:443#Two"
        val blob = SilcoToolLogic.base64Encode(inner).second
        assertEquals(2, SilcoToolLogic.extractConfigs(blob).size)
        assertTrue(SilcoToolLogic.extractConfigs("no configs here").isEmpty())
        assertTrue(SilcoToolLogic.extractConfigs("").isEmpty())
    }

    @Test
    fun modifyConfigHostPreservesEverythingElse() {
        val config = "vless://uuid-1@old.example:443?security=tls&sni=keep.example&path=%2Fws#Remark"
        assertEquals(
            "vless://uuid-1@104.16.0.1:443?security=tls&sni=keep.example&path=%2Fws#Remark",
            SilcoToolLogic.modifyConfigHost(config, "104.16.0.1")
        )
        // Replacement port wins over the config port.
        assertEquals(
            "vless://uuid-1@104.16.0.1:8443?security=tls&sni=keep.example&path=%2Fws#Remark",
            SilcoToolLogic.modifyConfigHost(config, "104.16.0.1:8443")
        )
        // IPv6 replacements are bracketed; IPv6 config hosts parse too.
        assertEquals(
            "vless://uuid-1@[2606:4700::1]:443?security=tls&sni=keep.example&path=%2Fws#Remark",
            SilcoToolLogic.modifyConfigHost(config, "2606:4700::1")
        )
        val v6Config = "trojan://pass@[2001:db8::1]:8443?sni=x.example#R"
        assertEquals(
            "trojan://pass@104.16.0.1:8443?sni=x.example#R",
            SilcoToolLogic.modifyConfigHost(v6Config, "104.16.0.1")
        )
    }

    @Test
    fun modifyConfigHostRejectsBadInput() {
        val config = "vless://uuid@old.example:443#R"
        assertNull(SilcoToolLogic.modifyConfigHost(config, "not a host!"))
        assertNull(SilcoToolLogic.modifyConfigHost(config, "example.com:99999"))
        assertNull(SilcoToolLogic.modifyConfigHost("vmess://eyJ2IjoiMiJ9", "1.2.3.4"))
        assertNull(SilcoToolLogic.modifyConfigHost("not a config", "1.2.3.4"))
    }

    @Test
    fun sanitizeFileName() {
        assertEquals("file.zip", SilcoToolLogic.sanitizeFileName("file.zip", "fallback"))
        assertEquals("passwd", SilcoToolLogic.sanitizeFileName("../../etc/passwd", "fallback"))
        assertEquals("a_b_c.txt", SilcoToolLogic.sanitizeFileName("a:b?c.txt", "fallback"))
        assertEquals("fallback", SilcoToolLogic.sanitizeFileName("", "fallback"))
        assertEquals("fallback", SilcoToolLogic.sanitizeFileName("..", "fallback"))
        assertTrue(
            SilcoToolLogic.sanitizeFileName("x".repeat(200) + ".zip", "fallback")
                .let { it.length <= 120 && it.endsWith(".zip") }
        )
    }

    @Test
    fun privateOrLocalIp() {
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("192.168.1.1"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("10.0.0.2"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("172.19.0.1"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("fe80::1"))
        assertTrue(!SilcoToolLogic.isPrivateOrLocalIp("1.1.1.1"))
        assertTrue(!SilcoToolLogic.isPrivateOrLocalIp("2606:4700:4700::1111"))
    }

    @Test
    fun ipv6Strictness() {
        assertTrue(SilcoToolLogic.isIpv6("::"))
        assertTrue(SilcoToolLogic.isIpv6("::ffff:1.2.3.4"))
        assertTrue(SilcoToolLogic.isIpv6("fe80::1%eth0"))
        assertTrue(SilcoToolLogic.isIpv6("1:2:3:4:5:6:7:8"))
        assertTrue(!SilcoToolLogic.isIpv6(":::"))
        assertTrue(!SilcoToolLogic.isIpv6("1::2::3"))
        assertTrue(!SilcoToolLogic.isIpv6(":1:2"))
        assertTrue(!SilcoToolLogic.isIpv6("1:2:"))
        assertTrue(!SilcoToolLogic.isIpv6("1.2.3.4::"))
        assertTrue(!SilcoToolLogic.isIpv6("1:2:3:4:5:6:7:8:9"))
        assertTrue(!SilcoToolLogic.isIpv6("12345::"))
        assertTrue(!SilcoToolLogic.isIpv6("example.com"))
    }

    @Test
    fun privateOrLocalIpExtended() {
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("::ffff:192.168.1.1"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("::"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("224.0.0.1"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("255.255.255.255"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("198.18.0.1"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("2001:db8::1"))
        assertTrue(SilcoToolLogic.isPrivateOrLocalIp("fe80::1%wlan0"))
        assertTrue(!SilcoToolLogic.isPrivateOrLocalIp("::ffff:8.8.8.8"))
        assertTrue(!SilcoToolLogic.isPrivateOrLocalIp("fc.example.com"))
        assertTrue(!SilcoToolLogic.isPrivateOrLocalIp("8.8.8.8"))
    }

    @Test
    fun parseHostPortsEmptyPortAndBracketRules() {
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_PORT,
            SilcoToolLogic.parseHostPorts("example.com:", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_PORT,
            SilcoToolLogic.parseHostPorts("example.com:+443", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_HOST,
            SilcoToolLogic.parseHostPorts("[example.com]:443", defaults).error
        )
        assertEquals(
            SilcoToolLogic.ParseError.INVALID_HOST,
            SilcoToolLogic.parseHostPorts("[::1]extra", defaults).error
        )
        // Internationalised names come back as punycode.
        val idn = SilcoToolLogic.parseHostPorts("مثال.com", defaults)
        assertNull(idn.error)
        assertTrue(idn.host.startsWith("xn--"))
    }

    @Test
    fun parseHostListMultiPortExpands() {
        val (targets, invalid) = SilcoToolLogic.parseHostList(
            "a.com:80,443 b.com, c.com:8443", listOf("google.com")
        )
        assertEquals(
            listOf("a.com" to 80, "a.com" to 443, "b.com" to 443, "c.com" to 8443),
            targets
        )
        assertTrue(invalid.isEmpty())
    }

    @Test
    fun base64DecodeStrict() {
        assertNull(SilcoToolLogic.base64Decode("===="))
        assertNull(SilcoToolLogic.base64Decode("aGVsbG8==="))
        assertNull(SilcoToolLogic.base64Decode("YQ="))
        // Mixed standard + URL-safe alphabets.
        assertNull(SilcoToolLogic.base64Decode("PDw_Pz8+"))
        // Valid Base64, but the bytes are not UTF-8 text.
        assertNull(SilcoToolLogic.base64Decode("//79"))
        assertEquals("ab", SilcoToolLogic.base64Decode("YWI="))
        assertEquals("a", SilcoToolLogic.base64Decode("YQ=="))
    }

    @Test
    fun extractConfigsMoreSchemesAndLabelledBlob() {
        val found = SilcoToolLogic.extractConfigs(
            "tuic://uuid@h.example:443#T socks4://1.2.3.4:1080 _vless://uuid@h.example:443#V"
        )
        assertEquals(3, found.size)
        val blob = SilcoToolLogic.base64Encode("vless://uuid@h.example:443#One").first
        assertEquals(1, SilcoToolLogic.extractConfigs("subscription: $blob").size)
    }

    @Test
    fun modifyConfigHostRejectsMultiPortReplacement() {
        val config = "vless://uuid@old.example:443#R"
        assertNull(SilcoToolLogic.modifyConfigHost(config, "1.2.3.4:80,443"))
        assertNull(SilcoToolLogic.modifyConfigHost(config, "1.2.3.4:"))
    }

    @Test
    fun contentDispositionFileName() {
        assertEquals(
            "report final.pdf",
            SilcoToolLogic.contentDispositionFileName(
                "attachment; filename*=UTF-8''report%20final.pdf"
            )
        )
        assertEquals(
            "a+b.zip",
            SilcoToolLogic.contentDispositionFileName(
                "attachment; filename*=UTF-8''a+b.zip"
            )
        )
        assertEquals(
            "plain.txt",
            SilcoToolLogic.contentDispositionFileName("attachment; filename=\"plain.txt\"")
        )
        assertNull(SilcoToolLogic.contentDispositionFileName("attachment"))
        assertNull(SilcoToolLogic.contentDispositionFileName(null))
    }
}
