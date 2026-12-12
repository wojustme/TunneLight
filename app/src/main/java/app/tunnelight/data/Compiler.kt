package app.tunnelight.data

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

object Compiler {
    val assets = listOf("geosite-cn", "geoip-cn", "geosite-category-ads-all")

    fun build(p: Profile, directory: File): String {
        require(p.nodes.isNotEmpty() && (p.current != null || p.selected == AUTO))
        val nodes = p.nodes.map { it.id }.toSet()
        val final = if (p.mode == Mode.DIRECT) DIRECT else PROXY
        val out =
            JSONArray(p.nodes.map { JSONObject(it.outbound) })
                .put(obj("type" to "direct", "tag" to DIRECT))
                .put(obj("type" to "block", "tag" to BLOCK))
        val choices = nodes.toMutableList()
        if (p.selected == AUTO) {
            out.put(
                obj(
                    "type" to "urltest",
                    "tag" to AUTO,
                    "outbounds" to JSONArray(choices),
                    "url" to "https://www.gstatic.com/generate_204",
                    "interval" to "10m",
                    "tolerance" to 40,
                )
            )
            choices.add(AUTO)
        }
        out.put(
            obj(
                "type" to "selector",
                "tag" to PROXY,
                "outbounds" to JSONArray(choices),
                "default" to p.selected,
                "interrupt_exist_connections" to false,
            )
        )

        val routes =
            JSONArray()
                .put(obj("action" to "sniff", "timeout" to "300ms"))
                .put(obj("protocol" to "dns", "action" to "hijack-dns"))
        val dnsRules = JSONArray()
        val sets = JSONArray()
        fun set(id: String) {
            sets.put(
                obj(
                    "type" to "local",
                    "tag" to id,
                    "format" to "binary",
                    "path" to File(directory, "$id.srs").absolutePath,
                )
            )
        }
        fun rule(key: String, value: Any, action: String) {
            val target =
                when (action) {
                    BLOCK,
                    DIRECT -> action
                    in nodes -> action
                    else -> PROXY
                }
            // A route-level reject bypasses the connection tracker. Send blocked traffic
            // to the built-in block outbound so diagnostics can report the actual match.
            routes.put(obj(key to value, "action" to "route", "outbound" to target))
            if (key.startsWith("domain") || key == "rule_set" && value != "geoip-cn") {
                val dns = obj(key to value)
                if (target == BLOCK) dns.put("action", "reject")
                else
                    dns.put("action", "route")
                        .put("server", if (target == DIRECT) "local-doh" else "remote-doh")
                dnsRules.put(dns)
            }
        }
        if (p.mode == Mode.RULE) {
            p.rules.forEach { rule(it.type.field, it.value, it.target) }
            if (p.ads) {
                set(assets[2])
                rule("rule_set", assets[2], BLOCK)
            }
            if (p.lan) rule("ip_is_private", true, DIRECT)
            if (p.china) {
                set(assets[0])
                set(assets[1])
                rule("rule_set", assets[0], DIRECT)
                rule("rule_set", assets[1], DIRECT)
            }
        }
        val dns =
            JSONArray()
                .put(
                    obj(
                        "type" to "https",
                        "tag" to "local-doh",
                        "server" to "223.5.5.5",
                        "tls" to obj("enabled" to true, "server_name" to "dns.alidns.com"),
                    )
                )
                .put(
                    obj(
                        "type" to "https",
                        "tag" to "remote-doh",
                        "server" to "1.1.1.1",
                        "tls" to obj("enabled" to true, "server_name" to "cloudflare-dns.com"),
                        "detour" to PROXY,
                    )
                )
        if (p.fakeIp && p.mode != Mode.DIRECT) {
            dns.put(
                obj(
                    "type" to "fakeip",
                    "tag" to "virtual",
                    "inet4_range" to "198.18.0.0/15",
                    "inet6_range" to "fc00::/18",
                )
            )
            dnsRules.put(
                obj(
                    "query_type" to JSONArray(listOf("A", "AAAA")),
                    "action" to "route",
                    "server" to "virtual",
                )
            )
        }
        val addresses = JSONArray().put("172.19.0.1/30")
        if (p.ipv6) addresses.put("fdfe:dcba:9876::1/126")
        val tun =
            obj(
                "type" to "tun",
                "tag" to "tun-in",
                "address" to addresses,
                "mtu" to 1500,
                "stack" to "gvisor",
                "auto_route" to true,
                "strict_route" to true,
            )
        return obj(
                "log" to obj("level" to "warn"),
                "inbounds" to JSONArray().put(tun),
                "outbounds" to out,
                "route" to
                    obj(
                        "rules" to routes,
                        "final" to final,
                        "rule_set" to sets,
                        "auto_detect_interface" to true,
                        "find_process" to true,
                        "default_domain_resolver" to "local-doh",
                    ),
                "dns" to
                    obj(
                        "servers" to dns,
                        "rules" to dnsRules,
                        "reverse_mapping" to true,
                        "strategy" to if (p.ipv6) "prefer_ipv4" else "ipv4_only",
                        "final" to if (final == DIRECT) "local-doh" else "remote-doh",
                    ),
            )
            .toString()
    }
}
