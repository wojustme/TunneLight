package app.tunnelight.data

internal class NodeGroup(val title: String, val source: Source?, val nodes: List<Node>) {
    val id = source?.id ?: MANUAL_ORIGIN
}

// Group by the exact source ID. A host can serve more than one subscription,
// and neither its path nor its query string belongs in a display label.
internal fun Profile.nodeGroups(): List<NodeGroup> {
    val byOrigin = nodes.groupBy(Node::origin)
    val counts = sources.groupingBy { it.title.lowercase() }.eachCount()
    val indices = mutableMapOf<String, Int>()
    return buildList {
        for (source in sources) {
            val title = source.title
            val host = title.lowercase()
            val label =
                if (counts[host] == 1) title
                else {
                    val number = (indices[host] ?: 0) + 1
                    indices[host] = number
                    "$title · $number"
                }
            add(NodeGroup(label, source, byOrigin[source.id].orEmpty()))
        }
        byOrigin[MANUAL_ORIGIN]?.let { add(NodeGroup("本地导入", null, it)) }
    }
}

internal fun List<Node>.matchingNodes(query: String): List<Node> {
    val term = query.trim()
    if (term.isEmpty()) return this
    return filter { it.name.contains(term, true) || it.protocol.contains(term, true) }
}
