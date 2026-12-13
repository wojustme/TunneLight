package app.tunnelight.data

import org.junit.Assert.*
import org.junit.Test

class NodeGroupsTest {
    private val primary = Source("https://nodes.example/a?key=first", 1L)
    private val secondary = Source("https://nodes.example/b?key=second", 2L)
    private val link = "trojan://demo@edge.example:443#东京 JP"

    private fun fixture() =
        Profile()
            .merge(Import.parse(link, primary))
            .merge(Import.parse(link, secondary))
            .merge(Import.parse(link))

    @Test
    fun sameHostAndSameNodeStaySeparateWithoutShowingSubscriptionSecrets() {
        val groups = fixture().nodeGroups()
        assertEquals(
            listOf("nodes.example · 1", "nodes.example · 2", "本地导入"),
            groups.map { it.title },
        )
        assertEquals(listOf(primary.id, secondary.id, MANUAL_ORIGIN), groups.map { it.id })
        assertEquals(3, groups.map { it.nodes.single().id }.distinct().size)
        for (group in groups) {
            assertEquals(group.id, group.nodes.single().origin)
            assertEquals(group.nodes, fixture().nodes.forSource(group.id))
        }
    }

    @Test
    fun refreshKeepsGroupOrderAndSelectionInOtherSubscription() {
        val profile = fixture()
        val selected = profile.nodes.forSource(secondary.id).single()
        val update = Import.parse("trojan://demo@new.example:8443#新加坡", primary.copy(updated = 3L))
        val refreshed = profile.copy(selected = selected.id).merge(update)
        val groups = refreshed.nodeGroups()
        assertEquals(profile.sources.map { it.id }, refreshed.sources.map { it.id })
        assertEquals(3L, groups.first().source?.updated)
        assertEquals("新加坡", groups.first().nodes.single().name)
        assertEquals(selected, refreshed.current)
        assertEquals(selected, refreshed.without(primary.id).current)
        assertEquals("nodes.example", refreshed.without(primary.id).nodeGroups().first().title)
    }

    @Test
    fun refreshMatchesNameAndProtocolWithinSourceAfterPasswordRotation() {
        val profile = fixture()
        val update =
            Import.parse(
                """
                trojan://demo@new.example:443#新加坡
                vless://11111111-2222-3333-4444-555555555555@edge.example:443#东京 JP
                trojan://rotated@edge.example:443#东京 JP
                """.trimIndent(),
                primary,
            )
        assertEquals(3, update.nodes.size)
        assertNotEquals(profile.selected, update.nodes.last().id)
        assertEquals(update.nodes.last(), profile.merge(update).current)
    }

    @Test
    fun refreshFallsBackToFirstNodeOfSameSourceWhenSelectionDisappears() {
        val profile = fixture()
        val update =
            Import.parse(
                "trojan://demo@new.example:443#新加坡\ntrojan://demo@next.example:443#首尔",
                primary,
            )
        assertEquals(update.nodes.first(), profile.merge(update).current)
    }

    @Test
    fun refreshPrefersExistingIdAndPreservesAutomaticAndManualSelections() {
        val profile = fixture()
        val update = Import.parse("trojan://other@other.example:443#东京 JP\n$link", primary)
        assertEquals(profile.current, profile.merge(update).current)
        assertEquals(AUTO, profile.copy(selected = AUTO).merge(update).selected)
        val manual = profile.nodes.forSource(MANUAL_ORIGIN).single()
        assertEquals(manual, profile.copy(selected = manual.id).merge(update).current)
        val addition = Import.parse("trojan://demo@new.example:443#新加坡")
        assertEquals(profile.current, profile.merge(addition).current)
    }

    @Test
    fun searchesOnlyWithinSelectedGroupAndDoesNotSearchCredentials() {
        val group = fixture().nodeGroups().first()
        assertSame(group.nodes, group.nodes.matchingNodes(" "))
        for (term in listOf("东京", " jp ", "TroJan")) {
            assertEquals(group.nodes, group.nodes.matchingNodes(term))
        }
        for (term in listOf("demo", "key", "edge.example", "SG")) {
            assertTrue(group.nodes.matchingNodes(term).isEmpty())
        }
    }

    @Test
    fun allNodesRemainAccessibleBeyondPreviewAndEmptySourcesDoNotMix() {
        val nodes =
            List(MAX_NODES) { i ->
                Node("test-$i", "节点 $i", primary.id, "localhost", i + 1, "trojan", "{}")
            }
        val groups = Profile(nodes = nodes, sources = listOf(primary, secondary)).nodeGroups()
        assertEquals(MAX_NODES, groups.first().nodes.size)
        assertEquals(nodes.last(), groups.first().nodes.matchingNodes("节点 1499").single())
        assertTrue(groups.last().nodes.isEmpty())
    }
}
