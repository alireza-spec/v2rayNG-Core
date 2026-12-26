package com.v2ray.ang.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class QRCodeDecoderTest {

    @Test
    fun encodeDecodeRoundTrip() {
        val text = "سلام SilcoNG https://example.com/path?a=1"
        val pixels = QRCodeDecoder.encodePixels(text, 512)
        assertNotNull(pixels)
        assertEquals(text, QRCodeDecoder.decodePixels(pixels!!, 512, 512))
    }

    @Test
    fun decodeBlankImageReturnsNull() {
        val blank = IntArray(128 * 128) { 0xffffffff.toInt() }
        assertNull(QRCodeDecoder.decodePixels(blank, 128, 128))
    }
}
