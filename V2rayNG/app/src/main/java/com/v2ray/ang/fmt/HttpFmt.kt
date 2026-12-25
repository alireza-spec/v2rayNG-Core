package com.v2ray.ang.fmt

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.idnHost
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.util.Utils
import java.net.URI

/** HTTP proxy share links: http://user:pass@host:port#name */
object HttpFmt : FmtBase() {
    fun parse(str: String): ProfileItem? {
        val uri = URI(Utils.fixIllegalUrl(str.trim()))
        if (uri.idnHost.isEmpty() || uri.port <= 0) return null
        // A bare http(s) URL is a subscription link, not a proxy config:
        // require credentials or a named fragment.
        if (uri.userInfo.isNullOrEmpty() && uri.fragment.isNullOrEmpty()) return null
        val config = ProfileItem.create(EConfigType.HTTP)
        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty())
            .ifEmpty { "none" }
        config.server = uri.idnHost
        config.serverPort = uri.port.toString()
        if (!uri.userInfo.isNullOrEmpty()) {
            val parts = uri.userInfo.split(":", limit = 2)
            config.username = Utils.decodeURIComponent(parts.first())
            config.password = if (parts.size == 2) {
                Utils.decodeURIComponent(parts.last())
            } else null
        }
        return config
    }

    fun toUri(config: ProfileItem): String {
        val auth = if (config.username.isNotNullEmpty()) {
            Utils.encodeURIComponent(config.username.orEmpty()) + ":" +
                Utils.encodeURIComponent(config.password.orEmpty()) + "@"
        } else ""
        val host = com.v2ray.ang.util.Utils.getIpv6Address(
            com.v2ray.ang.util.HttpUtil.toIdnDomain(config.server.orEmpty())
        )
        return "$auth$host:${config.serverPort}#" +
            Utils.encodeURIComponent(config.remarks)
    }
}
