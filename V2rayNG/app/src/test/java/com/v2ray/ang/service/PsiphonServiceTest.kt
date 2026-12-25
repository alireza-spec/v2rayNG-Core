package com.v2ray.ang.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PsiphonServiceTest {

    private fun candidate(
        id: Long,
        isVpn: Boolean = false,
        hasInternet: Boolean = true,
        validated: Boolean = true,
        rank: Int = 1
    ) = PsiphonService.Companion.UnderlyingCandidate(id, isVpn, hasInternet, validated, rank)

    @Test
    fun neverBindsToVpnOrNoInternet() {
        assertNull(
            PsiphonService.Companion.chooseUnderlyingNetwork(
                listOf(candidate(1, isVpn = true, rank = 0))
            )
        )
        assertNull(
            PsiphonService.Companion.chooseUnderlyingNetwork(
                listOf(candidate(1, hasInternet = false, rank = 0))
            )
        )
        // VPN coming up must not steal the bind from the real network.
        val chosen = PsiphonService.Companion.chooseUnderlyingNetwork(
            listOf(
                candidate(1, isVpn = true, rank = 0),
                candidate(2, rank = 2)
            )
        )
        assertEquals(2L, chosen?.id)
    }

    @Test
    fun validatedThenFastestTransportWins() {
        val chosen = PsiphonService.Companion.chooseUnderlyingNetwork(
            listOf(
                candidate(1, validated = false, rank = 0),
                candidate(2, validated = true, rank = 2),
                candidate(3, validated = true, rank = 1)
            )
        )
        assertEquals(3L, chosen?.id)
    }
}
