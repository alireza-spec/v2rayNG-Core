package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class EmergencyCryptoTest {

    // Cross-platform vector produced by the desktop/publisher
    // implementation (silcong-desktop emergency-crypto.js): both
    // clients must read exactly one envelope format.
    private val vector = """
        SILCO-EMG-ENC v1
        AQieAqbFHkeFUy1KjWY3f1cicbP+jiyopyhYO6QU7CvZK/9Gmuu6ioIQPxJU7A6JsHmlA4JQ8Xwl
        lHKTVqtar9+48puXh0fAv3eC+3etAuUfAphvSEl/Hlr6HhqSWHGcUB2ZuxJXtg==
    """.trimIndent()

    @Test
    fun crossPlatformVectorDecrypts() {
        assertEquals(
            "https://example.invalid/fresh-sub-43\n" +
                "https://example.invalid/fresh-sub-44\n",
            EmergencyCrypto.decrypt("sources", vector)
        )
    }

    @Test
    fun plaintextLegacyBodyRejected() {
        // No plaintext fallback: a legacy sources.txt body (or a
        // stale CDN copy of one) must never be accepted.
        assertNull(
            EmergencyCrypto.decrypt(
                "sources", "https://example.invalid/sub\n"
            )
        )
        assertNull(EmergencyCrypto.decrypt("sources", ""))
        assertNull(EmergencyCrypto.decrypt("sources", null))
    }

    @Test
    fun wrongLogicalNameRejected() {
        // AAD/info bind ciphertext to its file: swapping
        // sources.enc into the registry slot fails.
        assertNull(EmergencyCrypto.decrypt("sub", vector))
        assertNull(EmergencyCrypto.decrypt("registry", vector))
    }

    @Test
    fun tamperedCiphertextRejected() {
        val lines = vector.lines().toMutableList()
        val body = lines[1].toCharArray()
        body[10] = if (body[10] == 'A') 'B' else 'A'
        lines[1] = String(body)
        assertNull(
            EmergencyCrypto.decrypt("sources", lines.joinToString("\n"))
        )
    }
}
