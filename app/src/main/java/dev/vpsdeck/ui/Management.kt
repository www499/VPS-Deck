package dev.vpsdeck.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.vpsdeck.*
import dev.vpsdeck.core.*
import kotlinx.coroutines.*

@Composable
fun ColumnScope.ManagementList(
    vm: DeckVm,
    link: Link,
    server: Server,
    docker: Boolean,
    refresh: Int,
) {
    var rows by remember { mutableStateOf<List<Managed>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Pair<Managed, Operation>?>(null) }
    var logs by remember { mutableStateOf<Pair<String, String>?>(null) }
    var detail by remember { mutableStateOf<Managed?>(null) }
    var entering by remember { mutableStateOf<ContainerInfo?>(null) }
    val scope = rememberCoroutineScope()

    fun <T> request(call: () -> T, success: (T) -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val result = runInterruptible(Dispatchers.IO) { call() }
                busy = false
                success(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                busy = false
                error = if (e is RemoteProblem) e.message.orEmpty() else "连接中断或请求超时。操作可能已执行，请刷新核实。"
            }
        }
    }
    fun load() = request({ if (docker) link.containers() else link.services() }) { rows = it }
    LaunchedEffect(refresh) { load() }
    fun viewLogs(row: Managed) {
        request({ link.logs(row) }) { logs = row.name to it }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Field(if (docker) "搜索容器或镜像" else "搜索服务或描述", filter) { filter = it }
        Hint((if (docker) "本机 Docker 套接字" else "systemd 系统服务") + " · " + server.user + " · 不自动提权")
        if (error.isNotEmpty()) Hint(error, Danger)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    val results =
        remember(rows, filter) {
            rows.filter { row ->
                val extra =
                    when (row) {
                        is UnitInfo -> row.description
                        is ContainerInfo -> row.image
                    }
                listOf(row.id, row.name, row.state, extra).any { it.contains(filter.trim(), true) }
            }
        }
    LazyColumn(
        Modifier.fillMaxWidth().weight(1f),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!busy && error == "" && results.isEmpty())
            item { Hint(if (rows.isEmpty()) "列表为空" else "没有匹配的项目") }
        items(results, key = { it.id }) { row ->
            Panel {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val good = row.state in listOf("active", "running")
                    Mark(if (docker) Glyph.Box else Glyph.Layers, if (good) Accent else Muted, 20)
                    Column(Modifier.weight(1f)) {
                        Text(
                            row.name,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            row.state,
                            fontFamily = Mono,
                            color =
                                when {
                                    good -> Accent
                                    row.state == "failed" -> Danger
                                    else -> Amber
                                },
                            fontSize = 12.sp,
                        )
                    }
                    Action(Glyph.More, "管理 " + row.name) { if (!busy) detail = row }
                }
                when (row) {
                    is UnitInfo -> {
                        if (row.description.isNotBlank()) Hint(row.description)
                        Hint(
                            "子状态 " +
                                row.detail.ifBlank { "—" } +
                                "    开机状态 " +
                                row.enabled.ifBlank { "未知" }
                        )
                    }
                    is ContainerInfo -> {
                        Hint(row.image + "  ·  " + row.summary)
                        if (row.cpu.isNotBlank() || row.memory.isNotBlank())
                            Hint("CPU " + row.cpu + "    内存 " + row.memory, Sky)
                        else if (row.state == "running") Hint("资源统计不可用", Amber)
                    }
                }
            }
        }
    }
    detail?.let { row ->
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text(row.name) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(row.id, color = Muted, fontFamily = Mono, fontSize = 12.sp)
                    Hint(server.user + "@" + server.host + " · " + row.state)
                    HorizontalDivider(color = Hair)
                    TextButton(
                        onClick = {
                            detail = null
                            viewLogs(row)
                        }
                    ) {
                        Text("查看最近 160 行日志")
                    }
                    if (row is ContainerInfo && row.state == "running") {
                        TextButton(
                            onClick = {
                                detail = null
                                entering = row
                            }
                        ) {
                            Text("进入容器终端")
                        }
                    }
                    HorizontalDivider(color = Hair)
                    Operation.entries.forEach { action ->
                        TextButton(
                            onClick = {
                                detail = null
                                confirm = row to action
                            }
                        ) {
                            Text(
                                action.label,
                                color = if (action == Operation.START) Accent else Amber,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { detail = null }) { Text("返回") } },
        )
    }
    confirm?.let { (row, op) ->
        Verify(
            "确认" + op.label + "？",
            server.user + "@" + server.host + "\n" + row.name + "\n此操作可能中断连接或对外服务，仅使用当前用户权限。",
            op.label,
            true,
            { confirm = null },
        ) {
            confirm = null
            request({ link.control(row, op, true) }) {
                vm.notice("操作已完成，正在刷新")
                load()
            }
        }
    }
    entering?.let { row ->
        Verify(
            "进入容器终端？",
            server.name +
                " / " +
                row.name +
                "\n将通过当前 SSH 连接执行 docker exec -it，使用容器默认身份启动 /bin/sh。Docker 权限可能等同主机管理员。",
            "进入",
            dismiss = { entering = null },
        ) {
            entering = null
            vm.openContainer(server, link, row)
        }
    }
    logs?.let { (name, value) ->
        AlertDialog(
            onDismissRequest = { logs = null },
            title = { Text(name) },
            text = {
                SelectionContainer {
                    Text(
                        value,
                        Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                        fontFamily = Mono,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { logs = null }) { Text("关闭") } },
        )
    }
}
