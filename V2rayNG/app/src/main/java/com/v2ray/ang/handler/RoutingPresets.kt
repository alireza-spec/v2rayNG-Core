package com.v2ray.ang.handler

import android.content.Context
import androidx.annotation.StringRes
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.util.JsonUtil

/**
 * Preset routing rule names and the one-time move from the old China-first
 * defaults to the Iran default.
 *
 * Preset assets store canonical English remarks. They are localized when a
 * preset is loaded (fresh install or explicit preset import), so the stored
 * rule carries the name in the language the user picked it in. Rules the user
 * wrote or renamed themselves are never touched: migration only renames rules
 * still carrying a known legacy preset name, and only replaces a stored list
 * that is byte-for-byte the old uncustomized default.
 */
internal object RoutingPresets {

    /** Canonical English preset remark -> localized string resource. */
    private val remarkResources: Map<String, Int> = mapOf(
        "Block ads and trackers" to R.string.routing_rule_block_ads,
        "Block UDP 443 (QUIC)" to R.string.routing_rule_block_udp443,
        "Direct LAN IP" to R.string.routing_rule_direct_lan_ip,
        "Direct LAN domains" to R.string.routing_rule_direct_lan_domains,
        "Direct .ir domains" to R.string.routing_rule_direct_ir_domains,
        "Direct Iran IP" to R.string.routing_rule_direct_iran_ip,
        "Direct Iran domains" to R.string.routing_rule_direct_iran_domains,
        "Proxy everything else" to R.string.routing_rule_proxy_everything_else,
        "Direct everything else" to R.string.routing_rule_direct_everything_else,
        "Proxy Google" to R.string.routing_rule_proxy_google,
        "Direct China public DNS IP" to R.string.routing_rule_direct_china_dns_ip,
        "Direct China public DNS domains" to R.string.routing_rule_direct_china_dns_domains,
        "Direct China IP" to R.string.routing_rule_direct_china_ip,
        "Direct China domains" to R.string.routing_rule_direct_china_domains,
        "Proxy overseas public DNS IP" to R.string.routing_rule_proxy_overseas_dns_ip,
        "Proxy overseas public DNS domains" to R.string.routing_rule_proxy_overseas_dns_domains,
        "Proxy major service IPs" to R.string.routing_rule_proxy_service_ips,
        "Proxy blocked sites (GFW list)" to R.string.routing_rule_proxy_blocked_sites,
        "Direct BitTorrent" to R.string.routing_rule_direct_bittorrent,
        "Direct Russia domains" to R.string.routing_rule_direct_russia_domains,
        "Direct Russia IP" to R.string.routing_rule_direct_russia_ip,
    )

    /** Legacy preset remark (Chinese, or the old Iran/Russia English) -> canonical remark. */
    private val legacyRemarks: Map<String, String> = mapOf(
        "阻断udp443" to "Block UDP 443 (QUIC)",
        "代理Google" to "Proxy Google",
        "绕过局域网IP" to "Direct LAN IP",
        "绕过局域网域名" to "Direct LAN domains",
        "绕过中国公共DNSIP" to "Direct China public DNS IP",
        "绕过中国公共DNS域名" to "Direct China public DNS domains",
        "绕过中国IP" to "Direct China IP",
        "绕过中国域名" to "Direct China domains",
        "代理海外公共DNSIP" to "Proxy overseas public DNS IP",
        "代理海外公共DNS域名" to "Proxy overseas public DNS domains",
        "代理IP" to "Proxy major service IPs",
        "代理GFW" to "Proxy blocked sites (GFW list)",
        "绕过bittorrent" to "Direct BitTorrent",
        "最终直连" to "Direct everything else",
        "最终代理" to "Proxy everything else",
        "Block udp443" to "Block UDP 443 (QUIC)",
        "Bypass bittorrent" to "Direct BitTorrent",
        "Bypass Iran domains" to "Direct Iran domains",
        "Bypass Iran IP" to "Direct Iran IP",
        "Bypass Russia domains" to "Direct Russia domains",
        "Bypass Russia IP" to "Direct Russia IP",
    )

    @StringRes
    private fun resourceFor(remark: String?): Int? {
        val canonical = remark?.let { legacyRemarks[it] ?: it } ?: return null
        return remarkResources[canonical]
    }

    /** Localize known preset remarks in place; unknown (user) remarks stay as written. */
    fun localizeRemarks(context: Context, rules: List<RulesetItem>) {
        for (rule in rules) {
            val res = resourceFor(rule.remarks) ?: continue
            rule.remarks = context.getString(res)
        }
    }

    /**
     * Rename only rules still carrying a legacy preset name. Returns true when
     * anything changed. Rule contents, order and enabled/locked state are
     * never modified here.
     */
    fun renameLegacyRemarks(context: Context, rules: List<RulesetItem>): Boolean {
        var changed = false
        for (rule in rules) {
            val remark = rule.remarks ?: continue
            if (remark !in legacyRemarks) continue
            val res = resourceFor(remark) ?: continue
            val localized = context.getString(res)
            if (localized != remark) {
                rule.remarks = localized
                changed = true
            }
        }
        return changed
    }

