package app.tunnelight.ui

import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.tunnelight.LightModel
import app.tunnelight.Sheet
import app.tunnelight.data.*
import app.tunnelight.vpn.Stage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SheetContent(vm: LightModel, sheet: Sheet, scan: () -> Unit, file: (Boolean) -> Unit) {
    val p = vm.profile
    val title =
        when (sheet) {
            Sheet.Add -> "导入节点"
            is Sheet.Preview -> "确认导入"
            Sheet.Nodes -> "选择主节点"
            is Sheet.Edit -> if (sheet.index >= 0) "修改分流规则" else "添加分流规则"
            Sheet.Apps -> "分应用代理"
            is Sheet.Remove -> "移除节点"
            is Sheet.Backup -> if (sheet.export) "导出加密备份" else "恢复加密备份"
            is Sheet.Restore -> "确认恢复"
        }
    Column(
        Modifier.fillMaxWidth()
            .imePadding()
            .padding(horizontal = 18.dp)
            .padding(top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.width(40.dp)
                .height(4.dp)
                .align(Alignment.CenterHorizontally)
                .background(colors.outlineVariant, RoundedCornerShape(4.dp))
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            IconButton(
                onClick = vm::close,
                modifier = Modifier.semantics { contentDescription = "关闭" },
            ) {
                Glyph(8)
            }
        }
        when (sheet) {
            Sheet.Nodes -> Picker(vm, p)
            Sheet.Apps -> AppSelection(vm, p)
            else ->
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (sheet) {
                        Sheet.Add -> {
                            val context = LocalContext.current
                            Caption("粘贴单节点链接、HTTPS 订阅地址、Base64 或 Clash YAML。只导入节点，保留本地规则。")
                            OutlinedTextField(
                                vm.pendingInput,
                                {
                                    vm.pendingInput = it
                                    vm.importError = ""
                                },
                                Modifier.fillMaxWidth(),
                                label = { Text("节点或订阅") },
                                minLines = 3,
                                maxLines = 5,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            )
                            Row {
                                TextButton(
                                    onClick = {
                                        val clip =
                                            context
                                                .getSystemService(ClipboardManager::class.java)
                                                .primaryClip
                                        val text =
                                            if (clip != null && clip.itemCount > 0)
                                                clip.getItemAt(0).text?.toString()
                                            else null
                                        if (text.isNullOrBlank()) vm.importError = "剪贴板中没有文本"
                                        else {
                                            vm.pendingInput = text
                                            vm.importError = ""
                                        }
                                    }
                                ) {
                                    Text("从剪贴板粘贴")
                                }
                                TextButton(onClick = scan) { Text("扫描二维码") }
                            }
                            if (vm.importError.isNotBlank()) Hint(vm.importError)
                            Primary(
                                if (vm.busy) "正在校验…" else "校验并预览",
                                !vm.busy && vm.pendingInput.isNotBlank(),
                            ) {
                                vm.preview(vm.pendingInput)
                            }
                        }
                        is Sheet.Preview -> {
                            val batch = sheet.batch
                            val lost = sheet.lostBindings
                            Caption(
                                (batch.source?.title ?: "本地导入") + " · " + batch.nodes.size + " 个节点"
                            )
                            if (batch.skipped > 0) Hint("已跳过 " + batch.skipped + " 条不支持或无效的记录")
                            if (lost > 0) Hint("$lost 条规则绑定的节点将被移除，改用默认代理")
                            batch.nodes.take(6).forEach {
                                Text(
                                    it.name + " · " + it.protocol.uppercase(),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (batch.nodes.size > 6)
                                Caption("其余 " + (batch.nodes.size - 6) + " 个节点可在节点列表中查看")
                            if (batch.source != null) Caption("确认后会替换同一订阅的节点。本地规则不变。")
                            Primary("确认导入", !vm.busy) {
                                vm.close()
                                vm.tab = 0
                                vm.change(sheet.merged, "节点已导入", true)
                            }
                        }
                        is Sheet.Edit -> Editor(vm, sheet, p)
                        is Sheet.Remove -> {
                            val remaining = remember(p, sheet.origin) { p.without(sheet.origin) }
                            val leaving = p.nodes.size - remaining.nodes.size
                            val affected = remember(p, remaining) { p.countLostBindings(remaining) }
                            Hint(
                                "将移除 $leaving 个节点，影响 $affected 条规则。" +
                                    if (remaining.nodes.isEmpty()) "没有可用节点时将断开连接。"
                                    else "相关规则将回退到默认代理。"
                            )
                            Primary("确认移除") {
                                vm.close()
                                vm.change(remaining, "已移除节点", true)
                            }
                        }
                        is Sheet.Backup -> {
                            var pass by remember { mutableStateOf("") }
                            Caption(
                                if (sheet.export) "备份包含所有凭据，使用至少 8 位密码加密。请单独妥善保存密码。"
                                else "输入导出时设置的备份密码，然后选择文件。"
                            )
                            OutlinedTextField(
                                pass,
                                { pass = it },
                                Modifier.fillMaxWidth(),
                                label = { Text("备份密码") },
                                singleLine = true,
                                keyboardOptions =
                                    KeyboardOptions(keyboardType = KeyboardType.Password),
                                visualTransformation = PasswordVisualTransformation(),
                            )
                            Primary(if (sheet.export) "选择保存位置" else "选择备份文件", pass.length >= 8) {
                                vm.backupPass = pass
                                file(sheet.export)
                            }
                        }
                        is Sheet.Restore -> {
                            val snapshot = sheet.snapshot
                            Hint(
                                "将用备份中的 " +
                                    snapshot.nodes.size +
                                    " 个节点和 " +
                                    snapshot.rules.size +
                                    " 条规则替换本机配置。请只恢复自己的备份。"
                            )
                            Primary("确认恢复") {
                                vm.close()
                                vm.change(snapshot, "已恢复配置", true)
                            }
                        }
                        else -> Unit
                    }
                }
        }
    }
}

@Composable
private fun ColumnScope.Picker(vm: LightModel, p: Profile) {
    var source by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(false) }
    val up = vm.tunnel.stage == Stage.UP
    val delays = if (up) vm.tunnel.delays else vm.tcp
    val group = remember(p.nodes, source) { p.nodes.forSource(source) }
    DisposableEffect(vm, source, vm.tunnel.stage.active) { onDispose { vm.cancelTcpTest() } }
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val sources = linkedMapOf("" to "全部")
        if (p.nodes.any { it.origin == MANUAL_ORIGIN }) sources[MANUAL_ORIGIN] = "本地"
        p.sources.forEach { sources[it.id] = it.title }
        sources.forEach { (id, title) ->
            FilterChip(source == id, { source = id }, label = { Text(title) })
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { sort = !sort }) { Text(if (sort) "按原顺序" else "按延迟排序") }
        Spacer(Modifier.weight(1f))
        if (up) {
            TextButton(enabled = !vm.proxyTesting, onClick = vm::testProxy) {
                Text(if (vm.proxyTesting) "检测中…" else "代理测速")
            }
        } else if (vm.tcpTesting) {
            TextButton(onClick = vm::cancelTcpTest) { Text("取消测速") }
        } else {
            TextButton(
                enabled = !vm.tunnel.stage.active && group.isNotEmpty(),
                onClick = { vm.testTcp(source) },
            ) {
                Text("TCP 测速")
            }
        }
    }
    Caption(
        when {
            up -> "经代理发起请求。未返回结果的节点显示未测速。"
            vm.tcpTesting -> "已检测 ${group.count { it.id in delays }} / ${group.size} 个节点，关闭列表将停止测速。"
            else -> "仅测当前分组的 TCP 握手时间，无法验证代理是否可用。"
        }
    )
    val nodes =
        remember(group, sort, delays) {
            if (sort) group.sortedBy { delays[it.id]?.takeIf { ms -> ms > 0 } ?: Int.MAX_VALUE }
            else group
        }
    LazyColumn(
        Modifier.weight(1f, fill = false),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Choice(p.selected == AUTO, "自动选择低延迟节点", "所有订阅 · 每 10 分钟检查", null) {
                vm.close()
                vm.change(p.copy(selected = AUTO), "已选择自动模式")
            }
        }
        items(nodes, key = { it.id }) { node ->
            Choice(p.selected == node.id, node.name, node.protocol.uppercase(), delays[node.id]) {
                vm.close()
                if (node.id != p.selected) vm.change(p.copy(selected = node.id), "主节点已保存")
            }
        }
    }
}

