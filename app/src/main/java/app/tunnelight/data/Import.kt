package app.tunnelight.data

import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.events.*

data class Batch(val nodes: List<Node>, val source: Source? = null, val skipped: Int = 0)

object Import {
    private const val MAX = 6 * 1024 * 1024
    private val http =
        OkHttpClient.Builder().followRedirects(false).callTimeout(22, TimeUnit.SECONDS).build()

    fun read(raw: String): Batch {
        val value = raw.trim()
        if (!value.startsWith("https://", true)) return parse(value)
        val url = URI(value)
        require(!url.host.isNullOrBlank() && url.rawUserInfo == null)
        val request =
            Request.Builder().url(value).header("User-Agent", "Clash.Meta TunneLight/0.1").build()
        http.newCall(request).execute().use { response ->
            require(response.isSuccessful)
            val body = requireNotNull(response.body)
            require(body.contentLength() <= MAX)
            val source = body.source()
            require(!source.request(MAX + 1L))
            val meta =
                response.header("Subscription-Userinfo").orEmpty().split(';').associate {
                    it.substringBefore('=').trim().lowercase() to
                        it.substringAfter('=').trim().toLongOrNull()
                }
            val used =
                if (meta["upload"] == null && meta["download"] == null) -1L
                else (meta["upload"] ?: 0L) + (meta["download"] ?: 0L)
            return parse(
                source.readUtf8(),
                Source(
                    value,
                    System.currentTimeMillis(),
                    used,
                    meta["total"] ?: -1,
                    meta["expire"] ?: -1,
                ),
            )
        }
    }

    private fun b64(input: String): String {
        val normalized = input.filterNot(Char::isWhitespace).replace('-', '+').replace('_', '/')
        return Base64.getDecoder().decode(normalized).toString(Charsets.UTF_8)
    }

