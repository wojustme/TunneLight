package app.tunnelight.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.tunnelight.*
import app.tunnelight.data.*
import app.tunnelight.vpn.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private val day =
    lightColorScheme(
        primary = Color(0xFF04735D),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD9F8EE),
        secondary = Color(0xFF04735D),
        secondaryContainer = Color(0xFFD9F8EE),
        onSecondaryContainer = Color(0xFF00644E),
        outline = Color(0xFF708295),
        surfaceVariant = Color(0xFFE5ECF2),
        onPrimaryContainer = Color(0xFF00644E),
        background = Color(0xFFF6F8FA),
        surface = Color.White,
        onSurface = Color(0xFF0F172A),
        onBackground = Color(0xFF0F172A),
        onSurfaceVariant = Color(0xFF596C82),
        outlineVariant = Color(0xFFE2EAF0),
        surfaceContainer = Color(0xFFF6F8FA),
    )
private val night =
    darkColorScheme(
        primary = Color(0xFF5DE4BB),
        onPrimary = Color(0xFF003828),
        primaryContainer = Color(0xFF10473D),
        secondary = Color(0xFF5DE4BB),
        secondaryContainer = Color(0xFF10473D),
        onSecondaryContainer = Color(0xFF93F6D7),
        outline = Color(0xFF91A3B9),
        surfaceVariant = Color(0xFF35465C),
        onPrimaryContainer = Color(0xFF93F6D7),
        background = Color(0xFF0F172A),
        surface = Color(0xFF1E293B),
        onSurface = Color(0xFFF8FAFC),
        onBackground = Color(0xFFF8FAFC),
        onSurfaceVariant = Color(0xFFA5B7CE),
        outlineVariant = Color(0xFF35465C),
        surfaceContainer = Color(0xFF0F172A),
    )
internal val colors
    @Composable get() = MaterialTheme.colorScheme
private val titles = listOf("TunneLight", "分流规则", "分流诊断", "订阅与设置")
private val tabs = listOf("连接", "规则", "诊断", "设置")
private val paths =
    listOf(
        "M12 2v10 M6.3 5a9 9 0 1 0 11.4 0",
        "M4 6h5m4 0h7M4 12h11m4 0h1M4 18h2m4 0h10M9 4v4h4V4zM15 10v4h4v-4zM6 16v4h4v-4z",
        "M2 12h5l3-9 4 18 3-9 7 0",
        "M12 2l3 2 4 .5.5 4L22 12l-2.5 3.5-.5 4-4 .5-3 2-3-2-4-.5-.5-4L2 12l2.5-3.5.5-4L9 4zM16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0",
        "M12 4v16M4 12h16",
        "M9 6l6 6-6 6",
        "M12 3v17m-7-7 7 7 7-7",
        "M12 21V4m-7 7 7-7 7 7",
        "M5 5l14 14M5 19 19 5",
        "M5 9l7 7 7-7",
        "M5 15l7-7 7 7",
    )

