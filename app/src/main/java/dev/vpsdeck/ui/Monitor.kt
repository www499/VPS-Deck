package dev.vpsdeck.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vpsdeck.*
import dev.vpsdeck.core.*
import java.util.Locale

private fun one(n: Double) = String.format(Locale.ROOT, "%.1f", n)

fun pct(v: Double?) = v?.let { one(it) + "%" } ?: "—"

fun bytes(n: Long): String =
    when {
        n < 0 -> "—"
        n < 1024 -> "$n B"
        n < 1048576 -> one(n / 1024.0) + " KiB"
        n < 1073741824 -> one(n / 1048576.0) + " MiB"
        n < 1099511627776L -> one(n / 1073741824.0) + " GiB"
        else -> one(n / 1099511627776.0) + " TiB"
    }

fun speed(n: Double?) = n?.let { bytes(it.toLong()) + "/s" } ?: "—"

private fun uptime(sec: Long) = if (sec < 0) "—" else "${sec/86400}天 ${sec/3600%24}小时 ${sec/60%60}分"

@Composable
fun ConnectedPane(
    vm: DeckVm,
    title: String,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.(Terminal, Link, Server) -> Unit,
) {
    val current = vm.selected
    val catalog = vm.catalog ?: return
    val server = catalog.servers.firstOrNull { it.id == current?.serverId }
    val link = current?.connection?.collectAsStateWithLifecycle()?.value
    var choose by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Heading(title) {
            if (server != null)
                Box {
                    TextButton(
                        onClick = { choose = true },
                        modifier = Modifier.widthIn(max = 165.dp),
                    ) {
                        Text(
                            server.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, false),
                        )
                        Mark(Glyph.Next, DeckColors.accent, 15)
                    }
                    DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                        vm.tabs.forEachIndexed { i, t ->
                            val s = catalog.servers.firstOrNull { it.id == t.serverId }
                            DropdownMenuItem(
                                text = { Text((i + 1).toString() + " · " + s?.name) },
                                onClick = {
                                    if (vm.canNavigate()) vm.tabId = t.id
                                    choose = false
                                },
                                trailingIcon = {
                                    Status(t.status.collectAsStateWithLifecycle().value)
                                },
                            )
                        }
                    }
                }
            if (link != null) actions()
        }
        if (current == null || link == null || server == null) {
            Column(
                Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                IconBadge(Glyph.Shield, DeckColors.secondary)
                Text("需要已连接的 SSH 会话", fontSize = 19.sp)
                Hint("所有操作均复用已验证的会话。请先连接服务器，或在右上角切换到已连接的终端。")
                Primary(if (current == null) "前往服务器" else "查看当前终端") {
                    vm.page = if (current == null) Page.SERVERS else Page.TERMINAL
                }
            }
        } else key(link) { content(current, link, server) }
    }
}

@Composable
fun MonitorScreen(vm: DeckVm) {
    var section by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    ConnectedPane(
        vm,
        "监控",
        actions = { Action(Glyph.Refresh, "刷新") { if (section == 0) vm.refresh() else revision++ } },
    ) { _, link, s ->
        Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("资源", "systemd", "Docker").forEachIndexed { index, name ->
                Pick(name, index == section) { section = index }
            }
        }
        if (section != 0) {
            key(section) { ManagementList(vm, link, s, section == 2, revision) }
            return@ConnectedPane
        }
        val history = vm.metrics[s.id].orEmpty()
        val m = history.lastOrNull()
        LaunchedEffect(s.id) { vm.refresh() }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ScrollRow {
                    Hint("采样")
                    listOf(2, 5, 10, 30, 60).forEach { interval ->
                        Pick("${interval}s", vm.options.refresh == interval) {
                            vm.updateOptions(vm.options.copy(refresh = interval))
                            vm.refresh()
                        }
                    }
                }
            }
            val error = vm.metricErrors[s.id]
            if (error != null) item { Hint(error + "。下方可能为上次采样。", DeckColors.amber) }
            if (m == null && error == null)
                item {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Hint("正在读取 Linux 系统信息…")
                }
            if (m != null) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatPanel(
                            "CPU",
                            pct(m.cpu),
                            DeckColors.accent,
                            history,
                            { it.cpu },
                            Modifier.weight(1f),
                        )
                        StatPanel(
                            "内存",
                            pct(m.memoryPercent()),
                            DeckColors.secondary,
                            history,
                            { it.memoryPercent() },
                            Modifier.weight(1f),
                        )
                    }
                }
                item {
                    Panel {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Hint("↓  " + speed(m.down), DeckColors.accent)
                            Hint("↑  " + speed(m.up), DeckColors.secondary)
                        }
                        val peak = history.maxOf { maxOf(it.down ?: 0.0, it.up ?: 0.0, 1.0) }
                        Plot(
                            history,
                            listOf(
                                DeckColors.accent to { v: Metrics -> v.down },
                                DeckColors.secondary to { v: Metrics -> v.up },
                            ),
                            peak,
                            84,
                        )
                        Hint("网络总速率 · 不含回环 · " + history.size + " 个采样点")
                    }
                }
                item {
                    Panel {
                        Meter("内存", m.usedRam, m.ram)
                        Meter("Swap", m.usedSwap, m.swap)
                        Meter("根分区 /", m.usedDisk, m.disk)
                        if (m.availableDisk >= 0) Hint("磁盘可用  " + bytes(m.availableDisk * 1024))
                    }
                }
                item {
                    Panel {
                        Info("系统", m.system)
                        Info("内核", m.kernel)
                        Info("处理器", m.model)
                        Info("负载 1/5/15", m.load)
                        Info("运行时间", uptime(m.uptime))
                        Info("TCP · 所有状态", m.tcp?.toString() ?: "—")
                        Info("当前账户", m.account)
                        Info("登录用户", m.users.ifEmpty { "无 who 记录" })
                    }
                }
                item { Hint("CPU 与网络速率需两次有效采样。离开此页会降低频率，锁定后停止采样。") }
            }
        }
    }
}