    private fun decode(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

    private val proxies = Regex("(?m)^proxies\\s*:")

    fun parse(raw: String, source: Source? = null): Batch {
        require(raw.length in 1..MAX)
        val text = raw.trim().removePrefix("\uFEFF")
        val payload = if ("://" in text || proxies.containsMatchIn(text)) text else b64(text)
        val origin = source?.id ?: MANUAL_ORIGIN
        var skipped = 0
        val nodes = linkedMapOf<String, Node>()
        fun attempt(read: () -> Node) {
            try {
                val node = read()
                nodes[node.id] = node
            } catch (_: Exception) {
                skipped++
            }
            require(nodes.size <= MAX_NODES && skipped < 10_000)
        }
        if (proxies.containsMatchIn(payload)) {
            yamlNodes(payload) { entry -> attempt { fromMap(entry, origin) } }
        } else
            payload.lineSequence().map(String::trim).filter(String::isNotBlank).forEach {
                attempt { uri(it, origin) }
            }
        require(nodes.isNotEmpty())
        return Batch(nodes.values.toList(), source, skipped)
    }

    // Read only the top-level proxies sequence, never construct the provider's rules or tags.
    private fun yamlNodes(text: String, emit: (Map<*, *>) -> Unit) {
        val loader =
            LoaderOptions().apply {
                codePointLimit = MAX
                maxAliasesForCollections = 0
            }
        val events = Yaml(SafeConstructor(loader)).parse(StringReader(text)).iterator()
        fun read(event: Event, depth: Int): Any {
            require(depth <= 12)
            return when (event) {
                is ScalarEvent -> event.value
                is MappingStartEvent -> {
                    val fields = linkedMapOf<String, Any>()
                    while (true) {
                        val key = events.next()
                        if (key is MappingEndEvent) break
                        require(key is ScalarEvent && !fields.containsKey(key.value))
                        fields[key.value] = read(events.next(), depth + 1)
                    }
                    fields
                }
                is SequenceStartEvent ->
                    buildList<Any> {
                        while (true) {
                            val next = events.next()
                            if (next is SequenceEndEvent) break
                            add(read(next, depth + 1))
                        }
                    }
                else -> error("Unsupported YAML reference")
            }
        }
        var depth = 0
        while (events.hasNext()) when (val item = events.next()) {
            is MappingStartEvent,
            is SequenceStartEvent -> depth++
            is MappingEndEvent,
            is SequenceEndEvent -> depth--
            is ScalarEvent ->
                if (depth == 1 && item.value == "proxies") {
                    require(events.next() is SequenceStartEvent)
                    while (true) {
                        val next = events.next()
                        if (next is SequenceEndEvent) return
                        emit(read(next, 0) as Map<*, *>)
                    }
                }
        }
    }

    private fun uri(link: String, origin: String): Node {
        val scheme = link.substringBefore("://").lowercase()
        val raw = link.substringAfter("://")
        if (scheme == "vmess") {
            val j = org.json.JSONObject(b64(raw.substringBefore('#')))
            require(j.optString("type").let { it.isBlank() || it == "none" })
            return fromMap(
                mapOf(
                    "type" to scheme,
                    "name" to j.optString("ps"),
                    "server" to j.getString("add"),
                    "port" to j.get("port"),
                    "uuid" to j.getString("id"),
                    "alterId" to j.optInt("aid"),
                    "cipher" to j.optString("scy", "auto"),
                    "tls" to (j.optString("tls") == "tls"),
                    "network" to j.optString("net", "tcp"),
                    "sni" to j.optString("sni"),
                    "path" to j.optString("path"),
                    "host" to j.optString("host"),
                ),
                origin,
            )
        }
        require(scheme in listOf("ss", "vless", "trojan"))
        val authority = raw.substringBefore('#').substringBefore('?').removeSuffix("/")
        val pair = if (scheme == "ss" && '@' !in authority) b64(authority) else authority
        val remote = URI("https://" + pair.substringAfterLast('@'))
        require('@' in pair && remote.path.isNullOrEmpty())
        val user = decode(pair.substringBeforeLast('@'))
        val args =
            raw.substringBefore('#').substringAfter('?', "").split('&').associate {
                decode(it.substringBefore('=')) to decode(it.substringAfter('=', ""))
            }
        require(
            args["plugin"].isNullOrBlank() &&
                args["allowInsecure"]?.lowercase() in listOf(null, "", "0", "false")
        )
        val secret = if (scheme == "ss" && ':' !in user) b64(user) else user
        if (scheme == "ss") require(':' in secret)
        val secure = args["security"] ?: if (scheme == "trojan") "tls" else "none"
        require(secure in listOf("none", "tls", "reality"))
        if (secure == "reality") require(!args["pbk"].isNullOrBlank())
        return fromMap(
            mapOf(
                "type" to scheme,
                "name" to decode(raw.substringAfter('#', "")),
                "port" to remote.port,
                "server" to remote.host,
                "cipher" to secret.substringBefore(':'),
                "password" to if (scheme == "ss") secret.substringAfter(':') else secret,
                "uuid" to user,
                "flow" to args["flow"],
                "tls" to (secure != "none"),
                "network" to args["type"],
                "sni" to args["sni"],
                "fp" to args["fp"],
                "pbk" to args["pbk"],
                "sid" to args["sid"],
                "path" to args["path"],
                "host" to args["host"],
                "pin" to args["pinSHA256"],
                "service" to args["serviceName"],
            ),
            origin,
        )
    }

    private fun fromMap(m: Map<*, *>, origin: String): Node {
        fun get(k: String, default: String = "") =
            m[k]?.toString()?.takeIf { it.isNotBlank() } ?: default
        fun nested(k: String, sub: String) = (m[k] as? Map<*, *>)?.get(sub)?.toString()
        val host = get("server").removeSurrounding("[", "]")
        require(
            host.isNotBlank() &&
                host.length <= 253 &&
                host.none { it.isWhitespace() || it in "/@?#" }
        )
        if (!isIp(host)) Match.EXACT.normalize(host)
        val port = get("port").toInt().also { require(it in 1..65535) }
        val type = get("type").lowercase().let { if (it == "ss") "shadowsocks" else it }
        val name =
            get("name", "$host · $port").filterNot(Char::isISOControl).take(96).ifBlank {
                "$host · $port"
            }
        val out = obj("type" to type, "server" to host, "server_port" to port)
        require(
            get("skip-cert-verify").lowercase() in listOf("", "false", "0") &&
                get("plugin").isEmpty()
        )
        when (type) {
            "vless",
            "vmess" -> {
                val uuid = UUID.fromString(get("uuid")).toString()
                require(uuid.equals(get("uuid"), ignoreCase = true))
                out.put("uuid", uuid)
                if (type == "vmess")
                    out.put("security", get("cipher", "auto"))
                        .put("alter_id", get("alterId", "0").toInt())
                else if (get("flow").isNotEmpty()) out.put("flow", get("flow"))
            }
            "trojan",
            "shadowsocks" -> {
                val password = get("password")
                require(password.isNotEmpty())
                out.put("password", password)
                if (type == "shadowsocks")
                    out.put("method", get("cipher").also { require(it.isNotBlank()) })
            }
            else -> error("Unsupported protocol")
        }
        val key = nested("reality-opts", "public-key") ?: get("pbk")
        if (key.isNotEmpty()) {
            require(Base64.getUrlDecoder().decode(key).size == 32)
            val sid = nested("reality-opts", "short-id") ?: get("sid")
            require(
                sid.length <= 16 &&
                    sid.length % 2 == 0 &&
                    sid.all { it in "0123456789abcdefABCDEF" }
            )
        }
        if (type == "trojan" || get("tls").toBoolean() || key.isNotEmpty()) {
            val tls = obj("enabled" to true, "server_name" to get("sni", get("servername", host)))
            if (get("pin").isNotEmpty()) {
                val pin = Base64.getDecoder().decode(get("pin").replace('-', '+').replace('_', '/'))
                require(pin.size == 32 && key.isEmpty())
                tls.put("certificate_public_key_sha256", Base64.getEncoder().encodeToString(pin))
            }
            val fp = get("fp", get("client-fingerprint"))
            if (key.isNotEmpty() || fp.isNotEmpty())
                tls.put("utls", obj("enabled" to true, "fingerprint" to fp.ifEmpty { "chrome" }))
            if (key.isNotEmpty())
                tls.put(
                    "reality",
                    obj(
                        "enabled" to true,
                        "public_key" to key,
                        "short_id" to (nested("reality-opts", "short-id") ?: get("sid")),
                    ),
                )
            out.put("tls", tls)
        }
        when (val net = get("network", "tcp")) {
            "tcp",
            "raw" -> Unit
            "ws",
            "httpupgrade" -> {
                val opts = m["ws-opts"] as? Map<*, *>
                val header =
                    (opts?.get("headers") as? Map<*, *>)?.get("Host")?.toString() ?: get("host")
                val transport =
                    obj(
                        "type" to net,
                        "path" to (opts?.get("path")?.toString() ?: get("path", "/")),
                    )
                if (header.isNotBlank()) {
                    if (net == "ws") transport.put("headers", obj("Host" to header))
                    else transport.put("host", header)
                }
                out.put("transport", transport)
            }
            "grpc" ->
                out.put(
                    "transport",
                    obj(
                        "type" to net,
                        "service_name" to
                            (nested("grpc-opts", "grpc-service-name")
                                ?: get("service", get("path"))),
                    ),
                )
            else -> error("Unsupported transport")
        }
        val id = "n" + (origin + "|" + out.toString()).key()
        out.put("tag", id)
        return Node(id, name, origin, host, port, type, out.toString())
    }
}
