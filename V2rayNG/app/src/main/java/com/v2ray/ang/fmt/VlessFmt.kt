package com.v2ray.ang.fmt

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.idnHost
import com.v2ray.ang.util.Utils
import java.net.URI

object VlessFmt : FmtBase() {

    /**
     * Parses a Vless URI string into a ProfileItem object.
     *
     * @param str the Vless URI string to parse
     * @return the parsed ProfileItem object, or null if parsing fails
     */
    fun parse(str: String): ProfileItem? {
        val config = ProfileItem.create(EConfigType.VLESS)

        val uri = URI(Utils.fixIllegalUrl(str))
        if (uri.rawQuery.isNullOrEmpty()) return null
        val queryParam = getQueryParam(uri)

        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty()).let { it.ifEmpty { "none" } }
        config.server = uri.idnHost
        config.serverPort = uri.port.toString()
        config.password = uri.userInfo
        config.method = normalizeEncryption(queryParam["encryption"])

        getItemFormQuery(config, queryParam)

        return config
    }

    /**
     * Converts a ProfileItem object to a URI string.
     *
     * @param config the ProfileItem object to convert
     * @return the converted URI string
     */
    fun toUri(config: ProfileItem): String {
        val dicQuery = getQueryDic(config)
        dicQuery["encryption"] = normalizeEncryption(config.method)

        return toUri(config, config.password, dicQuery)
    }

    /**
     * VLESS encryption as Xray-core accepts it. Plain VLESS (the common
     * no-TLS ws:80 Emergency shape) is "none"; subscriptions and manual
     * edits also produce "", "auto" and padded/cased variants, which the
     * core rejects at config load. A real post-quantum encryption string
     * is passed through untouched apart from trimming.
     */
    fun normalizeEncryption(raw: String?): String {
        val value = raw?.trim().orEmpty()
        return if (value.isEmpty() || value.equals("none", true) || value.equals("auto", true)) {
            "none"
        } else {
            value
        }
    }

}