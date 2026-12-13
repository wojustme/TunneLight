package app.tunnelight.data

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TrojanImportTest {
    private val first = "trojan://raw+password@192.0.2.10:443?peer=edge.example#香港 01"
    private val second =
        "trojan://p%40ss%3A%2B%25%2F@b.example:8443?sni=tls.example&peer=other.example#Test%2002"

    @Test
    fun plainAndWrappedBase64AcceptBomAndCrLf() {
        val text = "\uFEFF$first\r\n\r\n$second\r\n"
        val standard = Base64.getEncoder().encodeToString(text.toByteArray())
        val urlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
        for (input in listOf(text, "\uFEFF" + standard.chunked(64).joinToString("\r\n"), urlSafe)) {
            val batch = Import.parse(input)
            assertEquals(listOf("香港 01", "Test 02"), batch.nodes.map { it.name })
            assertEquals(0, batch.skipped)
        }
    }

    @Test
    fun passwordsDecodeOnceAndExplicitSniTakesPriorityOverPeer() {
        val nodes = Import.parse("$first\n$second").nodes
        val (a, b) = nodes.map { JSONObject(it.outbound) }
        assertEquals("raw+password", a.getString("password"))
        assertEquals("p@ss:+%/", b.getString("password"))
        assertEquals("edge.example", a.getJSONObject("tls").getString("server_name"))
        assertEquals("tls.example", b.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun literalPercentInNameDoesNotDiscardNode() {
        val batch = Import.parse("trojan://bad@host.example:0\ntrojan://pw@host.example:443#剩余 80%")
        assertEquals("剩余 80%", batch.nodes.single().name)
        assertEquals(1, batch.skipped)
    }

    @Test
    fun subscriptionCannotDisableCertificateChecks() {
        val batch = Import.parse("$first\ntrojan://pw@host.example:443?insecure=1")
        assertTrue(batch.nodes.any { it.host == "192.0.2.10" })
        for (node in batch.nodes) {
            val tls = JSONObject(node.outbound).getJSONObject("tls")
            assertTrue(tls.getBoolean("enabled"))
            assertFalse(tls.optBoolean("insecure"))
        }
    }
}
