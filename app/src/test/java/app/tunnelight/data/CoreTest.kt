package app.tunnelight.data

import java.io.File
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private val uuid = "11111111-2222-4333-8444-555555555555"
    private val sample =
        "vless://$uuid@192.0.2.15:443?type=ws&host=a.example&path=%2Fws&security=tls#Tokyo%2001"

    private fun b64(s: String) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())

    private val ss = "ss://" + b64("aes-128-gcm:pw:test") + "@127.0.0.1:8080#Private"
    private val profile
        get() = Profile().merge(Import.parse("$sample\n$ss"))

    @Test
    fun subscriberParsesFourProtocols() {
        val vm =
            b64(
                obj(
                        "add" to "node.example",
                        "port" to 443,
                        "id" to uuid,
                        "net" to "ws",
                        "tls" to "tls",
                    )
                    .toString()
            )
        val batch =
            Import.parse(
                b64("$sample\n$ss\nvmess://$vm\ntrojan://a%2Bb@host.example:443#TLS\nwrong")
            )
        assertEquals(
            listOf("vless", "shadowsocks", "vmess", "trojan"),
            batch.nodes.map { it.protocol },
        )
        assertEquals(1, batch.skipped)
        assertEquals("Tokyo 01", batch.nodes.first().name)
        assertEquals(
            "/ws",
            JSONObject(batch.nodes.first().outbound).getJSONObject("transport").getString("path"),
        )
        assertEquals("a+b", JSONObject(batch.nodes.last().outbound).getString("password"))
        assertEquals("pw:test", JSONObject(batch.nodes[1].outbound).getString("password"))
    }

    @Test
    fun yamlUsesOnlyProxies() {
        val batch =
            Import.parse(
                """
            proxies:
              - {name: Singapore, type: ss, server: 127.0.0.1, port: 1010, cipher: aes-128-gcm, password: pass}
              - {type: not-supported}
            rules: [INVALID, "broken
        """
                    .trimIndent()
            )
        assertEquals("Singapore", batch.nodes.single().name)
        assertEquals(1, batch.skipped)
    }

    @Test
    fun malformedAndUnsupportedFailClosed() {
        listOf(
                "",
                "proxies: []",
                "unknown://a",
                "vless://x@host:100",
                "ss://@@:13",
                sample.substringBefore('#') + "&allowInsecure=1",
            )
            .forEach { assertThrows(Exception::class.java) { Import.parse(it) } }
    }

    @Test
    fun canonicalRuleScope() {
        assertEquals("example.org", Match.SUFFIX.normalize("*.EXAMPLE.org."))
        assertEquals("10.2.3.4/32", Match.CIDR.normalize("10.2.3.4"))
        assertEquals("::1/128", Match.CIDR.normalize("::1"))
        assertThrows(Exception::class.java) { Match.CIDR.normalize("10.0.0.1/33") }
        assertThrows(Exception::class.java) { Match.EXACT.normalize("*.co.uk") }
        val rule = Rule(Match.EXACT, "img.example.co.uk", BLOCK)
        val result = profile.save(rule).save(rule.copy(target = DIRECT))
        assertEquals(DIRECT, result.rules.single().target)
        assertEquals("img.example.co.uk", result.rules.single().value)
    }

    @Test
    fun refreshKeepsIdentityAndFallsBack() {
        val src = Source("https://example.org/sub", 1234)
        val first = Profile().merge(Import.parse("$sample\n$ss", src))
        val rule = Rule(Match.SUFFIX, "example.org", first.selected)
        val next = first.save(rule).merge(Import.parse("$ss\n$sample", src))
        assertEquals(first.selected, next.selected)
        assertEquals(2, next.nodes.size)
        val removed = next.merge(Import.parse(ss, src))
        assertEquals(0, next.countLostBindings(first))
        assertEquals(1, next.countLostBindings(removed))
        assertEquals(0, removed.countLostBindings(removed.without(src.id)))
        assertEquals(rule, removed.rules.single())
        val route = JSONObject(Compiler.build(removed, File("."))).getJSONObject("route")
        assertEquals(PROXY, route.getJSONArray("rules").getJSONObject(2).getString("outbound"))
    }

    @Test
    fun encryptedBackupRoundTripsAndAuthenticates() {
        val data = profile.save(Rule(Match.APP, "org.example.app", DIRECT)).copy(selected = AUTO)
        val json = Crypto.export(data, "demo-password")
        assertFalse(json.contains(uuid))
        assertEquals(data.encode(), Crypto.restore(json, "demo-password").encode())
        assertThrows(Exception::class.java) { Crypto.restore(json, "wrong-password") }
    }

    @Test
    fun rejectsUnexpectedBackupPropertiesAndDuplicateNodes() {
        val source = JSONObject(profile.encode())
        val nodes = source.getJSONArray("nodes")
        val tls = nodes.getJSONObject(0).getJSONObject("outbound").getJSONObject("tls")
        tls.put("certificate_path", "/not/a/valid/import")
        assertThrows(Exception::class.java) { Profile.decode(source.toString()) }
        tls.remove("certificate_path")
        nodes.put(nodes.getJSONObject(0))
        assertThrows(Exception::class.java) { Profile.decode(source.toString()) }
    }

    @Test
    fun realityAndPinnedTlsSurviveStorage() {
        val key = b64("12345678123456781234567812345678")
        val link =
            "vless://$uuid@127.0.0.1:443?flow=xtls-rprx-vision&security=reality&pbk=$key&sid=aabb"
        val pinned = "trojan://test@127.0.0.1:443?sni=test.example&pinSHA256=$key"
        val data = Profile().merge(Import.parse("$link\n$pinned"))
        val restored = Profile.decode(data.encode()).nodes
        val reality = JSONObject(restored.first().outbound)
        assertEquals("xtls-rprx-vision", reality.getString("flow"))
        assertEquals(
            "aabb",
            reality.getJSONObject("tls").getJSONObject("reality").getString("short_id"),
        )
        assertEquals(
            "$key=",
            JSONObject(restored.last().outbound)
                .getJSONObject("tls")
                .getString("certificate_public_key_sha256"),
        )
        for (invalid in
            listOf(
                link + "1",
                link.replace(key, "abc"),
                pinned + "123",
                pinned + "&allowInsecure=True",
            )) {
            assertThrows(Exception::class.java) { Import.parse(invalid) }
        }
    }

    @Test
    fun subscriptionOwnershipIsIndependentOfNodeNames() {
        val a = Source("https://a.example/sub", 10)
        val b = Source("https://b.example/sub", 20)
        val data =
            Profile()
                .merge(Import.parse(sample, a))
                .merge(Import.parse(sample, b))
                .merge(Import.parse(sample))
        assertEquals(3, data.nodes.map { it.id }.toSet().size)
        val renamed = data.merge(Import.parse(sample.substringBefore('#') + "#new", a))
        assertEquals("new", renamed.current?.name)
        val removed = Profile.decode(renamed.without(b.id).encode())
        assertEquals(listOf(a), removed.sources)
        assertEquals(2, removed.nodes.size)
    }

    @Test
    fun yamlRejectsAliasesAndDuplicateKeys() {
        val entry =
            "{name: test, type: ss, server: 127.0.0.1, port: 9000, cipher: aes-128-gcm, password: pass}"
        assertThrows(Exception::class.java) { Import.parse("proxies: [&n $entry, *n]") }
        assertThrows(Exception::class.java) {
            Import.parse("proxies: [" + entry.replace("name:", "name: A, name:") + "]")
        }
    }

    @Test
    fun appRulesAndDnsFollowModes() {
        val data =
            profile
                .copy(ipv6 = true, fakeIp = true, allowOnly = true, apps = setOf("org.example.app"))
                .save(Rule(Match.APP, "org.example.app", DIRECT))
        assertEquals(data.encode(), Profile.decode(data.encode()).encode())
        val config = JSONObject(Compiler.build(data, File(".")))
        assertEquals(
            "org.example.app",
            config
                .getJSONObject("route")
                .getJSONArray("rules")
                .getJSONObject(2)
                .getString("package_name"),
        )
        assertEquals("gvisor", config.getJSONArray("inbounds").getJSONObject(0).getString("stack"))
        val direct =
            JSONObject(Compiler.build(data.copy(mode = Mode.DIRECT), File(".")))
                .getJSONObject("dns")
        assertEquals("local-doh", direct.getString("final"))
        assertEquals(2, direct.getJSONArray("servers").length())
        assertEquals(0, direct.getJSONArray("rules").length())
    }

    @Test
    fun compilerOrdersRulesAndGlobalModes() {
        val dir = File("src/main/assets")
        val p =
            profile
                .copy(ipv6 = true, fakeIp = true, ads = true, selected = AUTO)
                .save(Rule(Match.SUFFIX, "example.org", BLOCK))
                .save(Rule(Match.CIDR, "198.51.100.0/24", DIRECT))
        for (mode in Mode.entries) {
            val config = Compiler.build(p.copy(mode = mode), dir)
            val route = JSONObject(config).getJSONObject("route")
            val rules = route.getJSONArray("rules")
            assertEquals(if (mode == Mode.DIRECT) DIRECT else PROXY, route.getString("final"))
            if (mode == Mode.RULE) {
                assertEquals(DIRECT, rules.getJSONObject(2).getString("outbound"))
                assertEquals(BLOCK, rules.getJSONObject(3).getString("outbound"))
                assertEquals(
                    "reject",
                    JSONObject(config)
                        .getJSONObject("dns")
                        .getJSONArray("rules")
                        .getJSONObject(0)
                        .getString("action"),
                )
            } else assertEquals(2, rules.length())
            File("build/test-config/$mode.json").also {
                it.parentFile!!.mkdirs()
                it.writeText(config)
            }
        }
    }
}
