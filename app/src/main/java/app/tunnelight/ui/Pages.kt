package app.tunnelight.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
    enabled: Boolean = true,
    update: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = update),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            if (description.isNotBlank()) Caption(description)
        }
        Switch(checked = value, onCheckedChange = null, enabled = enabled)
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
private fun SubscriptionCard(
    group: NodeGroup,
    current: Node?,
    expanded: Boolean,
    vm: LightModel,
    toggle: () -> Unit,
) {
    val src = group.source
    val count = group.nodes.size
    val action = if (expanded) "收起节点" else "查看节点"
    Panel(padding = 14) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .clickable(role = Role.Button, onClickLabel = action, onClick = toggle),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    group.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val update = src?.let { " · " + clock(it.updated, "MM-dd HH:mm") + " 更新" }.orEmpty()
                Caption("$count 个节点$update")
            }
            Text(action, fontSize = 14.sp, color = colors.primary, fontWeight = FontWeight.Medium)
            Glyph(if (expanded) 10 else 9, color = colors.primary, edge = 18)
        }
        if (current != null && !expanded) {
            Text(
                "主节点 · ${current.name}",
                fontSize = 14.sp,
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (src != null && src.total > 0 && src.used >= 0) {
            LinearProgressIndicator(
                progress = { (src.used.toFloat() / src.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(5.dp),
            )
        }
        if (src != null) {
            val usage = buildList {
                if (src.used >= 0) add("已用 " + bytes(src.used))
                if (src.total > 0) add("共 " + bytes(src.total))
                if (src.expires > 0) add(clock(src.expires * 1000L, "yyyy-MM-dd") + " 到期")
            }
            if (usage.isNotEmpty()) Caption(usage.joinToString(" · "))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (count > 0) {
                TextButton(
                    enabled = !vm.busy,
                    onClick = { vm.sheet = Sheet.Nodes(group.id, scoped = true) },
                ) {
                    Text("搜索与测速")
                }
            }
            if (src != null) {
                TextButton(
                    enabled = !vm.busy,
                    onClick = {
                        vm.preview(src.url, refresh = true, requestSingBox = src.requestSingBox)
                    },
                ) {
                    Text("刷新订阅")
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(enabled = !vm.busy, onClick = { vm.sheet = Sheet.Remove(group.id) }) {
                Text("移除", color = colors.error)
            }
        }
        if (expanded && count == 0) Caption("暂无可用节点，请刷新订阅。")
    }
}

@Composable
internal fun Preferences(vm: LightModel, modifier: Modifier, alerts: () -> Unit) {
    val context = LocalContext.current
    val p = vm.profile
    val groups = rememberNodeGroups(p)
    val current = rememberCurrentNode(p)
    val listState = rememberLazyListState()
    val groupIds = remember(groups) { groups.map { it.id } }
    var expanded by rememberSaveable(groupIds) { mutableStateOf<String?>(null) }
    BackHandler(expanded != null && vm.sheet == null) {
        listState.requestScrollToItem(groupIds.indexOf(expanded).coerceAtLeast(0))
        expanded = null
    }
    val delays = if (expanded == null) emptyMap() else nodeDelays(vm)
    LazyColumn(
        modifier,
        state = listState,
        contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (groups.isEmpty())
            item { Panel { Entry("添加节点或订阅", "支持扫码和粘贴导入") { vm.sheet = Sheet.Add } } }
        for ((index, group) in groups.withIndex()) {
            val open = expanded == group.id
            item(key = group.id, contentType = "subscription") {
                SubscriptionCard(group, current?.takeIf { it.origin == group.id }, open, vm) {
                    expanded = if (open) null else group.id
                    // Earlier rows disappear when another group opens. Target the
                    // header's index in the next layout, not its old screen position.
                    listState.requestScrollToItem(index)
                }
            }
            if (open) {
                items(group.nodes, key = { it.id }, contentType = { "node" }) { node ->
                    NodeChoice(node, node.id == p.selected, delays[node.id], !vm.busy) {
                        vm.selectNode(node.id)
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
