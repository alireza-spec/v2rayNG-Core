package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.extension.idnHost
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.util.Utils
import java.net.URI

object MasqueFmt : FmtBase() {

    /**
     * Normalize an ALPN value to the single token the core takes:
     * lists ("h2,h3"), case ("H3") and padding are accepted, h3
     * wins when offered; anything else is unsupported (null).
     */
    internal fun normalizeAlpn(alpn: String?): String? {
        val tokens = alpn.orEmpty().split(',')
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        return when {
            tokens.isEmpty() -> "h3"
            "h3" in tokens -> "h3"
            "h2" in tokens -> "h2"
            else -> null
        }
    }

    fun parse(str: String): ProfileItem? {
        val config = ProfileItem.create(EConfigType.MASQUE)

        // A malformed link is a rejected import, never a crash for
        // whichever caller handed it to us.
        val uri = runCatching { URI(Utils.fixIllegalUrl(str.trim())) }
            .getOrNull() ?: return null
        // A bare masque://key@host link (no query) is valid: every
        // query field has a default below.
        val queryParam = if (uri.rawQuery.isNullOrEmpty()) emptyMap()
        else getQueryParam(uri)

        getItemFormQuery(config, queryParam)

        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty()).let { it.ifEmpty { "none" } }
        config.server = uri.idnHost
        if (config.server.isNullOrBlank()) return null
        val port = if (uri.port == -1) AppConfig.DEFAULT_PORT else uri.port
        if (port !in 1..65535) return null
        config.serverPort = port.toString()
        config.secretKey = uri.userInfo?.trim().orEmpty()
        // A keyless MASQUE link can never connect; reject it at
        // import instead of storing a dead config.
        if (config.secretKey.isNullOrBlank()) return null
        // publickey is canonical; pbk (already read into publicKey
        // by getItemFormQuery) is the fallback, never overwritten
        // with blank.
        config.publicKey = (queryParam["publickey"] ?: queryParam["publicKey"])
            ?.trim()?.nullIfBlank()
            ?: config.publicKey?.trim().orEmpty()
        config.security = AppConfig.TLS
        config.network = NetworkType.MASQUE.type
        config.insecure = false
        config.alpn = normalizeAlpn(config.alpn) ?: return null
        config.localAddress = queryParam["address"] ?: ""
        config.remoteDNS = queryParam["dns"] ?: ""
        config.headers = queryParam["headers"]?.nullIfBlank()

        return config
    }

    fun toUri(config: ProfileItem): String {
        val dicQuery = getQueryDic(
            config.copy(
                security = AppConfig.TLS,
                network = NetworkType.MASQUE.type,
                insecure = false,
                alpn = normalizeAlpn(config.alpn) ?: "h3"
            )
        )
        // already have publickey in query
        dicQuery.remove("pbk")
        config.host?.nullIfBlank()?.let { dicQuery["host"] = it }
        config.path?.nullIfBlank()?.let { dicQuery["path"] = it }
        config.publicKey?.nullIfBlank()?.let { dicQuery["publickey"] = it }
        dicQuery["address"] = config.localAddress.orEmpty()
        dicQuery["dns"] = config.remoteDNS.orEmpty()
        config.headers?.nullIfBlank()?.let { dicQuery["headers"] = it }
        return toUri(config, config.secretKey, dicQuery)
    }
}
