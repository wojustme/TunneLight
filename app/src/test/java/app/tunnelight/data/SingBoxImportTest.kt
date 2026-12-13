package app.tunnelight.data

import java.io.File
import java.net.URLEncoder
import java.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SingBoxImportTest {
    private val uuid = "11111111-2222-4333-8444-555555555555"
    private val key =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { it.toByte() })
    private val ss =
        """{"type":"shadowsocks","tag":"东京","server":"ss.example","server_port":8443,
            "method":"aes-128-gcm","password":"p+%2B"}"""
    private val trojan =
        """{"type":"trojan","tag":"SG","server":"t.example","server_port":443,
            "password":"demo","tls":{"enabled":true,"server_name":"edge.example"}}"""
    private val vmess =
        """{"type":"vmess","tag":"HK","server":"m.example","server_port":443,
            "uuid":"$uuid","security":"auto","alter_id":0,
            "transport":{"type":"ws","path":"/socket","headers":{"Host":"ws.example"}}}"""
    private val vless =
        """{"type":"vless","tag":"Vision","server":"v.example","server_port":443,
            "uuid":"$uuid","flow":"xtls-rprx-vision",
            "tls":{"enabled":true,"server_name":"target.example",
                   "utls":{"enabled":true,"fingerprint":"chrome"},
                   "reality":{"enabled":true,"public_key":"$key","short_id":"aabb"}}}"""

    @Test
    fun fullConfigImportsOnlyNodesAndKeepsLocalRouting() {
        val config =
            """{
                "inbounds":[{"type":"mixed","tag":"external-in","listen_port":8080}],
                "outbounds":[$ss,$trojan,$vmess,$vless],
                "route":{"final":"SG"},
                "dns":{"servers":[{"type":"https","server":"foreign.example"}]}
            }"""
        val batch = Import.parse(config)
        assertEquals(0, batch.skipped)
        assertEquals(listOf("东京", "SG", "HK", "Vision"), batch.nodes.map { it.name })
        assertEquals(
            listOf("shadowsocks", "trojan", "vmess", "vless"),
            batch.nodes.map { it.protocol },
        )
        val local = Rule(Match.EXACT, "local.example", BLOCK)
        val profile = Profile.decode(Profile().save(local).merge(batch).encode())
        assertEquals(listOf(local), profile.rules)
        val compiled = JSONObject(Compiler.build(profile, File(".")))
        assertEquals("tun", compiled.getJSONArray("inbounds").objects().single().getString("type"))
        assertEquals(PROXY, compiled.getJSONObject("route").getString("final"))
        assertFalse(compiled.getJSONObject("dns").toString().contains("foreign.example"))
        val outbounds =
            compiled.getJSONArray("outbounds").objects().associateBy { it.getString("tag") }
        val (s, t, m, v) =
            profile.nodes.map {
                assertNotEquals(it.name, it.id)
                outbounds.getValue(it.id)
            }
        assertEquals("aes-128-gcm", s.getString("method"))
        assertEquals("p+%2B", s.getString("password"))
        assertEquals(8443, s.getInt("server_port"))
        assertTrue(t.getJSONObject("tls").getBoolean("enabled"))
        assertEquals("edge.example", t.getJSONObject("tls").getString("server_name"))
        assertEquals(uuid, m.getString("uuid"))
        val ws = m.getJSONObject("transport")
        assertEquals("ws", ws.getString("type"))
        assertEquals("/socket", ws.getString("path"))
        assertEquals("ws.example", ws.getJSONObject("headers").getString("Host"))
        assertEquals("xtls-rprx-vision", v.getString("flow"))
        val tls = v.getJSONObject("tls")
        assertEquals("chrome", tls.getJSONObject("utls").getString("fingerprint"))
        assertEquals(key, tls.getJSONObject("reality").getString("public_key"))
        assertEquals("aabb", tls.getJSONObject("reality").getString("short_id"))
    }

    @Test
    fun singleArrayAndWrappedConfigIdentifyTheSameNode() {
        val json = """{"outbounds":[$ss]}"""
        val encoded = Base64.getEncoder().encodeToString(json.toByteArray()).chunked(40)
        val expected = Import.parse(ss).nodes.single()
        assertEquals(MANUAL_ORIGIN, expected.origin)
        for (text in listOf("[$ss]", "\uFEFF$json", "\uFEFF" + encoded.joinToString("\r\n"))) {
            assertEquals(expected, Import.parse(text).nodes.single())
        }
    }

    @Test
    fun grpcAndHttpUpgradeKeepTheirOwnTransportFields() {
        fun read(transport: String): JSONObject {
            val input = JSONObject(trojan).put("transport", JSONObject(transport))
            return JSONObject(Import.parse(input.toString()).nodes.single().outbound)
                .getJSONObject("transport")
        }
        val grpc = read("""{"type":"grpc","service_name":"Tunnel"}""")
        assertEquals("grpc", grpc.getString("type"))
        assertEquals("Tunnel", grpc.getString("service_name"))
        val upgrade = read("""{"type":"httpupgrade","host":"h.example","path":"/upgrade"}""")
        assertEquals("httpupgrade", upgrade.getString("type"))
        assertEquals("h.example", upgrade.getString("host"))
        assertEquals("/upgrade", upgrade.getString("path"))
    }

    @Test
    fun skipsUnsafeOrUnsupportedEntriesWithoutAdoptingForeignGroups() {
        fun invalidTls(field: String, value: Any): String {
            val input = JSONObject(trojan)
            input.getJSONObject("tls").put(field, value)
            return input.toString()
        }
        val rejected =
            listOf(
                invalidTls("insecure", true),
                invalidTls("certificate_path", "/untrusted.pem"),
                JSONObject(trojan).put("detour", "other").toString(),
                JSONObject(trojan).put("server_port", 65536).toString(),
                """{"type":"selector","tag":"group","outbounds":["SG"]}""",
                """{"type":"unsupported","tag":"other"}""",
            )
        val entries = rejected.joinToString(",")
        val batch = Import.parse("""{"outbounds":[$entries,$ss]}""")
        assertEquals(rejected.size, batch.skipped)
        assertEquals("东京", batch.nodes.single().name)
        val nested = """{"nested":{"outbounds":[$ss]}}"""
        for (invalid in listOf("[]", """{"outbounds":[$entries]}""", nested)) {
            assertThrows(Exception::class.java) { Import.parse(invalid) }
        }
    }

    @Test
    fun skipsInvalidProtocolOptionsWithoutLosingValidNodes() {
        val invalid =
            listOf(
                JSONObject(ss).put("method", "unknown"),
                JSONObject(vmess).put("security", "unknown"),
                JSONObject(vmess).put("alter_id", -1),
                JSONObject(vless).put("flow", "unknown"),
            )
        val batch = Import.parse("""{"outbounds":[$ss,${invalid.joinToString(",")},$trojan]}""")
        assertEquals(invalid.size, batch.skipped)
        assertEquals(listOf("东京", "SG"), batch.nodes.map { it.name })
    }

    @Test
    fun checksShadowsocks2022KeysBeforeAddingNodes() {
        val key16 = Base64.getEncoder().encodeToString(ByteArray(16))
        val key32 = Base64.getEncoder().encodeToString(ByteArray(32))
        fun node(method: String, password: String) =
            JSONObject(ss).put("method", "2022-blake3-$method").put("password", password)
        val nodes =
            listOf(
                node("aes-128-gcm", "$key16:$key16"),
                node("aes-256-gcm", key32),
                node("chacha20-poly1305", key32),
                node("aes-128-gcm", key32),
                node("aes-256-gcm", "malformed"),
                node("chacha20-poly1305", "$key32:$key32"),
            )
        val batch = Import.parse(nodes.joinToString(",", "[", "]"))
        assertEquals(3, batch.skipped)
        assertEquals(3, batch.nodes.size)
        File("build/test-config/shadowsocks-2022.json").apply {
            parentFile!!.mkdirs()
            writeText(Compiler.build(Profile().merge(batch), File("src/main/assets")))
        }
    }

    @Test
    fun refreshPreservesSelectedIdentityAcrossTagAndOrderChanges() {
        val source = Source("https://feed.example/sub", 1L)
        val before = Profile().merge(Import.parse("[$ss,$trojan]", source))
        val renamed = ss.replace("东京", "Tokyo")
        val after = before.merge(Import.parse("[$trojan,$renamed]", source.copy(updated = 2L)))
        assertEquals(before.selected, after.selected)
        assertEquals("Tokyo", after.current?.name)
        assertEquals(listOf(source.id), after.nodes.map { it.origin }.distinct())
        assertEquals(2, after.nodes.size)
    }

    @Test
    fun subscriptionRequestAndRefreshPreserveFormatAndUsage() {
        val url = "https://feed.example/sub?key=a%2Bb&group=one"
        val remote = "sing-box://import-remote-profile?url=" + URLEncoder.encode(url, "UTF-8") + "#Demo"
        val agents = mutableListOf<String>()
        val client =
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals(url, request.url.toString())
                agents.add(request.header("User-Agent").orEmpty())
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Subscription-Userinfo", "upload=10; download=30; total=400; expire=12345")
                    .body("""{"outbounds":[$ss]}""".toResponseBody())
                    .build()
            }.build()
        val initial = Import.download(remote, false, client)
        assertTrue(initial.singBox)
        val stored = Profile.decode(Profile().merge(initial).encode())
        val src = stored.sources.single()
        assertTrue(src.requestSingBox)
        assertEquals(url, src.url)
        assertEquals("feed.example", src.title)
        assertEquals(40L, src.used)
        assertEquals(400L, src.total)
        assertEquals(12345L, src.expires)
        val refreshed = stored.merge(Import.download(src.url, src.requestSingBox, client))
        assertEquals(1, refreshed.sources.size)
        assertEquals(stored.selected, refreshed.selected)
        assertTrue(agents.all { it.startsWith("sing-box/") })
        assertFalse(Import.download(url, false, client).source!!.requestSingBox)
        assertTrue(agents.last().startsWith("Clash.Meta"))
        for (bad in listOf("http://feed.example", "file:///example", "https://user@feed.example")) {
            assertThrows(Exception::class.java) {
                Import.download("sing-box://import-remote-profile?url=$bad", false, client)
            }
        }
        assertEquals(3, agents.size)
    }

    @Test
    fun filesAreBoundedAndMalformedJsonCannotPartiallyImport() {
        val raw = """{"outbounds":[$trojan]}"""
        assertEquals(Import.parse(raw), Import.readFile(raw.byteInputStream()))
        assertThrows(ImportProblem::class.java) {
            Import.readFile(ByteArray(6 * 1024 * 1024 + 1).inputStream())
        }
        val duplicateTls = trojan.replace("\"enabled\":true", "\"enabled\":true,\"enabled\":false")
        for (bad in listOf(raw.dropLast(1), "$raw $raw", duplicateTls, """{"outbounds":{}}""")) {
            assertThrows(ImportProblem::class.java) { Import.parse(bad) }
        }
    }

    @Test
    fun preservesNetworkAlpnAndWebSocketEarlyDataAcrossReopen() {
        val json = JSONObject(vmess)
        json.put("network", "tcp")
        json.put("packet_encoding", "xudp")
        json.put("tls", JSONObject("""{"enabled":true,"alpn":["http/1.1"]}"""))
        json.getJSONObject("transport")
            .put("max_early_data", 2048)
            .put("early_data_header_name", "Sec-WebSocket-Protocol")
        val p = Profile.decode(Profile().merge(Import.parse(json.toString())).encode())
        val saved = JSONObject(p.nodes.single().outbound)
        assertEquals("tcp", saved.getString("network"))
        assertEquals("xudp", saved.getString("packet_encoding"))
        assertEquals("http/1.1", saved.getJSONObject("tls").getJSONArray("alpn").getString(0))
        val transport = saved.getJSONObject("transport")
        assertEquals(2048, transport.getInt("max_early_data"))
        assertEquals("Sec-WebSocket-Protocol", transport.getString("early_data_header_name"))
        File("build/test-config/sing-box.json").apply {
            parentFile!!.mkdirs()
            writeText(Compiler.build(p, File("src/main/assets")))
        }
    }
}
