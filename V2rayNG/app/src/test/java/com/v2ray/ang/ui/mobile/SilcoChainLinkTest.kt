package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoChainLinkTest {

    private val payload =
        """{"v":1,"profiles":[{"configType":"WIREGUARD","remarks":"WG"},""" +
            """{"configType":"VLESS","remarks":"Germany TLS"}]}"""

    @Test
    fun roundtrip() {
        repeat(20) { round ->
            val json = payload.replace("WG", "WG-$round-زنجیره")
            val link = SilcoChainLink.encode(json)
            assertNotNull(link)
            assertTrue(link!!.startsWith("silcong://c/"))
            assertTrue(SilcoChainLink.isChainLink(link))
            assertEquals(json, SilcoChainLink.decode(link))
            // Case-insensitive prefix, surrounding whitespace tolerated.
            assertEquals(
                json,
                SilcoChainLink.decode("  " + link.replaceFirst("silcong", "SilcoNG") + " ")
            )
        }
    }

    @Test
    fun rejectsInvalid() {
        assertNull(SilcoChainLink.encode(""))
        assertNull(SilcoChainLink.encode("   "))
        assertNull(SilcoChainLink.decode(""))
        assertNull(SilcoChainLink.decode("silcong://s/abc"))
        assertNull(SilcoChainLink.decode("https://example.com/c/abc"))
        assertFalse(SilcoChainLink.isChainLink("silcong://s/abc"))
        assertFalse(SilcoChainLink.isChainLink(null))
        val link = SilcoChainLink.encode(payload)!!
        // Truncated and tampered links fail the checksum.
        assertNull(SilcoChainLink.decode(link.dropLast(4)))
        val mid = link.length / 2
        val tampered = link.substring(0, mid) +
            (if (link[mid] == 'A') 'B' else 'A') + link.substring(mid + 1)
        assertNull(SilcoChainLink.decode(tampered))
    }
}