    /**
     * True only when [stored] is exactly an old uncustomized default: the
     * China whitelist every fresh install used to get, or the previous Iran
     * preset. Any added, removed, edited, disabled or locked rule makes this
     * false, so customized lists are left completely alone.
     */
    fun isExactLegacyDefault(stored: List<RulesetItem>): Boolean {
        return sameRules(stored, parseLegacy(LEGACY_CHINA_WHITELIST_JSON)) ||
            sameRules(stored, parseLegacy(LEGACY_IRAN_WHITELIST_JSON))
    }

    internal fun sameRules(a: List<RulesetItem>, b: List<RulesetItem>?): Boolean {
        if (b == null || a.size != b.size) return false
        return a.zip(b).all { (x, y) ->
            x.remarks == y.remarks &&
                x.outboundTag == y.outboundTag &&
                x.ip.orEmpty() == y.ip.orEmpty() &&
                x.domain.orEmpty() == y.domain.orEmpty() &&
                x.process.orEmpty() == y.process.orEmpty() &&
                x.port == y.port &&
                x.network == y.network &&
                x.protocol.orEmpty() == y.protocol.orEmpty() &&
                x.enabled == y.enabled &&
                x.locked != true
        }
    }

    private fun parseLegacy(json: String): List<RulesetItem>? {
        return JsonUtil.fromJsonSafe(json, Array<RulesetItem>::class.java)?.toList()
    }

    // The exact presets shipped before the Iran default, kept only so the
    // one-time migration can recognize an uncustomized stored list.
    private const val LEGACY_CHINA_WHITELIST_JSON = """[
  {
    "remarks": "阻断udp443",
    "outboundTag": "block",
    "port": "443",
    "network": "udp"
  },
  {
    "remarks": "代理Google",
    "outboundTag": "proxy",
    "domain": [
      "geosite:google"
    ]
  },
  {
    "remarks": "绕过局域网IP",
    "outboundTag": "direct",
    "ip": [
      "geoip:private"
    ]
  },
  {
    "remarks": "绕过局域网域名",
    "outboundTag": "direct",
    "domain": [
      "geosite:private"
    ]
  },
  {
    "remarks": "绕过中国公共DNSIP",
    "outboundTag": "direct",
    "ip": [
      "223.5.5.5",
      "223.6.6.6",
      "2400:3200::1",
      "2400:3200:baba::1",
      "119.29.29.29",
      "1.12.12.12",
      "120.53.53.53",
      "2402:4e00::",
      "2402:4e00:1::",
      "180.76.76.76",
      "2400:da00::6666",
      "114.114.114.114",
      "114.114.115.115",
      "114.114.114.119",
      "114.114.115.119",
      "114.114.114.110",
      "114.114.115.110",
      "180.184.1.1",
      "180.184.2.2",
      "101.226.4.6",
      "218.30.118.6",
      "123.125.81.6",
      "140.207.198.6",
      "1.2.4.8",
      "210.2.4.8",
      "52.80.66.66",
      "117.50.22.22",
      "2400:7fc0:849e:200::4",
      "2404:c2c0:85d8:901::4",
      "117.50.10.10",
      "52.80.52.52",
      "2400:7fc0:849e:200::8",
      "2404:c2c0:85d8:901::8",
      "117.50.60.30",
      "52.80.60.30"
    ]
  },
  {
    "remarks": "绕过中国公共DNS域名",
    "outboundTag": "direct",
    "domain": [
      "domain:alidns.com",
      "domain:doh.pub",
      "domain:dot.pub",
      "domain:360.cn",
      "domain:onedns.net"
    ]
  },
  {
    "remarks": "绕过中国IP",
    "outboundTag": "direct",
    "ip": [
      "geoip:cn"
    ]
  },
  {
    "remarks": "绕过中国域名",
    "outboundTag": "direct",
    "domain": [
      "geosite:cn"
    ]
  }
]"""
    private const val LEGACY_IRAN_WHITELIST_JSON = """[
  {
    "remarks": "Block udp443",
    "outboundTag": "block",
    "port": "443",
    "network": "udp"
  },
  {
    "remarks": "Direct LAN IP",
    "outboundTag": "direct",
    "ip": [
      "geoip:private"
    ]
  },
  {
    "remarks": "Direct LAN domains",
    "outboundTag": "direct",
    "domain": [
      "geosite:private"
    ]
  },
  {
    "remarks": "Bypass Iran domains",
    "outboundTag": "direct",
    "domain": [
      "domain:ir",
      "geosite:category-ir"
    ]
  },
  {
    "remarks": "Bypass Iran IP",
    "outboundTag": "direct",
    "ip": [
       "geoip:ir"
    ]
  }
]"""
}
