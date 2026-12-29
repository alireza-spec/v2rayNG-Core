package com.v2ray.ang.handler

import android.util.Base64
import org.json.JSONObject
import java.net.URLEncoder

/** SilcoNG additive import: Clash YAML proxies and SIP008 JSON to share links. */
object SilcoImportParser {

    fun toShareLinks(input: String?): List<String> {
        val text = input?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        return when {
            text.startsWith("{") -> parseSip008(text)
            text.contains("proxies:") -> parseClash(text)
            else -> emptyList()
        }
    }

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
    private fun b64(v: String) = Base64.encodeToString(v.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE).trimEnd('=')

    private fun parseSip008(text: String): List<String> {
        val servers = runCatching { JSONObject(text).optJSONArray("servers") }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until servers.length()) {
            val o = servers.optJSONObject(i) ?: continue
            val method = o.optString("method"); val password = o.optString("password")
            val server = o.optString("server"); val port = o.optInt("server_port", 0)
            if (method.isBlank() || server.isBlank() || port <= 0) continue
            val name = o.optString("remarks").ifBlank { server }
            out += "ss://${b64("$method:$password")}@$server:$port#${enc(name)}"
        }
        return out
    }

    private fun parseClash(text: String): List<String> {
        val out = mutableListOf<String>()
        var cur = mutableMapOf<String, String>()
        fun flush() {
            if (cur.isEmpty()) return
            val type = cur["type"]?.lowercase().orEmpty()
            val name = cur["name"]?.ifBlank { cur["server"].orEmpty() } ?: cur["server"].orEmpty()
            val server = cur["server"].orEmpty(); val port = cur["port"].orEmpty()
            if (server.isNotBlank() && port.isNotBlank()) {
                when (type) {
                    "ss", "shadowsocks" -> {
                        val cipher = cur["cipher"].orEmpty(); val password = cur["password"].orEmpty()
                        if (cipher.isNotBlank()) { val plugin = cur["plugin"]?.let { "?plugin=${enc(it + (cur["obfs-host"]?.let { h -> ";obfs-host=$h" } ?: ""))}" } ?: ""; out += "ss://${b64("$cipher:$password")}@$server:$port$plugin#${enc(name)}" }
                    }
                    "trojan" -> {
                        val password = cur["password"].orEmpty()
                        val sni = cur["sni"] ?: cur["servername"] ?: server
                        val net = cur["network"] ?: "tcp"
                        val extra = buildString {
                            append("&type=$net")
                            cur["path"]?.let { append("&path=${enc(it)}") }
                            (cur["Host"] ?: cur["host"])?.let { append("&host=${enc(it)}") }
                            cur["skip-cert-verify"]?.let { if (it=="true") append("&allowInsecure=1") }
                        }
                        out += "trojan://${enc(password)}@$server:$port?security=tls&sni=${enc(sni)}$extra#${enc(name)}"
                    }
                    "hysteria2", "hy2" -> {
                        val password = cur["password"].orEmpty()
                        val sni = cur["sni"] ?: server
                        val obfs = cur["obfs"]?.let { "&obfs=${enc(it)}&obfs-password=${enc(cur["obfs-password"].orEmpty())}" } ?: ""
                        val insecure = if (cur["skip-cert-verify"]=="true") "&insecure=1" else ""
                        out += "hysteria2://${enc(password)}@$server:$port?sni=${enc(sni)}$obfs$insecure#${enc(name)}"
                    }
                    "socks5", "socks" -> {
                        val user = cur["username"].orEmpty(); val pass = cur["password"].orEmpty()
                        val auth = if (user.isNotBlank()) "${enc(user)}:${enc(pass)}@" else ""
                        out += "socks://$auth$server:$port#${enc(name)}"
                    }
                    "vless" -> {
                        val uuid = cur["uuid"].orEmpty()
                        val tls = if (cur["tls"] == "true") "tls" else "none"
                        val sni = cur["servername"] ?: cur["sni"] ?: server
                        val flow = cur["flow"]?.let { "&flow=${enc(it)}" } ?: ""
                        val net = cur["network"] ?: "tcp"
                        val reality = cur["public-key"]?.let { "&security=reality&pbk=${enc(it)}&sid=${enc(cur["short-id"].orEmpty())}" } ?: ""
                        val sec = if (reality.isNotEmpty()) "" else "&security=$tls"
                        val extra = buildString {
                            append("&type=$net")
                            cur["path"]?.let { append("&path=${enc(it)}") }
                            (cur["Host"] ?: cur["host"])?.let { append("&host=${enc(it)}") }
                            cur["serviceName"]?.let { append("&serviceName=${enc(it)}") }
                            cur["skip-cert-verify"]?.let { if (it=="true") append("&allowInsecure=1") }
                        }
                        if (uuid.isNotBlank()) out += "vless://$uuid@$server:$port?encryption=none$sec&sni=${enc(sni)}$flow$reality$extra#${enc(name)}"
                    }
                    "vmess" -> {
                        val uuid = cur["uuid"].orEmpty()
                        val tls = if (cur["tls"] == "true") "tls" else ""
                        val json = JSONObject()
                            .put("v", "2").put("ps", name).put("add", server).put("port", port)
                            .put("id", uuid).put("aid", cur["alterId"] ?: "0")
                            .put("scy", cur["cipher"] ?: "auto").put("net", cur["network"] ?: "tcp")
                            .put("tls", tls).put("sni", cur["servername"] ?: cur["sni"] ?: "").put("host", cur["Host"] ?: cur["host"] ?: "").put("path", cur["path"] ?: cur["serviceName"] ?: "").put("type", cur["grpc-mode"] ?: "none")
                        out += "vmess://" + Base64.encodeToString(json.toString().toByteArray(), Base64.NO_WRAP)
                    }
                }
            }
            cur = mutableMapOf()
        }
        var inProxies = false
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.startsWith("proxies:")) { inProxies = true; continue }
            if (inProxies && line.isNotEmpty() && !line.startsWith(" ") && !line.startsWith("-")) break
            if (!inProxies) continue
            val t = line.trim()
            if (t.startsWith("- ")) { flush(); parseKv(t.removePrefix("- "), cur) }
            else if (t.isNotEmpty()) parseKv(t, cur)
        }
        flush()
        return out
    }

    private fun parseKv(text: String, into: MutableMap<String, String>) {
        val idx = text.indexOf(':')
        if (idx <= 0) return
        val key = text.substring(0, idx).trim()
        var value = text.substring(idx + 1).trim()
        if (value.length >= 2 && ((value.first() == '"' && value.last() == '"') || (value.first() == '\'' && value.last() == '\''))) {
            value = value.substring(1, value.length - 1)
        }
        if (key.isNotBlank() && value.isNotBlank() && !value.startsWith("{") && !value.startsWith("[")) {
            into[key] = value
        }
    }
}