@Composable
fun Info(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Hint(name, DeckColors.muted, Modifier.width(108.dp))
        Text(value.ifEmpty { "—" }, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 21.sp)
    }
}

@Composable
private fun Meter(name: String, used: Long, total: Long) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, fontSize = 14.sp)
        Hint(if (total == 0L) "未启用" else bytes(used * 1024) + " / " + bytes(total * 1024))
    }
    val percent = Metrics.percent(used, total)
    if (percent == null) return
    val fraction = (percent / 100).toFloat().coerceIn(0f, 1f)
    val color = when {
        percent > 90 -> DeckColors.danger
        percent > 75 -> DeckColors.amber
        else -> DeckColors.success
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.weight(1f).height(8.dp).clip(CircleShape).background(DeckColors.hair)
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }
        ) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(color, CircleShape))
        }
        TagBadge(pct(percent), color)
    }
}

@Composable
private fun StatPanel(
    title: String,
    value: String,
    color: Color,
    data: List<Metrics>,
    select: (Metrics) -> Double?,
    modifier: Modifier,
) {
    Panel(modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(Modifier.size(7.dp).background(color, CircleShape))
            Hint(title)
        }
        Text(
            value,
            fontFamily = Mono,
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
        Plot(data, listOf(color to select), 100.0, 56)
    }
}

@Composable
private fun Plot(
    data: List<Metrics>,
    series: List<Pair<Color, (Metrics) -> Double?>>,
    max: Double,
    height: Int,
) {
    val grid = DeckColors.hair
    val surface = DeckColors.surface
    Canvas(Modifier.fillMaxWidth().height(height.dp)) {
        val pad = 6.dp.toPx()
        val bottom = size.height - pad
        val width = size.width - 2 * pad
        if (width <= 0 || bottom <= pad) return@Canvas
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
        for (i in 0..2) {
            val y = pad + i * (bottom - pad) / 2
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = dash)
        }
        if (data.isEmpty()) return@Canvas
        val span = maxOf(1L, data.last().at - data.first().at)
        for ((color, select) in series) {
            val line = Path()
            val area = Path()
            var last: Offset? = null
            // Close each segment separately so missing samples leave a gap.
            fun endSegment() {
                last?.let {
                    area.lineTo(it.x, bottom)
                    area.close()
                }
            }
            for (item in data) {
                val value = select(item)
                if (value == null) {
                    endSegment()
                    last = null
                    continue
                }
                val position =
                    if (data.size == 1) 1f else (item.at - data.first().at).toFloat() / span
                val x = pad + width * position
                val y = bottom - (bottom - pad) * (value / max).toFloat().coerceIn(0f, 1f)
                if (last == null) {
                    line.moveTo(x, y)
                    area.moveTo(x, bottom)
                } else line.lineTo(x, y)
                area.lineTo(x, y)
                last = Offset(x, y)
            }
            endSegment()
            drawPath(area, Brush.verticalGradient(listOf(color.copy(.26f), color.copy(0f))))
            drawPath(line, color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
            last?.let {
                drawCircle(color.copy(.26f), pad, it)
                drawCircle(surface, 4.dp.toPx(), it)
                drawCircle(color, 2.6.dp.toPx(), it)
            }
        }
    }
}
