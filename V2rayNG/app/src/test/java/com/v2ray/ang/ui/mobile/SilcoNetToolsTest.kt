package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SilcoNetToolsTest {
    @Test fun cleanVerdict() {
        assertEquals(SilcoNetToolsLogic.CleanVerdict.CLEAN,
            SilcoNetToolsLogic.cleanVerdict(false, false, false, false))
        assertEquals(SilcoNetToolsLogic.CleanVerdict.HOSTING,
            SilcoNetToolsLogic.cleanVerdict(false, false, false, true))
        assertEquals(SilcoNetToolsLogic.CleanVerdict.FLAGGED,
            SilcoNetToolsLogic.cleanVerdict(false, true, false, true))
    }

    @Test fun dnsQueryAndParse() {
        val q = SilcoNetToolsLogic.buildDnsQuery("google.com", 0x1234)!!
        assertTrue(q.size > 12)
        assertNull(SilcoNetToolsLogic.buildDnsQuery("bad_domain!", 1))
        // Response: header qd=1 an=1, question echoed, answer pointer A 1.2.3.4
        val resp = q.copyOf().toMutableList()
        resp[2] = 0x81.toByte(); resp[3] = 0x80.toByte(); resp[7] = 1
        resp += listOf(0xC0.toByte(), 0x0C, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 1, 2, 3, 4)
        assertEquals(listOf("1.2.3.4"),
            SilcoNetToolsLogic.parseDnsAnswers(resp.toByteArray(), resp.size))
        assertTrue(SilcoNetToolsLogic.parseDnsAnswers(byteArrayOf(1, 2), 2).isEmpty())
    }

    @Test fun echParse() {
        val ech = "AEX+DQBBYgAgACBOZGVtbw=="
        assertEquals(ech, SilcoNetToolsLogic.echFromDohText("""{"data":"1 . alpn=h2 ech=$ech"}"""))
        assertNull(SilcoNetToolsLogic.echFromDohText("""{"data":"1 . alpn=h2"}"""))
    }

    @Test fun normalizeDomainAndAnswerId() {
        assertEquals("example.com",
            SilcoNetToolsLogic.normalizeDomain("https://Example.com:8443/path"))
        assertEquals("example.com",
            SilcoNetToolsLogic.normalizeDomain("example.com."))
        assertNull(SilcoNetToolsLogic.normalizeDomain("not a domain"))
        assertNull(SilcoNetToolsLogic.buildDnsQuery("-bad.com", 1))
        val q = SilcoNetToolsLogic.buildDnsQuery("google.com", 0x1234)!!
        val resp = q.copyOf().toMutableList()
        resp[2] = 0x81.toByte(); resp[3] = 0x80.toByte(); resp[7] = 1
        resp += listOf(0xC0.toByte(), 0x0C, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 1, 2, 3, 4)
        // A reply to a different query id is not this answer.
        assertTrue(SilcoNetToolsLogic.parseDnsAnswers(
            resp.toByteArray(), resp.size, expectedId = 0x9999).isEmpty())
        assertEquals(listOf("1.2.3.4"), SilcoNetToolsLogic.parseDnsAnswers(
            resp.toByteArray(), resp.size, expectedId = 0x1234))
    }
}
