package app.tunnelight.data

import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class SelectionTest {
    private val base =
        Profile()
            .merge(
                Import.parse(
                    (1..3).joinToString("\n") {
                        "trojan://test-password@host$it.example:443#Node$it"
                    }
                )
            )
            .copy(revision = 7)
    private val second = base.copy(selected = base.nodes[1].id, revision = 8)
    private val third = second.copy(selected = base.nodes[2].id, revision = 9)

    @Test
    fun latestSelectionAppliesAfterColdStartAndToLiveProfile() {
        val update = checkNotNull(Selection.between(second, third, "snapshot-A"))
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val bytes = Crypto.seal(update.encode(), key)
        assertTrue(bytes.size < 180)
        assertFalse(update.encode().contains("test-password"))
        val restored = Selection.decode(Crypto.open(bytes, key))
        val cold = Profile.decode(base.encode())
        assertEquals(third.encode(), restored.applyTo(cold, "snapshot-A").encode())
        val hot = restored.applyTo(second, "snapshot-A")
        assertEquals(third, hot)
        assertSame(second.nodes, hot.nodes)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { Crypto.open(bytes, key) }
    }

    @Test
    fun staleSelectionCannotOverrideNewSnapshotOrNewerSelection() {
        val stale = checkNotNull(Selection.between(base, second, "snapshot-A"))
        assertSame(base, stale.applyTo(base, "snapshot-B"))
        assertSame(third, stale.applyTo(third, "snapshot-A"))
        assertThrows(IllegalArgumentException::class.java) {
            stale.copy(selected = "missing").applyTo(base, "snapshot-A")
        }
    }

    @Test
    fun onlyAnOrdinaryNodeSwitchIsIncremental() {
        assertNotNull(Selection.between(base, second, "snapshot-A"))
        assertNull(Selection.between(base.copy(selected = AUTO), second, "snapshot-A"))
        assertNull(Selection.between(base, second.copy(selected = AUTO), "snapshot-A"))
        assertNull(Selection.between(base, second.copy(ads = true), "snapshot-A"))
        assertNull(Selection.between(base, second.copy(mode = Mode.GLOBAL), "snapshot-A"))
        assertNull(Selection.between(base, second.copy(selected = "missing"), "snapshot-A"))
        assertNull(Selection.between(base, third, "snapshot-A"))
        val rule = Rule(Match.EXACT, "example.org", DIRECT)
        assertNull(Selection.between(base, second.save(rule), "snapshot-A"))
    }
}
