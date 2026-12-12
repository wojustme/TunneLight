package app.tunnelight.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.tunnelight.BuildConfig
import app.tunnelight.LightModel
import app.tunnelight.Sheet
import app.tunnelight.data.*
import app.tunnelight.vpn.Stage

@Composable
internal fun Toggle(
    label: String,
    value: Boolean,
    description: String = "",
    update: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value, role = Role.Switch, onValueChange = update),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            if (description.isNotBlank()) Caption(description)
        }
        Switch(checked = value, onCheckedChange = null)
    }
}

@Composable
internal fun Entry(label: String, description: String = "", click: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = click),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (description.isNotBlank()) Caption(description)
        }
        Glyph(5, edge = 17)
    }
}

@Composable
internal fun Rules(vm: LightModel, modifier: Modifier) {
    val p = vm.profile
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (p.mode != Mode.RULE) item { Hint("全局模式下分流规则已暂停。回到连接页切换至规则分流后生效。") }
        item {
            Panel {
                Caption("内置预设")
                Toggle("绕过局域网与私有地址", p.lan) { vm.change(p.copy(lan = it)) }
                Toggle("绕过中国大陆域名与 IP", p.china) { vm.change(p.copy(china = it)) }
                Toggle("拦截常见广告域名", p.ads) { vm.change(p.copy(ads = it)) }
            }
        }
        item {
            Panel {
                val mode = if (p.allowOnly) "仅代理" else "绕过"
                Entry("分应用代理", "$mode " + p.apps.size + " 个应用 · 系统级筛选") { vm.sheet = Sheet.Apps }
            }
        }
        item { Caption("自定义规则 (" + p.rules.size + ") · 从上到下匹配，优先于预设") }
        if (p.rules.isEmpty())
            item {
                Panel {
                    Entry("添加第一条规则", "也可以从诊断记录直接添加") {
                        vm.sheet = Sheet.Edit(Rule(Match.EXACT, "", PROXY))
                    }
                }
            }
        itemsIndexed(p.rules) { i, r ->
            val missing = r.target !in actions && p.nodes.none { it.id == r.target }
            Panel(padding = 14, onClick = { vm.sheet = Sheet.Edit(r, i) }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            r.value,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Caption(r.type.title)
                    }
                    Badge(if (missing) "默认代理" else p.label(r.target))
                }
                if (missing) Hint("原节点已移除，已回退到默认代理")
            }
        }
    }
}

@Composable
internal fun ActivityList(vm: LightModel, modifier: Modifier) {
    var filter by remember { mutableIntStateOf(0) }
    val rows =
        vm.tunnel.history.filter {
            when (filter) {
                1 -> it.target.isNotBlank() && it.target != DIRECT && it.target != BLOCK
                2 -> it.target == DIRECT
                3 -> it.target == BLOCK
                else -> true
            }
        }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(padding = 6) { Segment(listOf("全部", "代理", "直连", "拦截"), filter) { filter = it } }
        Caption("仅保留最近 60 条连接记录。点按可创建规则，历史出口保持不变。")
        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            if (rows.isEmpty())
                item {
                    Panel {
                        Text("暂无匹配记录", fontWeight = FontWeight.SemiBold)
                        Caption(
                            if (vm.tunnel.stage == Stage.UP) "尝试打开其他应用后返回。这里只显示内核报告的连接。"
                            else "连接后可以查看请求的实际出口。"
                        )
                    }
                }
            items(rows, key = { it.id }) { r ->
                Panel(
                    padding = 14,
                    onClick = {
                        val type = if (isIp(r.host)) Match.CIDR else Match.EXACT
                        val value = runCatching { type.normalize(r.host) }.getOrDefault(r.host)
                        val idx =
                            vm.profile.rules.indexOfFirst { it.type == type && it.value == value }
                        val rule =
                            vm.profile.rules.getOrNull(idx)
                                ?: Rule(type, value, if (r.target == DIRECT) PROXY else DIRECT)
                        vm.sheet = Sheet.Edit(rule, idx)
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            r.host,
                            Modifier.weight(1f),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Badge(r.label)
                    }
                    Caption(clock(r.time) + " · " + r.app)
                    Caption(r.reason)
                }
            }
        }
    }
}

@Composable
internal fun Preferences(vm: LightModel, modifier: Modifier, alerts: () -> Unit) {
    val context = LocalContext.current
    val p = vm.profile
    val nodeCounts = remember(p.nodes) { p.nodes.groupingBy { it.origin }.eachCount() }
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val manual = nodeCounts[MANUAL_ORIGIN] ?: 0
        if (p.nodes.isEmpty())
            item { Panel { Entry("添加节点或订阅", "支持扫码和粘贴导入") { vm.sheet = Sheet.Add } } }
        if (manual > 0)
            item {
                Panel {
                    Entry("本地导入 · $manual 个节点", "查看列表和测速") { vm.sheet = Sheet.Nodes }
                    TextButton(onClick = { vm.sheet = Sheet.Remove(MANUAL_ORIGIN) }) {
                        Text("移除本地节点", color = colors.error)
                    }
                }
            }
        items(p.sources, key = { it.id }) { src ->
            Panel {
                Text(src.title, fontWeight = FontWeight.Bold)
                val count = nodeCounts[src.id] ?: 0
                Caption("$count 个节点 · 更新于 " + clock(src.updated, "MM-dd HH:mm"))
                if (src.total > 0 && src.used >= 0) {
                    LinearProgressIndicator(
                        progress = { (src.used.toFloat() / src.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                    )
                }
                Caption("已用 " + bytes(src.used) + " / " + bytes(src.total))
                Caption(
                    "到期日 " +
                        if (src.expires > 0) clock(src.expires * 1000L, "yyyy-MM-dd") else "未提供"
                )
                Row {
                    TextButton(enabled = !vm.busy, onClick = { vm.preview(src.url, true) }) {
                        Text("刷新订阅")
                    }
                    TextButton(onClick = { vm.sheet = Sheet.Remove(src.id) }) {
                        Text("移除", color = colors.error)
                    }
                }
            }
        }
        item {
            Panel {
                Caption("网络设置")
                Toggle("FakeIP", p.fakeIp, "为部分代理域名返回虚拟地址") { vm.change(p.copy(fakeIp = it)) }
                Toggle("IPv6", p.ipv6, "同时接管 IPv6 流量") { vm.change(p.copy(ipv6 = it)) }
                Caption("国内 DNS 使用阿里 DoH，远程 DNS 经过主节点访问 Cloudflare DoH。")
            }
        }
        item {
            Panel {
                Caption("系统集成")
                Entry("连接通知", "通知栏可快速断开") { alerts() }
                Entry("电池与后台运行", "查看系统电池优化设置") {
                    runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            )
                        }
                        .onFailure { vm.tell("请在系统设置中查看电池优化") }
                }
            }
        }
        item {
            Panel {
                Caption("本地数据")
                Entry("导出加密备份", "包含节点和订阅凭据") { vm.sheet = Sheet.Backup(true) }
                Entry("恢复加密备份") { vm.sheet = Sheet.Backup(false) }
                HorizontalDivider(color = colors.outlineVariant)
                Caption("TunneLight ${BuildConfig.VERSION_NAME} · arm64 · GPLv3")
            }
        }
    }
}
