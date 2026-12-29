package com.v2ray.ang.receiver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SilcoWidgetLogicTest {
    @Test fun locationStripsTlsAndFlag() {
        val (code, loc) = SilcoWidgetLogic.location("Germany TLS ⚡ 🇩🇪")
        assertEquals("DE", code); assertEquals("Germany", loc)
    }
    @Test fun locationPlain() {
        val (code, loc) = SilcoWidgetLogic.location("Netherlands VLESS reality")
        assertNull(code); assertEquals("Netherlands", loc)
    }
    @Test fun states() {
        assertEquals(SilcoWidgetState.CONNECTING, SilcoWidgetLogic.state(true, true))
        assertEquals(SilcoWidgetState.ON, SilcoWidgetLogic.state(true, false))
        assertEquals(SilcoWidgetState.CONNECTING, SilcoWidgetLogic.state(false, true))
        assertEquals(SilcoWidgetState.OFF, SilcoWidgetLogic.state(false, false))
    }
}
