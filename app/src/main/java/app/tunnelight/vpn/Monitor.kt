package app.tunnelight.vpn

import android.os.Bundle
import app.tunnelight.data.*
import io.nekohasekai.libbox.*

enum class Stage(val label: String) {
    IDLE("未连接"),
    STARTING("正在连接"),
    UP("隧道已建立"),
    CHANGING("正在应用"),
    RECOVERING("正在恢复网络"),
    STOPPING("正在断开"),
    FAILED("连接失败");

    val active
        get() = this != IDLE && this != FAILED
}

data class RequestRow(
    val id: String,
    val host: String,
    val app: String,
    val target: String,
    val label: String,
    val reason: String,
    val time: Long,
) {
    fun pack() =
        Bundle().apply {
            putStringArray("row", arrayOf(id, host, app, target, label, reason))
            putLong("time", time)
        }

    companion object {
        fun unpack(b: Bundle): RequestRow {
            val r = b.getStringArray("row")!!
            return RequestRow(r[0], r[1], r[2], r[3], r[4], r[5], b.getLong("time"))
        }
    }
}

data class Tunnel(
    val stage: Stage = Stage.IDLE,
    val revision: Long = 0,
    val since: Long = 0,
    val error: String = "",
    val down: Long = 0,
    val up: Long = 0,
    val total: Long = 0,
    val delays: Map<String, Int> = emptyMap(),
    val history: List<RequestRow> = emptyList(),
    val lastProbe: Long = 0,
) {
    // REGISTER always gets a full snapshot. Subsequent updates on the same
    // Messenger omit unchanged lists; an explicitly empty list means clear.
    fun bundle(previous: Tunnel?) =
        Bundle().apply {
            putString("stage", stage.name)
            putLong("revision", revision)
            putLong("since", since)
            putLong("lastProbe", lastProbe)
            putString("error", error)
            putLongArray("rates", longArrayOf(down, up, total))
            if (delays !== previous?.delays)
                putBundle("delays", Bundle().apply { delays.forEach { (k, v) -> putInt(k, v) } })
            if (history !== previous?.history)
                putParcelableArrayList("history", ArrayList(history.map(RequestRow::pack)))
        }

    companion object {
        @Suppress("DEPRECATION")
        fun unpack(b: Bundle, previous: Tunnel): Tunnel {
            val d = b.getBundle("delays")
            val r = b.getLongArray("rates")!!
            return Tunnel(
                Stage.valueOf(b.getString("stage")!!),
                b.getLong("revision"),
                b.getLong("since"),
                b.getString("error").orEmpty(),
                r[0],
                r[1],
                r[2],
                d?.let { it.keySet().associateWith(it::getInt) } ?: previous.delays,
                b.getParcelableArrayList<Bundle>("history")?.map(RequestRow::unpack)
                    ?: previous.history,
                b.getLong("lastProbe"),
            )
        }
    }
}

// All callbacks cross from Go threads. Copy primitives immediately, then merge on the service
// queue.
internal class Monitor(
    private val profile: () -> Profile,
    private val update: ((Tunnel) -> Tunnel) -> Unit,
) : CommandClientHandler {
    // A node list change creates a new Monitor. Hot selector changes keep this index valid.
    private val labels by lazy { profile().nodes.associate { it.id to it.name } }
    private val client =
        Libbox.newCommandClient(
            this,
            CommandClientOptions().apply {
                addCommand(Libbox.CommandStatus)
                addCommand(Libbox.CommandConnections)
                addCommand(Libbox.CommandGroup)
                statusInterval = 1_000_000_000L
            },
        )

    fun start() = client.connect()

    fun stop() = client.disconnect()

    fun probe() = client.urlTest(PROXY)

    fun select(id: String) = client.selectOutbound(PROXY, id)

    override fun writeStatus(message: StatusMessage) {
        val down = message.downlink
        val up = message.uplink
        val total = message.downlinkTotal + message.uplinkTotal
        update { it.copy(down = down, up = up, total = total) }
    }

    override fun writeGroups(groups: OutboundGroupIterator) {
        val values = mutableMapOf<String, Int>()
        val selected = profile().selected
        var last = 0L
        while (groups.hasNext()) {
            val items = groups.next().items
            while (items.hasNext()) {
                val item = items.next()
                if (item.urlTestDelay > 0) {
                    values[item.tag] = item.urlTestDelay
                    if (item.tag == selected) last = item.urlTestTime * 1000L
                }
            }
        }
        update {
            it.copy(delays = values, lastProbe = if (profile().selected == selected) last else 0L)
        }
    }

    override fun writeConnectionEvents(events: ConnectionEvents) {
        val iterator = events.iterator()
        val rows = mutableListOf<RequestRow>()
        val p = profile()
        while (iterator.hasNext()) {
            val e = iterator.next()
            if (e.type.toLong() != Libbox.ConnectionEventNew) continue
            val c = e.connection ?: continue
            val host =
                c.domain.ifBlank {
                    c.destination.substringBeforeLast(':').removeSurrounding("[", "]")
                }
            if (host.isBlank() || c.protocol == "dns") continue
            val names = c.processInfo?.packageNames()
            val app = if (names != null && names.hasNext()) names.next() else c.network.uppercase()
            val target =
                when {
                    c.outboundType == BLOCK || c.outboundType == "reject" || c.outbound == BLOCK -> BLOCK
                    c.outboundType == DIRECT || c.outbound == DIRECT -> DIRECT
                    else -> c.outbound
                }
            val label =
                when {
                    target in actions || target == AUTO -> p.label(target)
                    else -> labels[target] ?: "未知出口"
                }
            val reason = c.rule.take(96).ifBlank { "默认出口" }
            rows +=
                RequestRow(
                    e.id,
                    host.take(253),
                    app.take(96),
                    target.take(40),
                    label,
                    reason,
                    c.createdAt,
                )
        }
        if (rows.isNotEmpty())
            update { state ->
                state.copy(
                    history =
                        (state.history + rows)
                            .distinctBy { it.id }
                            .sortedByDescending { it.time }
                            .take(60)
                )
            }
    }

    override fun connected() = Unit

    override fun disconnected(message: String?) = Unit

    override fun clearLogs() = Unit

    override fun writeLogs(messageList: LogIterator?) = Unit

    override fun setDefaultLogLevel(level: Int) = Unit

    override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) = Unit

    override fun updateClashMode(newMode: String?) = Unit

    override fun writeOutbounds(items: OutboundGroupItemIterator?) = Unit
}
