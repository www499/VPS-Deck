package dev.vpsdeck.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vpsdeck.*
import dev.vpsdeck.core.*

@Composable
fun Servers(vm: DeckVm) {
    val data = vm.catalog ?: return
    var query by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("") }
    var starred by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(false) }
    val groups = data.servers.map { it.group }.filter { it.isNotBlank() }.distinct().sorted()
    val results =
        data.servers
            .filter { s ->
                (!starred || s.favorite) &&
                    (group !in groups || s.group == group) &&
                    listOf(s.host, s.name, s.user, s.notes, s.group).any {
                        it.contains(query.trim(), true)
                    }
            }
            .sortedWith(
                when (vm.sorting) {
                    1 -> compareBy { it.name.lowercase() }
                    2 -> compareBy<Server> { it.group }.thenBy { it.name }
                    else ->
                        compareByDescending<Server> { it.favorite }
                            .thenByDescending { it.auto }
                            .thenBy { it.name }
                }
            )
    Column {
        Heading("服务器") {
            Action(Glyph.Lock, "立即锁定") { vm.lock() }
            Box {
                Action(Glyph.Sort, "排序") { sort = true }
                DropdownMenu(expanded = sort, onDismissRequest = { sort = false }) {
                    listOf("收藏与默认优先", "名称", "分组").forEachIndexed { i, l ->
                        DropdownMenuItem(
                            text = { Text(l) },
                            onClick = {
                                vm.sorting = i
                                sort = false
                            },
                            trailingIcon = { if (vm.sorting == i) Mark(Glyph.Check, Accent, 17) },
                        )
                    }
                }
            }
            Action(Glyph.Add, "添加", Accent) {
                vm.editor = data.routes.firstOrNull()?.let { Server(routeId = it.id) } ?: Route()
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (data.servers.isEmpty()) {
                item { GettingStarted(vm) }
            } else {
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("搜索名称、主机、用户或备注", fontSize = 14.sp) },
                        leadingIcon = { Mark(Glyph.Search, Muted, 18) },
                        shape = Curve,
                        trailingIcon = {
                            if (query.isNotEmpty()) Action(Glyph.Close, "清空") { query = "" }
                        },
                        colors =
                            OutlinedTextFieldDefaults.colors(
                                unfocusedBorderColor = Hair,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                            ),
                    )
                    ScrollRow {
                        Pick("全部 " + data.servers.size, group !in groups && !starred) {
                            group = ""
                            starred = false
                        }
                        Pick("收藏", starred) {
                            starred = !starred
                            group = ""
                        }
                        groups.forEach { g ->
                            Pick(g, group == g) {
                                group = g
                                starred = false
                            }
                        }
                    }
                }
                if (results.isEmpty()) item { Hint("没有匹配的服务器") }
                items(results, key = { it.id }) { item -> ServerCard(vm, item) }
                item { ExitNotice() }
            }
        }
    }
}

@Composable
fun ExitNotice() {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Mark(Glyph.Shield, Amber, 17)
        Hint(EXIT_NOTE)
    }
}

@Composable
private fun GettingStarted(vm: DeckVm) {
    val routes = vm.catalog?.routes.orEmpty()
    val first = routes.isEmpty()
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Mark(Glyph.Layers, Accent, 28)
            Text("VPS Deck", fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
        }
        Panel {
            Text(
                if (first) "先配置代理" else "添加第一台服务器",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Hint(
                if (first) "只通过指定代理建立 SSH 隧道。没有可用代理时，所有连接都会被阻止。"
                else "已配置 " + routes.first().name + "。保存服务器后，首次连接需要核对 SSH 指纹。"
            )
            HorizontalDivider(color = Hair)
            listOf("设置代理", "添加服务器", "核对指纹并登录").forEachIndexed { i, t ->
                val active = i == if (first) 0 else 1
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (i == 0 && !first) Mark(Glyph.Check, Accent, 18)
                    else
                        Text(
                            "0" + (i + 1),
                            fontFamily = Mono,
                            color = if (active) Accent else Muted,
                            fontSize = 14.sp,
                        )
                    Text(t, color = if (active) Ink else Muted)
                }
            }
            Primary(if (first) "配置 SOCKS5 或 HTTP 代理" else "添加服务器", Modifier.fillMaxWidth()) {
                vm.editor = if (first) Route() else Server(routeId = routes.first().id)
            }
            if (!first) TextButton(onClick = { vm.page = Page.SETTINGS }) { Text("管理代理") }
        }
        ExitNotice()
    }
}

