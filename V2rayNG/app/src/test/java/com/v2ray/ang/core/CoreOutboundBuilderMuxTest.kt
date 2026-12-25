package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CoreOutboundBuilderMuxTest {

    private fun profile(configType: EConfigType = EConfigType.VMESS) =
        ProfileItem.create(configType).apply {
            remarks = "mux"
            server = "1.2.3.4"
            serverPort = "443"
            password = "uuid"
            method = if (configType == EConfigType.VMESS) "auto" else "none"
        }

    private fun mux(profile: ProfileItem): JsonObject? {
        val outbound = requireNotNull(CoreOutboundBuilder.convert(profile))
        return JsonUtil.parseString(JsonUtil.toJson(outbound))
            ?.getAsJsonObject("settings")
            ?.getAsJsonObject("multiplex")
    }

    @Test
    fun enabledMuxUsesRenamedPoolFields() {
        val mux = requireNotNull(mux(profile().apply { muxEnabled = true }))

        assertEquals(8, mux["maxInnerConns"].asInt)
        assertEquals(8, mux["xudpMaxInnerConns"].asInt)
        assertFalse(mux.has("concurrency"))
        assertFalse(mux.has("xudpConcurrency"))
        assertFalse(mux.has("xudpProxyUDP443"))
    }

    @Test
    fun profilePoolSizesAndReuseLimitsAreWritten() {
        val mux = requireNotNull(
            mux(
                profile().apply {
                    muxEnabled = true
                    muxMaxInnerConns = 16
                    muxXudpMaxInnerConns = 0
                    muxXudpProxyUDP443 = "allow"
                    muxMaxReuseTimes = 64
                    muxXudpMaxReuseTimes = 0
                }
            )
        )

        assertEquals(16, mux["maxInnerConns"].asInt)
        assertEquals(0, mux["xudpMaxInnerConns"].asInt)
        assertEquals("allow", mux["xudpProxyUDP443"].asString)
        assertEquals(64, mux["maxReuseTimes"].asInt)
        assertEquals(0, mux["xudpMaxReuseTimes"].asInt)
    }

    @Test
    fun vlessVisionFlowOnlyConfiguresXudpPool() {
        val mux = requireNotNull(
            mux(
                profile(EConfigType.VLESS).apply {
                    muxEnabled = true
                    // Vision flow is TCP + REALITY only; pin both so flow
                    // normalization keeps it and mux is XUDP-only.
                    network = NetworkType.TCP.type
                    security = "reality"
                    flow = "xtls-rprx-vision"
                    // Skip fragment settings (MMKV) in unit tests.
                    finalMask = "{}"
                    muxMaxReuseTimes = 64
                }
            )
        )

        assertFalse(mux.has("maxInnerConns"))
        assertFalse(mux.has("maxReuseTimes"))
        assertEquals(8, mux["xudpMaxInnerConns"].asInt)
    }

    @Test
    fun plainVlessWs80HealsEncryptionFlowAndSecurity() {
        // Stored Emergency shape: ws:80, no TLS, junk encryption/flow/
        // security spellings that used to fail Xray config load.
        for (method in listOf("", "auto", "NONE", null)) {
            val outbound = requireNotNull(
                CoreOutboundBuilder.convert(
                    profile(EConfigType.VLESS).apply {
                        serverPort = "80"
                        this.method = method
                        network = "WS"
                        security = "None"
                        flow = "xtls-rprx-vision"
                        host = "ws.example.com"
                        path = "/ws"
                    }
                )
            )
            assertEquals("none", outbound.settings?.encryption)
            assertNull(outbound.settings?.flow)
            assertEquals("ws", outbound.streamSettings?.network)
            assertNull(outbound.streamSettings?.security)
            assertNull(outbound.streamSettings?.tlsSettings)
        }
    }

    @Test
    fun visionFlowKeptOnlyForTcpTlsOrReality() {
        val reality = profile(EConfigType.VLESS).apply {
            security = "reality"
            flow = "xtls-rprx-vision"
        }
        assertEquals("xtls-rprx-vision", CoreOutboundBuilder.vlessFlow(reality))
        val wsTls = profile(EConfigType.VLESS).apply {
            network = "ws"
            security = "tls"
            flow = "xtls-rprx-vision"
        }
        assertNull(CoreOutboundBuilder.vlessFlow(wsTls))
    }

    @Test
    fun malformedProfileFailsGracefully() {
        val bad = profile(EConfigType.VLESS).apply { serverPort = "not-a-port" }
        assertNull(CoreOutboundBuilder.convert(bad))
    }

    @Test
    fun disabledMuxAndXhttpOmitMultiplex() {
        assertNull(mux(profile()))

        val xhttp = profile().apply {
            muxEnabled = true
            network = NetworkType.XHTTP.type
        }
        assertNull(mux(xhttp))
    }

    @Test
    fun xdriveAlwaysEnablesMuxAndDropsInvalidUdp443Policy() {
        val mux = requireNotNull(
            mux(
                profile(EConfigType.VLESS).apply {
                    network = NetworkType.XDRIVE.type
                    xdriveService = "google-drive"
                    muxEnabled = false
                    muxMaxInnerConns = 0
                    muxXudpProxyUDP443 = "skip"
                    muxMaxReuseTimes = 32
                }
            )
        )

        assertEquals(8, mux["maxInnerConns"].asInt)
        assertFalse(mux.has("xudpProxyUDP443"))
        assertEquals(32, mux["maxReuseTimes"].asInt)
    }
}