@Composable
internal fun Glyph(id: Int, color: Color = colors.onSurfaceVariant, edge: Int = 22) {
    val path = remember(id) { PathParser().parsePathString(paths[id]).toPath() }
    Canvas(Modifier.size(edge.dp)) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            drawPath(
                path,
                color,
                style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TunneLight(
    vm: LightModel,
    connect: () -> Unit,
    scan: () -> Unit,
    file: (Boolean) -> Unit,
    alerts: () -> Unit,
) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) night else day) {
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(vm) {
            vm.messages.collectLatest { n ->
                val result =
                    snackbar.showSnackbar(
                        n.text,
                        if (n.undo != null) "撤销" else null,
                        duration =
                            if (n.undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
                    )
                if (result == SnackbarResult.ActionPerformed) n.undo?.invoke()
            }
        }
        val tab = vm.tab
        BackHandler(tab != 0 && vm.sheet == null) { vm.tab = 0 }
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                Row(
                    Modifier.fillMaxWidth()
                        .statusBarsPadding()
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        titles[tab],
                        Modifier.weight(1f),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (!vm.loading && !vm.loadError)
                        when (tab) {
                            0 ->
                                IconButton(
                                    onClick = { vm.sheet = Sheet.Add },
                                    modifier = Modifier.semantics { contentDescription = "导入节点" },
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, colors.outlineVariant),
                                    ) {
                                        Box(Modifier.padding(8.dp)) { Glyph(4) }
                                    }
                                }
                            1 ->
                                TextButton(
                                    onClick = {
                                        vm.sheet = Sheet.Edit(Rule(Match.EXACT, "", PROXY))
                                    }
                                ) {
                                    Text("＋ 新增规则")
                                }
                            2 ->
                                TextButton(onClick = { vm.send(BoxVpnService.CLEAR) }) {
                                    Text("清空")
                                }
                            3 -> TextButton(onClick = { vm.sheet = Sheet.Add }) { Text("＋ 导入") }
                        }
                }
            },
            bottomBar = {
                Surface(color = colors.surface) {
                    Column {
                        HorizontalDivider(color = colors.outlineVariant)
                        Row(
                            Modifier.navigationBarsPadding().fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            tabs.forEachIndexed { i, label ->
                                val c = if (tab == i) colors.primary else colors.onSurfaceVariant
                                Column(
                                    Modifier.weight(1f)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable(role = Role.Tab) { vm.tab = i }
                                        .padding(vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        Modifier.background(
                                                if (i == tab) colors.primaryContainer
                                                else Color.Transparent,
                                                CircleShape,
                                            )
                                            .padding(horizontal = 17.dp, vertical = 5.dp)
                                    ) {
                                        Glyph(i, c, 21)
                                    }
                                    Text(
                                        label,
                                        fontSize = 12.sp,
                                        color = c,
                                        fontWeight =
                                            if (tab == i) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                val modifier =
                    Modifier.widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 16.dp)
                when {
                    vm.loading -> CircularProgressIndicator()
                    vm.loadError ->
                        Column(modifier) {
                            Hint("无法读取本地配置。请重试或从加密备份恢复。")
                            Primary("重试") { vm.load() }
                            TextButton(onClick = { vm.sheet = Sheet.Backup(false) }) {
                                Text("从备份恢复")
                            }
                        }
                    else ->
                        key(tab) {
                            when (tab) {
                                0 -> Home(vm, modifier, connect)
                                1 -> Rules(vm, modifier)
                                2 -> ActivityList(vm, modifier)
                                else -> Preferences(vm, modifier, alerts)
                            }
                        }
                }
                if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        vm.sheet?.let { sheet ->
            val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = vm::close,
                sheetState = state,
                containerColor = colors.surface,
                properties =
                    ModalBottomSheetProperties(
                        securePolicy =
                            when (sheet) {
                                Sheet.Add,
                                is Sheet.Backup -> SecureFlagPolicy.SecureOn
                                else -> SecureFlagPolicy.Inherit
                            }
                    ),
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                dragHandle = null,
            ) {
                key(sheet) { SheetContent(vm, sheet, scan, file) }
            }
        }
    }
}

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    padding: Int = 16,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .then(
                if (onClick == null) Modifier
                else Modifier.clickable(role = Role.Button, onClick = onClick)
            )
            .padding(padding.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
internal fun Caption(
    value: String,
    modifier: Modifier = Modifier,
    color: Color = colors.onSurfaceVariant,
) {
    Text(value, modifier, color = color, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable
internal fun Hint(value: String) {
    val dark = isSystemInDarkTheme()
    Caption(
        value,
        Modifier.fillMaxWidth()
            .background(
                if (dark) Color(0xFF48351E) else Color(0xFFFFF4DD),
                RoundedCornerShape(14.dp),
            )
            .padding(12.dp),
        if (dark) Color(0xFFFFD398) else Color(0xFF834D03),
    )
}

@Composable
internal fun Badge(value: String, c: Color = colors.primary) {
    Text(
        value,
        Modifier.widthIn(max = 136.dp)
            .background(c.copy(alpha = .10f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        color = c,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun DelayBadge(delay: Int?) {
    val color =
        when {
            delay == null || delay < 0 -> colors.onSurfaceVariant
            delay < 150 -> colors.primary
            delay <= 350 -> if (isSystemInDarkTheme()) Color(0xFFFBBF24) else Color(0xFF9B5700)
            else -> colors.error
        }
    Badge(if (delay == null) "未测速" else if (delay < 0) "未响应" else "$delay ms", color)
}

@Composable
internal fun Primary(title: String, enabled: Boolean = true, action: () -> Unit) {
    Button(
        onClick = action,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
        shape = RoundedCornerShape(14.dp),
    ) {
        Text(title, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Segment(labels: List<String>, current: Int, action: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(colors.background, RoundedCornerShape(14.dp))
            .padding(4.dp)
    ) {
        labels.forEachIndexed { i, label ->
            val active = i == current
            Box(
                Modifier.weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) colors.surface else Color.Transparent)
                    .clickable(role = Role.RadioButton) { action(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) colors.primary else colors.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun bytes(n: Long): String =
    when {
        n < 0 -> "未提供"
        n < 1024 -> "$n B"
        n < 1048576 -> "%.1f KB".format(n / 1024.0)
        n < 1073741824 -> "%.2f MB".format(n / 1048576.0)
        else -> "%.2f GB".format(n / 1073741824.0)
    }

internal fun clock(t: Long, pattern: String = "HH:mm:ss") =
    SimpleDateFormat(pattern, Locale.getDefault()).format(Date(t))

@Composable
internal fun rememberNodeGroups(profile: Profile): List<NodeGroup> =
    remember(profile.nodes, profile.sources) { profile.nodeGroups() }

@Composable
internal fun rememberCurrentNode(profile: Profile): Node? =
    remember(profile.nodes, profile.selected) { profile.current }

@Composable
internal fun nodeDelays(vm: LightModel): Map<String, Int> {
    val delays by remember(vm) {
        derivedStateOf { if (vm.tunnel.stage == Stage.UP) vm.tunnel.delays else vm.tcp }
    }
    return delays
}

@Composable
private fun Home(vm: LightModel, modifier: Modifier, connect: () -> Unit) {
    val p = vm.profile
    val state = vm.tunnel
    val stage = state.stage
    val active = stage.active
    val up = stage == Stage.UP
    val empty = p.nodes.isEmpty()
    val waiting = active && !up
    val action: () -> Unit = {
        when {
            active -> vm.stop()
            empty -> vm.sheet = Sheet.Add
            else -> connect()
        }
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.error.isNotEmpty()) Hint(state.error)
        if (up && state.revision != p.revision) Hint("已保存的设置与当前隧道不一致，请重新连接或修改配置。")
        val tint by
            animateColorAsState(if (up) colors.primaryContainer else colors.surface, tween(350))
        val shape = RoundedCornerShape(24.dp)
        Column(
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(Brush.linearGradient(listOf(tint, colors.surface)))
                .border(1.dp, if (up) colors.primary.copy(.28f) else colors.outlineVariant, shape)
                .clickable(
                    enabled = stage != Stage.STOPPING,
                    role = Role.Button,
                    onClickLabel = if (active) "断开" else if (empty) "导入" else "连接",
                    onClick = action,
                )
                .padding(horizontal = 16.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val halo =
                if (waiting)
                    rememberInfiniteTransition()
                        .animateFloat(.45f, 1f, infiniteRepeatable(tween(660), RepeatMode.Reverse))
                        .value
                else 1f
            val fill =
                if (up) Color(0xFF079979)
                else if (empty) colors.primary else colors.onSurfaceVariant
            Box(
                Modifier.size(142.dp).background(fill.copy(.06f * halo), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(124.dp).background(fill.copy(.12f * halo), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(104.dp)
                            .clip(CircleShape)
                            .background(if (up) fill else colors.background)
                            .border(
                                3.dp,
                                if (up) Color(0xFF0CAB88) else colors.outlineVariant,
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (waiting) CircularProgressIndicator(strokeWidth = 3.dp)
                        else Glyph(if (empty) 4 else 0, if (up) Color.White else fill, 44)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                if (empty) "添加第一个节点" else stage.label,
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp,
                color = if (up) colors.primary else colors.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            if (up) {
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                val seconds by
                    produceState(0L, state.since, lifecycle) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            while (true) {
                                value =
                                    (SystemClock.elapsedRealtime() - state.since).coerceAtLeast(
                                        0L
                                    ) / 1000
                                delay(1000)
                            }
                        }
                    }
                Caption(
                    "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) +
                        "　·　" +
                        bytes(state.total)
                )
            } else
                Caption(
                    when {
                        empty -> "支持节点链接、Clash 和 sing-box 订阅"
                        waiting -> "轻触圆环取消"
                        else -> "轻触圆环连接"
                    }
                )
        }
        if (empty) {
            Primary("导入节点") { vm.sheet = Sheet.Add }
            Caption("请使用可信来源。导入后可先核对节点，再授权连接。", Modifier.padding(horizontal = 6.dp))
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (i in 0..1) Panel(Modifier.weight(1f), padding = 14) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(6 + i, edge = 16)
                        Caption(if (i == 0) " 下行" else " 上行")
                    }
                    Text(
                        (if (up) bytes(if (i == 0) state.down else state.up) else "0 B") + "/s",
                        style =
                            TextStyle(
                                fontSize = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                                color = if (up && i == 0) colors.primary else colors.onSurface,
                            ),
                    )
                }
            }
            val current = rememberCurrentNode(p)
            val groups = rememberNodeGroups(p)
            val group = remember(groups, current?.origin) {
                groups.firstOrNull { it.id == current?.origin }
            }
            Panel(onClick = { vm.sheet = Sheet.Nodes(current?.origin.orEmpty()) }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            current?.name ?: p.label(p.selected),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            when {
                                p.mode == Mode.DIRECT -> "直连模式下主节点暂停使用"
                                group == null -> "所有分组 · ${p.nodes.size} 个节点"
                                else -> "${group.title} · ${group.nodes.size} 个节点"
                            },
                            color = colors.onSurfaceVariant,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val delay = if (up) state.delays[p.selected] else vm.tcp[p.selected]
                    if (delay != null) DelayBadge(delay)
                    Text("查看节点", color = colors.primary, fontSize = 14.sp)
                    Glyph(5, color = colors.primary, edge = 16)
                }
            }
            Panel(padding = 12) {
                Caption("路由模式")
                Segment(Mode.entries.map { it.title }, p.mode.ordinal) { i ->
                    if (p.mode.ordinal != i) vm.change(p.copy(mode = Mode.entries[i]), "已保存路由模式")
                }
            }
            if (p.mode != Mode.RULE)
                Hint(if (p.mode == Mode.DIRECT) "全局直连已暂停代理与分流规则。" else "全局代理已暂停自定义规则和预设。")
            if (up && p.mode != Mode.DIRECT) {
                if (state.lastProbe > 0)
                    Caption("主节点上次代理测速成功于 " + clock(state.lastProbe, "MM-dd HH:mm:ss"))
                else if (state.delays[p.selected] == null) Caption("隧道已启动，节点连通性待验证。可在节点列表测速。")
            }
        }
    }
}
