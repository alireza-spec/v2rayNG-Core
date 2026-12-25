package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.SubscriptionUsageInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class SubscriptionInfoParserTest {
    private val decode: (String) -> String = { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }

    private fun parse(
        userInfo: String? = null,
        title: String? = null,
        support: String? = null,
        web: String? = null,
    ) = SubscriptionInfoParser.parse(userInfo, title, support, web, decode)

    @Test
    fun noHeadersGivesNull() {
        assertNull(parse())
        assertNull(parse(userInfo = "  ", title = "", support = "ftp://x", web = "javascript:alert(1)"))
    }

    @Test
    fun parsesStandardUserInfo() {
        val info = parse(userInfo = "upload=100; download=200; total=1000; expire=1893456000")!!
        assertEquals(100, info.upload)
        assertEquals(200, info.download)
        assertEquals(300, info.used)
        assertEquals(1000, info.total)
        assertEquals(1893456000, info.expire)
    }

    @Test
    fun toleratesCaseSpacesFloatsAndUnknownKeys() {
        val info = parse(userInfo = "Upload=1.5e3;DOWNLOAD = 10 ;foo=bar;total=-5;expire=")!!
        assertEquals(1500, info.upload)
        assertEquals(10, info.download)
        assertEquals(0, info.total)
        assertEquals(0, info.expire)
    }

    @Test
    fun expireInMillisecondsIsNormalizedToSeconds() {
        assertEquals(1893456000, parse(userInfo = "expire=1893456000000")!!.expire)
    }

    @Test
    fun garbageUserInfoWithoutOtherHeadersGivesNull() {
        assertNull(parse(userInfo = "hello world"))
    }

    @Test
    fun decodesBase64PlainAndPercentEncodedTitles() {
        val b64 = Base64.getEncoder().encodeToString("اشتراک من".toByteArray())
        assertEquals("اشتراک من", parse(title = "base64:$b64")!!.title)
        assertEquals("My Plan", parse(title = "My Plan")!!.title)
        assertEquals("My Plan", parse(title = "My%20Plan")!!.title)
    }

    @Test
    fun onlyHttpHttpsAndTgLinksAreAccepted() {
        assertEquals("https://t.me/support", parse(support = " https://t.me/support ")!!.supportUrl)
        assertEquals("tg://resolve?domain=x", parse(support = "tg://resolve?domain=x")!!.supportUrl)
        assertNull(SubscriptionInfoParser.sanitizeLink("javascript:alert(1)"))
        assertNull(SubscriptionInfoParser.sanitizeLink("intent://x#Intent;end"))
        assertNull(SubscriptionInfoParser.sanitizeLink("file:///etc/passwd"))
        assertNull(SubscriptionInfoParser.sanitizeLink("https://"))
        assertNull(SubscriptionInfoParser.sanitizeLink(null))
    }

    @Test
    fun detectsTelegramLinks() {
        assertTrue(SubscriptionInfoParser.isTelegramLink("https://t.me/abc"))
        assertTrue(SubscriptionInfoParser.isTelegramLink("tg://resolve?domain=abc"))
        assertFalse(SubscriptionInfoParser.isTelegramLink("https://example.com/t.me"))
        assertFalse(SubscriptionInfoParser.isTelegramLink(null))
    }

    @Test
    fun webPageFallsBackToSubscriptionUrl() {
        val base = SubscriptionUsageInfo(total = 1)
        assertEquals("https://p.example/sub/abc", SubscriptionInfoParser.withWebPageFallback(base, "https://p.example/sub/abc").webPageUrl)
        val own = base.copy(webPageUrl = "https://p.example/info")
        assertEquals("https://p.example/info", SubscriptionInfoParser.withWebPageFallback(own, "https://p.example/sub/abc").webPageUrl)
        assertNull(SubscriptionInfoParser.withWebPageFallback(base, "not a url").webPageUrl)
    }

    @Test
    fun undefinedVolumeAndTimeIsNotDefined() {
        val info = parse(userInfo = "upload=10; download=20")!!
        assertFalse(info.isDefined)
        assertFalse(info.isUnlimited)
    }

    @Test
    fun explicitZeroTotalIsUnlimitedAndDefined() {
        val info = parse(userInfo = "upload=10; download=20; total=0; expire=0")!!
        assertTrue(info.isDefined)
        assertTrue(info.isUnlimited)
        assertTrue(info.hasTime)
        assertNull(info.remaining)
        assertNull(info.usedFraction)
    }

    @Test
    fun percentClampsAndRemainingNeverNegative() {
        val info = SubscriptionUsageInfo(upload = 900, download = 900, total = 1000, totalProvided = true)
        assertEquals(1f, info.usedFraction)
        assertEquals(0L, info.remaining)
        val half = SubscriptionUsageInfo(download = 500, total = 1000, totalProvided = true)
        assertEquals(0.5f, half.usedFraction)
        assertEquals(500L, half.remaining)
    }

    @Test
    fun legacyCacheWithoutProvidedFlagsStillDefined() {
        assertTrue(SubscriptionUsageInfo(total = 1000).isDefined)
        assertTrue(SubscriptionUsageInfo(expire = 1893456000).isDefined)
        assertFalse(SubscriptionUsageInfo(upload = 5).isDefined)
    }

    @Test
    fun expiryOnlyPanelHasNoInventedUsage() {
        val info = parse(userInfo = "expire=1893456000")!!
        assertFalse(info.hasUpload)
        assertFalse(info.hasDownload)
        assertFalse(info.usedKnown)
        assertFalse(info.hasVolume)
        assertNull(info.remaining)
        assertNull(info.usedFraction)
    }

    @Test
    fun explicitZeroUsageIsReal() {
        val info = parse(userInfo = "upload=0; download=0; total=1000; expire=0")!!
        assertTrue(info.hasUpload)
        assertTrue(info.hasDownload)
        assertTrue(info.usedKnown)
        assertEquals(0f, info.usedFraction)
        assertEquals(1000L, info.remaining)
    }

    @Test
    fun oneDirectionOnlyIsNotATotal() {
        val info = parse(userInfo = "download=500; total=1000")!!
        assertTrue(info.hasDownload)
        assertFalse(info.hasUpload)
        assertFalse(info.usedKnown)
        assertNull(info.usedFraction)
        assertNull(info.remaining)
    }

    @Test
    fun lastConnectionRecordedOnlyWithRealGuidAndTime() {
        val sub = SubscriptionItem(remarks = "s", url = "https://x")
        assertEquals(0L, sub.lastConnectedAt)
        sub.recordProvenConnection("", "cfg", 123L)
        assertEquals(0L, sub.lastConnectedAt)
        sub.recordProvenConnection("guid-1", "My Config", 1893456000000L)
        assertEquals(1893456000000L, sub.lastConnectedAt)
        assertEquals("My Config", sub.lastConnectedConfig)
        assertEquals("guid-1", sub.lastConnectedGuid)
    }
}
