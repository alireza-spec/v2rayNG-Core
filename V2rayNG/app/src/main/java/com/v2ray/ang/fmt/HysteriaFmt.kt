package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.idnHost
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.util.Utils
import java.net.URI

/**
 * Hysteria1 share links:
 * hysteria://host:port?protocol=udp&auth=..&peer=sni&insecure=1&alpn=..&upmbps=..&downmbps=..#name
 * (auth may also ride in the userinfo part).
 */
object HysteriaFmt : FmtBase() {
    fun parse(str: String): ProfileItem? {
        val uri = URI(Utils.fixIllegalUrl(str.trim()))
        if (uri.idnHost.isEmpty()) return null
        val config = ProfileItem.create(EConfigType.HYSTERIA)
        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty())
            .ifEmpty { "none" }
        config.server = uri.idnHost
        config.serverPort = (if (uri.port == -1) AppConfig.DEFAULT_PORT else uri.port).toString()
        config.security = AppConfig.TLS
        if (!uri.userInfo.isNullOrEmpty()) {
            config.password = Utils.decodeURIComponent(uri.userInfo)
        }
        if (!uri.rawQuery.isNullOrEmpty()) {
            val q = getQueryParam(uri)
            q["auth"]?.nullIfBlank()?.let { config.password = it }
            config.sni = q["peer"] ?: q["sni"]
            config.alpn = q["alpn"]
            config.insecure = q["insecure"] == "1" || q["allowInsecure"] == "1"
            config.bandwidthUp = q["upmbps"]
            config.bandwidthDown = q["downmbps"]
            config.obfs = q["obfs"]?.takeIf { !it.equals("none", ignoreCase = true) }
            config.obfsPassword = q["obfsParam"] ?: q["obfs-password"]
            config.portHopping = q["mport"]
        }
        return config
    }

    fun toUri(config: ProfileItem): String {
        val dicQuery = HashMap<String, String>()
        dicQuery["protocol"] = "udp"
        config.password?.nullIfBlank()?.let { dicQuery["auth"] = it }
        config.sni?.nullIfBlank()?.let { dicQuery["peer"] = it }
        config.alpn?.nullIfBlank()?.let { dicQuery["alpn"] = it }
        dicQuery["insecure"] = if (config.insecure == true) "1" else "0"
        config.bandwidthUp?.nullIfBlank()?.let { dicQuery["upmbps"] = it }
        config.bandwidthDown?.nullIfBlank()?.let { dicQuery["downmbps"] = it }
        if (config.obfsPassword.isNotNullEmpty() &&
            !config.obfs.equals("none", ignoreCase = true)
        ) {
            dicQuery["obfs"] = config.obfs ?: "xplus"
            dicQuery["obfsParam"] = config.obfsPassword.orEmpty()
        }
        config.portHopping?.nullIfBlank()?.let { dicQuery["mport"] = it }
        return toUri(config, "", dicQuery)
    }
}
