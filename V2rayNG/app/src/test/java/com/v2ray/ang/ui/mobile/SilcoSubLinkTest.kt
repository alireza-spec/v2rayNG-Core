package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoSubLinkTest {

    private val vless =
        "vless://11111111-2222-3333-4444-555555555555@example.com:443" +
            "?security=tls&type=ws&path=%2Fws#Germany"
    private val trojan = "trojan://secret@example.org:443?sni=example.org#Trojan"
    private val ss = "ss://YWVzLTI1Ni1nY206cGFzcw@example.net:8388#SS"

    @Test
    fun roundtripManyTimes() {
        repeat(50) { round ->
            val configs = (1..(round % 12 + 1)).joinToString("\n") { i ->
                "vless://11111111-2222-3333-4444-55555555555$i@host$i.example.com:443" +
                    "?security=tls&type=ws#Node-$round-$i"
            }
            val link = SilcoSubLink.encode("ساب تست $round", configs)
            assertNotNull(link)
            assertTrue(link!!.startsWith("silcong://s/"))
            val decoded = SilcoSubLink.decode(link)
            assertNotNull(decoded)
            assertEquals("ساب تست $round", decoded!!.name)
            assertEquals(configs.lines(), decoded.configs)
            // Re-encoding the decoded form roundtrips again.
            val again = SilcoSubLink.encode(
                decoded.name, decoded.configs.joinToString("\n")
            )
            assertEquals(decoded, SilcoSubLink.decode(again!!))
        }
    }

    @Test
    fun mixedSchemesAndDedupe() {
        val link = SilcoSubLink.encode(
            "Mixed", "$vless\n$trojan\n$ss\n$vless\nnot a config"
        )!!
        val decoded = SilcoSubLink.decode(link)!!
        assertEquals(listOf(vless, trojan, ss), decoded.configs)
    }

    @Test
    fun compressedShorterThanPlainBase64() {
        val configs = (1..30).joinToString("\n") { vless.replace("Germany", "DE-$it") }
        val link = SilcoSubLink.encode("Many", configs)!!
        assertTrue(link.length < configs.length)
    }

    @Test
    fun rejectsInvalid() {
        assertNull(SilcoSubLink.encode("X", ""))
        assertNull(SilcoSubLink.encode("X", "hello"))
        assertNull(SilcoSubLink.decode(""))
        assertNull(SilcoSubLink.decode("https://example.com/sub"))
        assertNull(SilcoSubLink.decode("silcong://s/!!!"))
        assertNull(SilcoSubLink.decode("silcong://s/aGVsbG8"))
        val link = SilcoSubLink.encode("X", vless)!!
        assertNull(SilcoSubLink.decode(link.dropLast(6) + "AAAAAA"))
    }

    @Test
    fun defaultName() {
        val decoded = SilcoSubLink.decode(SilcoSubLink.encode("", vless)!!)!!
        assertEquals("SilcoNG", decoded.name)
        assertEquals(listOf(vless), decoded.configs)
        assertTrue(SilcoSubLink.isDefaultName(decoded.name))
        assertTrue(SilcoSubLink.isDefaultName(""))
        assertTrue(SilcoSubLink.isDefaultName("  "))
    }

    @Test
    fun defaultNumberingClimbsEachImport() {
        // First default import ever: SilcoNG ¹.
        var (name, used) = SilcoSubLink.resolveImportName("SilcoNG", emptyList(), 0)
        assertEquals("SilcoNG ¹", name)
        assertEquals(1, used)
        // Second, with the first still present: SilcoNG ².
        val existing = mutableListOf(name)
        val second = SilcoSubLink.resolveImportName("", existing, used!!)
        assertEquals("SilcoNG ²", second.first)
        assertEquals(2, second.second)
        existing.add(second.first)
        // Third climbs again, and keeps climbing past 9.
        assertEquals(
            "SilcoNG ³",
            SilcoSubLink.resolveImportName("SilcoNG", existing, 2).first
        )
        assertEquals("SilcoNG ¹⁰", SilcoSubLink.defaultName(10))
        assertEquals("SilcoNG ¹⁰⁰", SilcoSubLink.defaultName(100))
    }

    @Test
    fun defaultNumberNeverReusedAfterDelete() {
        // Highest sub deleted, counter survives: no reuse of ².
        assertEquals(
            3, SilcoSubLink.nextDefaultNumber(listOf("SilcoNG ¹"), lastUsed = 2)
        )
        // Counter lost (reset) but subs live: scan prevents collision.
        assertEquals(
            3,
            SilcoSubLink.nextDefaultNumber(
                listOf("SilcoNG ¹", "SilcoNG ²", "My Sub"), lastUsed = 0
            )
        )
        // A hand-renamed plain-digit default counts too.
        assertEquals(4, SilcoSubLink.nextDefaultNumber(listOf("SilcoNG 3"), 0))
        // Unrelated names never move the number.
        assertEquals(
            1,
            SilcoSubLink.nextDefaultNumber(
                listOf("Silco Emergency", "SilcoNG", "Default"), 0
            )
        )
    }

    @Test
    fun customNameUsedExactlyAndConsumesNoNumber() {
        val decoded = SilcoSubLink.decode(
            SilcoSubLink.encode("  ساب شخصی من  ", vless)!!
        )!!
        assertEquals("ساب شخصی من", decoded.name)
        val (name, used) = SilcoSubLink.resolveImportName(
            decoded.name, listOf("SilcoNG ¹", "SilcoNG ²"), lastUsed = 2
        )
        assertEquals("ساب شخصی من", name)
        assertNull(used)
        // The next default import still gets ³, undisturbed.
        assertEquals(
            "SilcoNG ³",
            SilcoSubLink.resolveImportName("", listOf("ساب شخصی من"), 2).first
        )
    }
}
