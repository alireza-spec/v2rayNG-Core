package com.v2ray.ang.ui.compose

import com.v2ray.ang.ui.mobile.compose.extractFlag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ExtractFlagTest {

    @Test
    fun `extracts leading flag and cleans remarks`() {
        val (code, cleaned) = extractFlag("\uD83C\uDDE9\uD83C\uDDEA  Frankfurt  01")
        assertEquals("DE", code)
        assertEquals("Frankfurt 01", cleaned)
    }

    @Test
    fun `extracts iran flag anywhere in remarks`() {
        val (code, cleaned) = extractFlag("Tehran \uD83C\uDDEE\uD83C\uDDF7 node")
        assertEquals("IR", code)
        assertEquals("Tehran node", cleaned)
    }

    @Test
    fun `no flag returns text unchanged`() {
        val (code, cleaned) = extractFlag("plain server name")
        assertNull(code)
        assertEquals("plain server name", cleaned)
    }

    @Test
    fun `lone regional indicator is not a flag`() {
        val text = "half \uD83C\uDDE9 flag"
        val (code, cleaned) = extractFlag(text)
        assertNull(code)
        assertEquals(text, cleaned)
    }

    @Test
    fun `short and empty text are safe`() {
        assertEquals(null to "", extractFlag(""))
        assertEquals(null to "ab", extractFlag("ab"))
    }
}
