package app.tunnelight.data

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal fun obj(vararg fields: Pair<String, Any?>) =
    JSONObject().apply { fields.forEach { (key, value) -> if (value != null) put(key, value) } }

internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }

internal fun JSONArray.strings() = List(length()) { getString(it) }

internal fun String.key() =
    MessageDigest.getInstance("SHA-256").digest(toByteArray()).take(12).joinToString("") {
        "%02x".format(it)
    }

enum class Mode(val title: String) {
    RULE("规则分流"),
    GLOBAL("全局代理"),
    DIRECT("全局直连"),
}

enum class Match(val title: String, val field: String) {
    EXACT("精确域名", "domain"),
    SUFFIX("域名后缀", "domain_suffix"),
    KEYWORD("域名关键词", "domain_keyword"),
    CIDR("IP / CIDR", "ip_cidr"),
    APP("应用包名", "package_name");

    fun normalize(entry: String): String {
        val text = entry.trim()
        require(
            text.isNotEmpty() &&
                text.length <= 253 &&
                text.none { it.isWhitespace() || it.isISOControl() }
        )
        return when (this) {
            EXACT,
            SUFFIX -> {
                val host = if (this == SUFFIX) text.removePrefix("*.").removePrefix(".") else text
                IDN.toASCII(host.removeSuffix("."), IDN.USE_STD3_ASCII_RULES)
                    .lowercase(Locale.ROOT)
                    .also { require(it.isNotEmpty() && it.length <= 253 && !isIp(it)) }
            }
            KEYWORD -> text.lowercase(Locale.ROOT)
            APP ->
                text.also {
                    require(it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")))
                }
            CIDR -> {
                val ip = text.substringBefore('/')
                require(isIp(ip))
                val max = if (':' in ip) 128 else 32
                val prefix = if ('/' in text) text.substringAfter('/').toInt() else max
                require(prefix in 0..max)
                "$ip/$prefix"
            }
        }
    }
}

fun isIp(ip: String) =
    if (':' in ip)
        ip.matches(Regex("[0-9A-Fa-f:.]+")) &&
            runCatching { InetAddress.getByName(ip) is Inet6Address }.getOrDefault(false)
    else
        ip.split('.').let { parts ->
            parts.size == 4 &&
                parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it }
        }

internal const val MANUAL_ORIGIN = "manual"
internal const val MAX_NODES = 1_500

const val AUTO = "auto"
const val PROXY = "proxy"
const val DIRECT = "direct"
const val BLOCK = "block"
val actions = linkedMapOf(PROXY to "默认代理", DIRECT to "直连", BLOCK to "拦截")

data class Rule(val type: Match, val value: String, val target: String) {
    fun same(other: Rule) = type == other.type && value == other.value

    fun json() = obj("type" to type.name, "value" to value, "target" to target)
}

