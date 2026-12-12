package app.tunnelight.data

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal fun List<Node>.forSource(source: String): List<Node> =
    if (source.isEmpty()) this else filter { it.origin == source }

internal object TcpProbe {
    private const val WORKERS = 8
    private const val TIMEOUT_MS = 3000

    // A resolver may still be blocked when the user cancels and starts another test.
    // Share the cap across runs so repeated taps cannot create more blocking calls.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(WORKERS)

    suspend fun run(
        nodes: List<Node>,
        measure: suspend (Node) -> Int = ::connect,
        onBatch: (Map<String, Int>) -> Unit,
    ) = coroutineScope {
        val index = AtomicInteger()
        val results = Channel<Pair<String, Int>>(128)
        repeat(minOf(WORKERS, nodes.size)) {
            launch(io) {
                while (isActive) {
                    val node = nodes.getOrNull(index.getAndIncrement()) ?: break
                    results.send(node.id to measure(node))
                }
            }
        }

        // Publish the first completed node immediately, then coalesce subsequent UI updates.
        var remaining = nodes.size
        while (remaining > 0) {
            val batch = mutableMapOf<String, Int>()
            var result = results.receive()
            while (true) {
                batch[result.first] = result.second
                remaining--
                result = results.tryReceive().getOrNull() ?: break
            }
            ensureActive()
            onBatch(batch)
            if (remaining > 0) delay(100)
        }
    }

    private suspend fun connect(node: Node): Int = suspendCancellableCoroutine { continuation ->
        val elapsed =
            runCatching {
                    val start = System.nanoTime()
                    Socket().use { socket ->
                        continuation.invokeOnCancellation { runCatching { socket.close() } }
                        val address = InetSocketAddress(node.host, node.port)
                        if (continuation.isActive) socket.connect(address, TIMEOUT_MS)
                    }
                    ((System.nanoTime() - start) / 1_000_000).toInt().coerceAtLeast(1)
                }
                .getOrDefault(-1)
        continuation.resume(elapsed)
    }
}