@Composable
private fun ServerCard(vm: DeckVm, s: Server) {
    val route = vm.catalog?.routes?.firstOrNull { it.id == s.routeId }
    val tabs = vm.tabs.filter { it.serverId == s.id }
    val states = tabs.map { t -> key(t.id) { t.status.collectAsStateWithLifecycle().value } }
    val online = states.indexOfFirst { it.phase == Phase.ONLINE }
    val active = tabs.getOrNull(online) ?: tabs.lastOrNull()
    val state =
        vm.tests[s.id]?.takeIf { vm.testing == s.id }
            ?: states.getOrNull(online)
            ?: states.lastOrNull()
            ?: vm.tests[s.id]
            ?: ConnectionState()
    var menu by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    fun open() {
        if (active != null) {
            vm.tabId = active.id
            vm.page = Page.TERMINAL
        } else vm.connect(s)
    }
    Panel(Modifier.clip(Curve).clickable { open() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    s.name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
                Text(
                    s.user + "@" + s.host + ":" + s.port,
                    fontSize = 13.sp,
                    color = Muted,
                    fontFamily = Mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { vm.favorite(s) }) {
                Mark(Glyph.Star, if (s.favorite) Amber else Muted, 19, s.favorite)
            }
            Box {
                Action(Glyph.More, "服务器操作") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("新建终端") },
                        onClick = {
                            menu = false
                            vm.connect(s)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(if (vm.testing == s.id) "取消测试" else "测试 SSH 连接") },
                        onClick = {
                            menu = false
                            if (vm.testing == s.id) vm.cancelTest() else vm.test(s)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("编辑配置") },
                        onClick = {
                            menu = false
                            vm.editor = s
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除服务器", color = Danger) },
                        onClick = {
                            menu = false
                            remove = true
                        },
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Status(state)
            state.latency?.let { Hint("隧道 $it ms", Sky) }
            Spacer(Modifier.weight(1f))
            if (s.auto) Hint("默认", Accent)
            if (s.group.isNotBlank())
                Text(
                    s.group,
                    Modifier.widthIn(max = 86.dp),
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                )
        }
        if (online >= 0)
            vm.metrics[s.id]?.lastOrNull()?.let { metric ->
                ScrollRow {
                    Hint("CPU " + pct(metric.cpu))
                    Hint("内存 " + pct(metric.memoryPercent()))
                    Hint("↓ " + speed(metric.down))
                }
            }
        if (state.note.isNotBlank())
            Hint(state.note, if (state.phase == Phase.BLOCKED) Danger else Muted)
        HorizontalDivider(color = Hair)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Mark(Glyph.Route, Accent, 16)
            Text(
                route?.let { it.mode.title + " · " + it.name } ?: "未配置代理",
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = Muted,
                fontSize = 13.sp,
            )
            Text(
                if (active == null) "连接" else "终端 " + tabs.size,
                fontSize = 14.sp,
                color = Accent,
                fontWeight = FontWeight.Medium,
            )
            Mark(Glyph.Next, Accent, 15)
        }
    }
    if (remove)
        Verify("删除服务器？", "将删除 " + s.name + " 的本地凭据并断开其所有会话。", "删除", true, { remove = false }) {
            remove = false
            vm.deleteServer(s)
        }
}