@Composable
private fun Choice(
    selected: Boolean,
    name: String,
    detail: String,
    delay: Int?,
    click: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) colors.primaryContainer else colors.background, shape)
            .border(1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
            .clickable(onClick = click)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                (if (selected) "✓  " else "") + name,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Caption(detail)
        }
        DelayBadge(delay)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(vm: LightModel, edit: Sheet.Edit, p: Profile) {
    var match by remember { mutableStateOf(edit.rule.type) }
    var value by remember { mutableStateOf(edit.rule.value) }
    var target by remember { mutableStateOf(edit.rule.target) }
    var error by remember { mutableStateOf("") }
    val normalized = runCatching { match.normalize(value) }.getOrNull()
    val existing = p.rules.indexOfFirst { it.type == match && it.value == normalized }
    val collision = existing >= 0 && existing != edit.index
    if (p.mode != Mode.RULE) Hint("当前为全局模式，切回规则分流后生效。")
    Caption("匹配方式")
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Match.entries.forEach { type ->
            FilterChip(
                match == type,
                {
                    match = type
                    error = ""
                },
                label = { Text(type.title) },
            )
        }
    }
    OutlinedTextField(
        value,
        {
            value = it
            error = ""
        },
        Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(match.title) },
        supportingText = {
            Caption(
                when (match) {
                    Match.EXACT -> "只影响当前域名"
                    Match.SUFFIX -> "匹配填写的域名及其全部子域名"
                    Match.KEYWORD -> "匹配含有指定关键词的域名"
                    Match.CIDR -> "例如 192.0.2.0/24 或单个 IP"
                    Match.APP -> "例如 com.example.app，已绕过的应用不进入隧道"
                }
            )
        },
    )
    Caption("流量去向")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { (key, title) ->
            FilterChip(target == key, { target = key }, label = { Text(title) })
        }
    }
    if (p.nodes.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        var query by remember { mutableStateOf("") }
        Entry(if (target in actions) "指定节点" else p.label(target), if (open) "收起列表" else "选择具体出口") {
            open = !open
        }
        if (open) {
            OutlinedTextField(
                query,
                { query = it },
                Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("查找节点") },
            )
            LazyColumn(Modifier.heightIn(max = 196.dp)) {
                items(p.nodes.filter { it.name.contains(query, true) }, key = { it.id }) { n ->
                    Entry(n.name, n.protocol.uppercase()) {
                        target = n.id
                        open = false
                    }
                }
            }
        }
    }
    if (collision)
        Hint(
            if (edit.index >= 0) "其他规则已使用这个条件，请修改匹配内容。"
            else "已有相同条件的规则，当前去向为 " + p.label(p.rules[existing].target) + "。保存会更新原规则。"
        )
    if (error.isNotEmpty()) Hint(error)
    Primary(if (collision) "更新已有规则" else "保存规则", !vm.busy && !(collision && edit.index >= 0)) {
        if (normalized == null) error = "请输入有效的" + match.title
        else {
            val next = p.save(Rule(match, normalized, target), edit.index)
            vm.close()
            vm.change(next, "规则已保存", true)
        }
    }
    if (edit.index >= 0)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(
                onClick = {
                    val next = p.rules.toMutableList().also { it.removeAt(edit.index) }
                    vm.close()
                    vm.change(p.copy(rules = next), "规则已删除", true)
                }
            ) {
                Text("删除规则", color = colors.error)
            }
            if (edit.index > 0)
                TextButton(
                    onClick = {
                        val next =
                            p.rules.toMutableList().also { it.add(0, it.removeAt(edit.index)) }
                        vm.close()
                        vm.change(p.copy(rules = next), "已移至最前", true)
                    }
                ) {
                    Text("移至最前")
                }
        }
}

