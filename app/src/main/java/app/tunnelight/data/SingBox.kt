package app.tunnelight.data

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/** Read one outbound at a time. Never pass a provider's config to the VPN service. */
internal object SingBox {
    fun isJson(text: String) = text.startsWith('{') || text.startsWith('[')

    private val types = setOf("shadowsocks", "trojan", "vmess", "vless")
    private val dialerOverrides = setOf("bind_interface", "bind_address", "routing_mark")
    private val certificateFields = setOf("certificate", "client_certificate", "client_key")
    private val transports = setOf("tcp", "ws", "httpupgrade", "grpc")
    private val headerName = Regex("[A-Za-z0-9-]{1,128}")
    private val fields =
        setOf(
            "type", "tag", "server", "server_port", "method", "password", "uuid",
            "security", "alter_id", "flow", "tls", "transport", "network", "packet_encoding",
            "detour", "plugin", "multiplex",
        ) + dialerOverrides

    fun read(text: String, emit: (Map<String, Any?>) -> Unit) {
        JsonReader(StringReader(text)).use { reader ->
            reader.strictness = Strictness.STRICT
            fun outbounds() {
                reader.beginArray()
                while (reader.hasNext()) {
                    if (reader.peek() == JsonToken.BEGIN_OBJECT) emit(reader.outbound())
                    else {
                        reader.skipValue()
                        emit(emptyMap())
                    }
                }
                reader.endArray()
            }
            if (reader.peek() == JsonToken.BEGIN_ARRAY) outbounds()
            else {
                val single = reader.outbound(::outbounds)
                if ("outbounds" !in single) emit(single)
            }
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
    }

    private fun JsonReader.outbound(onArray: (() -> Unit)? = null): Map<String, Any?> {
        val entry = mutableMapOf<String, Any?>()
        // Bound the total retained tree as well as the depth of any single provider field.
        var remaining = 512
        val consume = { require(--remaining >= 0) }
        beginObject()
        while (hasNext()) {
            val key = nextName()
            require(key !in entry)
            when {
                key == "outbounds" && onArray != null -> {
                    entry[key] = true
                    onArray()
                }
                key in fields -> entry[key] = value(1, consume)
                else -> skipValue()
            }
        }
        endObject()
        return entry
    }

    private fun JsonReader.value(depth: Int, consume: () -> Unit): Any? {
        require(depth <= 8)
        consume()
        return when (peek()) {
            JsonToken.BEGIN_OBJECT -> {
                beginObject()
                val map = mutableMapOf<String, Any?>()
                while (hasNext()) {
                    val key = nextName()
                    require(map.size < 64 && key !in map)
                    map[key] = value(depth + 1, consume)
                }
                endObject()
                map
            }
            JsonToken.BEGIN_ARRAY -> {
                beginArray()
                val list = mutableListOf<Any?>()
                while (hasNext()) {
                    require(list.size < 64)
                    list.add(value(depth + 1, consume))
                }
                endArray()
                list
            }
            JsonToken.STRING -> nextString()
            JsonToken.NUMBER -> nextString().toBigDecimal()
            JsonToken.BOOLEAN -> nextBoolean()
            JsonToken.NULL -> {
                nextNull()
                null
            }
            else -> error("Unexpected JSON token")
        }
    }

    private inline fun <reified T> Map<*, *>.field(key: String): T? {
        val value = this[key] ?: return null
        require(value is T)
        return value
    }

    private fun Map<*, *>.text(key: String) = field<String>(key)

    private fun Map<*, *>.section(key: String): Map<*, *> =
        field<Map<*, *>>(key) ?: emptyMap<String, Any>()

    private fun Map<*, *>.flag(key: String, default: Boolean = false): Boolean =
        field<Boolean>(key) ?: default

    private fun Map<*, *>.strings(key: String): List<String> =
        when (val v = this[key]) {
            null -> emptyList()
            is String -> listOf(v)
            is List<*> -> v.map { it as? String ?: error("Expected a string") }
            else -> error("Expected a string or list of strings")
        }

    data class Options(
        val common: Map<String, Any?>,
        val network: String?,
        val packetEncoding: String?,
        val alpn: List<String>,
        val earlyData: Int?,
        val earlyHeader: String?,
    )

    // Map only explicitly supported values into the same validator used by URI and Clash imports.
    fun options(node: Map<String, Any?>): Options {
        val type = requireNotNull(node.text("type"))
        require(type in types)
        require(node.text("detour").isNullOrBlank() && node.text("plugin").isNullOrBlank())
        require(node.keys.none { it in dialerOverrides })
        require(!node.section("multiplex").flag("enabled"))
        val network = node.text("network")?.takeIf { it.isNotEmpty() }
        require(network == null || network == "tcp" || network == "udp")
        val packet = node.text("packet_encoding")?.takeIf { it.isNotEmpty() }
        if (packet != null) {
            require(type == "vmess" || type == "vless")
            require(packet == "packetaddr" || packet == "xudp")
        }
        val common =
            mutableMapOf<String, Any?>(
                "type" to type,
                "name" to node.text("tag"),
                "server" to node.text("server"),
                "port" to node["server_port"],
                "cipher" to node.text(if (type == "vmess") "security" else "method"),
                "password" to node.text("password"),
                "uuid" to node.text("uuid"),
                "flow" to node.text("flow"),
                "alterId" to node["alter_id"],
            )
        val alpn = common.readTls(type, node.section("tls"))
        val transport = node.section("transport")
        common.readTransport(type, transport)
        val earlyData = transport["max_early_data"]?.toString()?.toInt()
        val earlyHeader = transport.text("early_data_header_name")?.takeIf { it.isNotBlank() }
        if (earlyData != null || earlyHeader != null) {
            require(common["network"] == "ws" && (earlyData ?: 0) in 0..65535)
            require(earlyHeader == null || earlyHeader.matches(headerName))
        }
        return Options(common, network, packet, alpn, earlyData, earlyHeader)
    }

    private fun MutableMap<String, Any?>.readTls(type: String, tls: Map<*, *>): List<String> {
        val enabled = tls.flag("enabled", type == "trojan" || tls.isNotEmpty())
        require(type != "trojan" || enabled)
        require(type != "shadowsocks" || !enabled)
        require(!tls.flag("insecure") && !tls.flag("disable_sni"))
        require(tls.keys.none { it is String && (it.endsWith("_path") || it in certificateFields) })
        require(!tls.section("ech").flag("enabled"))
        val alpn = tls.strings("alpn")
        require(alpn.size <= 16 && alpn.all { it.toByteArray().size in 1..255 })
        val pins = tls.strings("certificate_public_key_sha256")
        require(pins.size <= 1 && pins.none { it.isBlank() })
        val reality = tls.section("reality")
        val publicKey =
            if (reality.flag("enabled", "public_key" in reality))
                reality.text("public_key").also { require(!it.isNullOrBlank()) }
            else null
        val utls = tls.section("utls")
        val fingerprint =
            if (utls.flag("enabled", "fingerprint" in utls)) utls.text("fingerprint") ?: "chrome"
            else null
        require(enabled || (pins.isEmpty() && publicKey == null && fingerprint == null && alpn.isEmpty()))

        put("tls", enabled)
        put("sni", tls.text("server_name"))
        put("pin", pins.singleOrNull())
        put("fp", fingerprint)
        put("pbk", publicKey)
        put("sid", reality.text("short_id"))
        return alpn
    }

    private fun MutableMap<String, Any?>.readTransport(type: String, transport: Map<*, *>) {
        val kind = transport.text("type") ?: "tcp"
        require(kind in transports)
        require(type != "shadowsocks" || kind == "tcp")
        val headers = transport.section("headers")
        val hostKey = headers.keys.singleOrNull()
        require(headers.isEmpty() || (hostKey is String && hostKey.equals("Host", true)))
        val host = hostKey?.let { headers.strings(it as String).single() } ?: transport.text("host")
        require(host == null || host.none { it.isISOControl() })
        put("network", kind)
        put("path", transport.text("path"))
        put("host", host)
        put("service", transport.text("service_name"))
    }
}