data class Node(
    val id: String,
    val name: String,
    val origin: String,
    val host: String,
    val port: Int,
    val protocol: String,
    val outbound: String,
) {
    fun json() =
        obj("id" to id, "name" to name, "origin" to origin, "outbound" to JSONObject(outbound))

    companion object {
        // Backups may only carry fields that the importer itself produces. In
        // particular, never pass through file references or custom dialers.
        private fun JSONObject.limitKeys(vararg allowed: String) {
            require(keys().asSequence().all { it in allowed })
            for (key in keys()) {
                val value = get(key)
                require(
                    when (key) {
                        "tls",
                        "utls",
                        "reality",
                        "transport",
                        "headers" -> value is JSONObject
                        "server_port",
                        "alter_id",
                        "max_early_data" -> value is Number
                        "alpn" ->
                            value is JSONArray && value.length() in 1..16 &&
                                (0 until value.length()).all { i ->
                                    val protocol = value.get(i)
                                    protocol is String && protocol.toByteArray().size in 1..255
                                }
                        "enabled" -> value == true
                        else -> value is String
                    }
                )
            }
        }

        fun read(data: JSONObject): Node {
            val out = data.getJSONObject("outbound")
            val id = data.getString("id")
            require(id.matches(Regex("n[0-9a-f]{24}")) && out.getString("tag") == id)
            require(out.getString("type") in listOf("vless", "trojan", "shadowsocks", "vmess"))
            out.limitKeys(
                "tag",
                "type",
                "server",
                "server_port",
                "uuid",
                "security",
                "alter_id",
                "flow",
                "network",
                "packet_encoding",
                "password",
                "method",
                "tls",
                "transport",
            )
            out.optJSONObject("tls")?.apply {
                limitKeys(
                    "enabled",
                    "server_name",
                    "alpn",
                    "certificate_public_key_sha256",
                    "utls",
                    "reality",
                )
                require(getBoolean("enabled"))
                optJSONObject("utls")?.limitKeys("enabled", "fingerprint")
                optJSONObject("reality")?.limitKeys("enabled", "public_key", "short_id")
            }
            out.optJSONObject("transport")?.apply {
                limitKeys(
                    "type", "path", "headers", "host", "service_name",
                    "max_early_data", "early_data_header_name",
                )
                require(getString("type") in setOf("ws", "httpupgrade", "grpc"))
                if (has("max_early_data") || has("early_data_header_name")) {
                    require(getString("type") == "ws")
                    require(optLong("max_early_data", 0) in 0..65535)
                    if (has("early_data_header_name"))
                        require(getString("early_data_header_name").matches(Regex("[A-Za-z0-9-]{1,128}")))
                }
                optJSONObject("headers")?.limitKeys("Host")
            }
            if (out.has("network")) require(out.getString("network") in listOf("tcp", "udp"))
            if (out.has("packet_encoding"))
                require(out.getString("packet_encoding") in listOf("packetaddr", "xudp"))
            require(out.getInt("server_port") in 1..65535)
            val host = out.getString("server")
            if (!isIp(host)) Match.EXACT.normalize(host)
            require(data.getString("name").length in 1..260)
            return Node(
                id,
                data.getString("name"),
                data.getString("origin"),
                out.getString("server"),
                out.getInt("server_port"),
                out.getString("type"),
                out.toString(),
            )
        }
    }
}

data class Source(
    val url: String,
    val updated: Long,
    val used: Long = -1,
    val total: Long = -1,
    val expires: Long = -1,
    val requestSingBox: Boolean = false,
) {
    val id = url.key()
    val title
        get() = java.net.URI(url).host ?: "订阅"

    fun json() =
        obj(
            "url" to url,
            "updated" to updated,
            "used" to used,
            "total" to total,
            "expires" to expires,
            "requestSingBox" to requestSingBox,
        )
}