@Composable
private fun ColumnScope.AppSelection(vm: LightModel, p: Profile) {
    val context = LocalContext.current
    var only by remember { mutableStateOf(p.allowOnly) }
    var selected by remember { mutableStateOf(p.apps) }
    var query by remember { mutableStateOf("") }
    var system by remember { mutableStateOf(false) }
    val apps by
        produceState<List<Triple<String, String, Boolean>>?>(null) {
            value =
                withContext(Dispatchers.IO) {
                    val pm = context.packageManager
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    pm.queryIntentActivities(intent, 0)
                        .map { it.activityInfo.applicationInfo }
                        .filter { it.packageName != context.packageName }
                        .distinctBy { it.packageName }
                        .map {
                            Triple(
                                it.packageName,
                                it.loadLabel(pm).toString(),
                                it.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                            )
                        }
                        .sortedBy { it.second }
                }
        }
    Segment(listOf("绕过选定应用", "仅代理选定应用"), if (only) 1 else 0) { only = it == 1 }
    Caption("已选 " + selected.size + " 个应用。保存后会重建隧道，现有连接可能中断。")
    OutlinedTextField(
        query,
        { query = it },
        Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("搜索应用名或包名") },
    )
    Toggle("显示系统应用", system) { system = it }
    val listed =
        apps.orEmpty().filter { (pkg, title, isSystem) ->
            (system || !isSystem || pkg in selected) &&
                (title.contains(query, true) || pkg.contains(query, true))
        }
    LazyColumn(Modifier.weight(1f, fill = false)) {
        if (listed.isEmpty()) item { Caption(if (apps == null) "正在加载…" else "暂无匹配应用，可开启显示系统应用") }
        items(listed, key = { it.first }) { (pkg, title, _) ->
            Toggle(title, pkg in selected, pkg) { on ->
                selected = if (on) selected + pkg else selected - pkg
            }
        }
    }
    Primary("保存选择", !only || selected.isNotEmpty()) {
        vm.close()
        vm.change(p.copy(allowOnly = only, apps = selected), "应用名单已保存", true)
    }
}
