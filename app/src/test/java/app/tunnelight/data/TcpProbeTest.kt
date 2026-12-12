package app.tunnelight.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TcpProbeTest {
    private fun nodes(count: Int) =
        List(count) { i ->
            Node("id$i", "Test $i", "group${i % 2}", "127.0.0.1", i + 1, "test", "{}")
        }

    @Test
    fun selectedGroupReturnsResultsBeforeSlowNodesFinish() = runBlocking {
        val all = nodes(6)
        assertSame(all, all.forSource(""))
        val selected = all.forSource("group1")
        assertEquals(listOf("id1", "id3", "id5"), selected.map { it.id })
        val allowSlow = CompletableDeferred<Unit>()
        val batches = mutableListOf<Map<String, Int>>()
        withTimeout(5000) {
            TcpProbe.run(
                selected,
                measure = {
                    if (it.id != "id1") allowSlow.await()
                    if (it.id == "id3") -1 else it.port
                },
            ) { batch ->
                batches.add(batch)
                allowSlow.complete(Unit)
            }
        }
        assertEquals(mapOf("id1" to 2), batches.first())
        assertEquals(mapOf("id1" to 2, "id3" to -1, "id5" to 6), batches.reduce { a, b -> a + b })
    }

    @Test
    fun cancellationStopsAllWorkersAndDoesNotStartQueuedNodes() = runBlocking {
        val started = AtomicInteger()
        val closed = AtomicInteger()
        val full = CompletableDeferred<Unit>()
        val job = launch {
            TcpProbe.run(
                nodes(MAX_NODES),
                measure = {
                    try {
                        if (started.incrementAndGet() == 8) full.complete(Unit)
                        awaitCancellation()
                    } finally {
                        closed.incrementAndGet()
                    }
                },
            ) { fail("No measurements completed") }
        }
        withTimeout(5000) {
            full.await()
            job.cancelAndJoin()
        }
        assertEquals(8, started.get())
        assertEquals(8, closed.get())
    }
}