data class Profile(
    val nodes: List<Node> = emptyList(),
    val sources: List<Source> = emptyList(),
    val selected: String = "",
    val mode: Mode = Mode.RULE,
    val rules: List<Rule> = emptyList(),
    val lan: Boolean = true,
    val china: Boolean = true,
    val ads: Boolean = false,
    val fakeIp: Boolean = false,
    val ipv6: Boolean = false,
    val apps: Set<String> = emptySet(),
    val allowOnly: Boolean = false,
    val revision: Long = 0,
) {
    val current
        get() = nodes.firstOrNull { it.id == selected }

    fun label(id: String) =
        actions[id]
            ?: when (id) {
                AUTO -> "自动选择低延迟节点"
                else -> nodes.firstOrNull { it.id == id }?.name ?: "默认代理（原节点已移除）"
            }

    fun merge(batch: Batch): Profile {
        require(batch.nodes.isNotEmpty())
        val src = batch.source
        val ids = batch.nodes.mapTo(hashSetOf()) { it.id }
        val merged =
            nodes.filterNot { it.id in ids || (src != null && it.origin == src.id) } + batch.nodes
        require(merged.size <= MAX_NODES)
        val previous = current
        val nextSelected =
            when {
                selected == AUTO || selected in ids -> selected
                previous == null -> merged.first().id
                previous.origin != src?.id -> selected
                // Rotating credentials changes the ID. Stay within the refreshed subscription.
                else ->
                    batch.nodes.firstOrNull {
                        it.name == previous.name && it.protocol == previous.protocol
                    }?.id ?: batch.nodes.first().id
            }
        return copy(
            nodes = merged,
            sources =
                when {
                    src == null -> sources
                    sources.none { it.id == src.id } -> sources + src
                    else -> sources.map { if (it.id == src.id) src else it }
                },
            selected = nextSelected,
        )
    }

    fun without(origin: String): Profile {
        val rest = nodes.filterNot { it.origin == origin }
        return copy(
            nodes = rest,
            sources = sources.filterNot { it.id == origin },
            selected =
                if (selected == AUTO || rest.any { it.id == selected }) selected
                else rest.firstOrNull()?.id.orEmpty(),
        )
    }

    /** Count only bindings that this update breaks, excluding any already missing nodes. */
    fun countLostBindings(next: Profile): Int {
        if (rules.isEmpty()) return 0
        val removed = nodes.mapTo(hashSetOf()) { it.id }
        next.nodes.forEach { removed.remove(it.id) }
        return rules.count { it.target in removed }
    }

    fun save(rule: Rule, index: Int = -1): Profile {
        val i = rules.indexOfFirst { it.same(rule) }
        require(i < 0 || index < 0 || index == i)
        return copy(
            rules =
                rules.toMutableList().apply {
                    when {
                        index >= 0 -> set(index, rule)
                        i >= 0 -> set(i, rule)
                        else -> add(0, rule)
                    }
                }
        )
    }

    fun encode() =
        obj(
                "version" to 1,
                "revision" to revision,
                "selected" to selected,
                "mode" to mode.name,
                "nodes" to JSONArray(nodes.map(Node::json)),
                "sources" to JSONArray(sources.map(Source::json)),
                "rules" to JSONArray(rules.map(Rule::json)),
                "apps" to JSONArray(apps.toList()),
                "allowOnly" to allowOnly,
                "lan" to lan,
                "china" to china,
                "ads" to ads,
                "fakeIp" to fakeIp,
                "ipv6" to ipv6,
            )
            .toString()

    companion object {
        fun decode(encoded: String): Profile =
            with(JSONObject(encoded)) {
                require(getInt("version") == 1)
                val profile =
                    Profile(
                        getJSONArray("nodes").objects().map(Node::read),
                        getJSONArray("sources").objects().map {
                            Source(
                                it.getString("url"),
                                it.getLong("updated"),
                                it.getLong("used"),
                                it.getLong("total"),
                                it.getLong("expires"),
                                it.optBoolean("requestSingBox", false),
                            )
                        },
                        getString("selected"),
                        Mode.valueOf(getString("mode")),
                        getJSONArray("rules").objects().map {
                            val kind = Match.valueOf(it.getString("type"))
                            Rule(
                                kind,
                                kind.normalize(it.getString("value")),
                                it.getString("target"),
                            )
                        },
                        getBoolean("lan"),
                        getBoolean("china"),
                        getBoolean("ads"),
                        getBoolean("fakeIp"),
                        getBoolean("ipv6"),
                        getJSONArray("apps").strings().toSet(),
                        getBoolean("allowOnly"),
                        getLong("revision"),
                    )
                require(
                    profile.nodes.isEmpty() || profile.current != null || profile.selected == AUTO
                )
                require(
                    profile.nodes.size <= MAX_NODES &&
                        profile.nodes.distinctBy { it.id }.size == profile.nodes.size
                )
                val origins =
                    profile.sources
                        .map { src ->
                            val url = java.net.URI(src.url)
                            require(
                                url.scheme.equals("https", true) &&
                                    url.host != null &&
                                    url.rawUserInfo == null
                            )
                            src.id
                        }
                        .toSet()
                require(origins.size == profile.sources.size)
                require(profile.nodes.all { it.origin == MANUAL_ORIGIN || it.origin in origins })
                require(!profile.allowOnly || profile.apps.isNotEmpty())
                profile
            }
    }
}
