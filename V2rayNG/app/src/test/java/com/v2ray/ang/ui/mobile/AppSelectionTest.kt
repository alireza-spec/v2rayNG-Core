package com.v2ray.ang.ui.mobile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AppSelectionTest {
    @Test
    fun clipboardExportImportRoundTrip() {
        val text = AppSelection.exportProxyList(
            bypassApps = true,
            packages = listOf("org.telegram.messenger", "com.example.app", "com.example.app")
        )
        assertEquals("true\ncom.example.app\norg.telegram.messenger", text)
        val parsed = AppSelection.parseProxyList(text)
        assertEquals(true, parsed.bypassApps)
        assertEquals(setOf("com.example.app", "org.telegram.messenger"), parsed.packages)
    }

    @Test
    fun plainPackageListHasNoBypassFlag() {
        val parsed = AppSelection.parseProxyList("com.example.app\n\nnot a package\n")
        assertNull(parsed.bypassApps)
        assertEquals(setOf("com.example.app"), parsed.packages)
    }
}
