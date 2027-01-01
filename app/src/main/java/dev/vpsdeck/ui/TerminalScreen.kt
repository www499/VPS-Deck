package dev.vpsdeck.ui

import android.content.ClipboardManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vpsdeck.*
import dev.vpsdeck.core.*
import dev.vpsdeck.terminal.TerminalView

@Composable
fun TerminalScreen(vm: DeckVm, keyboardOpen: Boolean) {
    val catalog = vm.catalog ?: return
    val selected = vm.selected
    if (selected == null) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Heading("终端")
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Mark(Glyph.Terminal, DeckColors.accent, 38)
                Text("尚无会话", fontSize = 23.sp)
                Hint("从服务器列表建立 SSH 连接。终端支持多标签，锁定时所有连接都会关闭。")
                Primary("前往服务器") { vm.page = Page.SERVERS }
            }
        }
        return
    }
    var close by remember { mutableStateOf<Terminal?>(null) }
    var add by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(50.dp).background(DeckColors.surfaceSubtle),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                vm.tabs.forEachIndexed { idx, tab ->
                    key(tab.id) {
                        val server = catalog.servers.firstOrNull { it.id == tab.serverId }
                        val current = tab == selected
                        val state by tab.status.collectAsStateWithLifecycle()
                        val color =
                            when (state.phase) {
                                Phase.ONLINE -> DeckColors.success
                                Phase.BLOCKED,
                                Phase.PROXY_ERROR -> DeckColors.danger
                                Phase.RETRY,
                                Phase.TUNNEL,
                                Phase.DIAL -> DeckColors.amber
                                else -> DeckColors.muted
                            }
                        val accent = DeckColors.accent
                        Row(
                            Modifier.padding(start = 4.dp)
                                .height(44.dp)
                                .clip(ControlShape)
                                .background(if (current) DeckColors.surface else DeckColors.surfaceSubtle)
                                .drawBehind {
                                    if (current) {
                                        val inset = 10.dp.toPx()
                                        val y = size.height - 1.dp.toPx()
                                        drawLine(accent, Offset(inset, y), Offset(size.width - inset, y), 2.dp.toPx())
                                    }
                                }
                                .clickable { vm.tabId = tab.id }
                                .padding(start = 12.dp, end = if (current) 0.dp else 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Mark(Glyph.Terminal, color, 16)
                            Text(
                                (idx + 1).toString() + " · " + (tab.caption ?: server?.name ?: ""),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 138.dp),
                                fontSize = 13.sp,
                                color = if (current) DeckColors.ink else DeckColors.mutedText,
                            )
                            if (current) Action(Glyph.Close, "关闭终端") { close = tab }
                        }
                    }
                }
            }
            Box {
                Action(Glyph.Add, "新会话", DeckColors.accent) { add = true }
                DropdownMenu(expanded = add, onDismissRequest = { add = false }) {
                    catalog.servers.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.name) },
                            onClick = {
                                add = false
                                vm.connect(s)
                            },
                            leadingIcon = { Mark(Glyph.Server, DeckColors.accent, 18) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("服务器列表") },
                        onClick = {
                            add = false
                            vm.page = Page.SERVERS
                        },
                    )
                }
            }
        }
        HorizontalDivider(color = DeckColors.hair)
        val s = catalog.servers.firstOrNull { it.id == selected.serverId }
        if (s != null) key(selected.id) { SessionPane(vm, selected, s, keyboardOpen) }
    }
    close?.let { tab ->
        Verify("关闭终端？", "主会话关闭时，依赖该连接的容器终端与文件通道也会关闭。", "断开", true, { close = null }) {
            vm.closeTab(tab)
            close = null
        }
    }
}

@Composable
private fun ColumnScope.SessionPane(vm: DeckVm, tab: Terminal, s: Server, keyboardOpen: Boolean) {
    val state by tab.status.collectAsStateWithLifecycle()
    val challenge by tab.trust.collectAsStateWithLifecycle()
    val link by tab.connection.collectAsStateWithLifecycle()
    var rendererFailed by remember(link) { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<String?>(null) }
    var paste by remember { mutableStateOf<String?>(null) }
    var composing by remember { mutableStateOf("") }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<TerminalView?>(null) }
    var more by remember { mutableStateOf(false) }
    var shortcuts by remember { mutableStateOf(false) }
    var end by remember { mutableStateOf(false) }
    LaunchedEffect(link) {
        paste = null
        composing = ""
        ctrl = false
        alt = false
        shortcuts = false
    }
    val context = LocalContext.current
    val focused = state.phase == Phase.ONLINE
    val ready = focused || state.phase in listOf(Phase.OFFLINE, Phase.RETRY)
    val route = vm.catalog?.routes?.firstOrNull { it.id == s.routeId }
    fun input(text: String) {
        if (!focused) {
            vm.notice("SSH 尚未连接")
            return
        }
        view?.key(Keys.modify(text, ctrl, alt))
        ctrl = false
        alt = false
    }
    fun confirmPaste(content: String?) {
        when {
            content.isNullOrEmpty() -> vm.notice("剪贴板中没有文本")
            content.length > 65536 -> vm.notice("粘贴限制为 64K 字符")
            content.any { it.isISOControl() && it !in "\n\r\t" } -> vm.notice("文本包含控制字符，已阻止粘贴")
            else -> paste = content
        }
    }
    fun getClipboard() {
        val clip = runCatching {
            context.getSystemService(ClipboardManager::class.java).primaryClip
        }.getOrNull()
        confirmPaste(
            if (clip == null || clip.itemCount < 1) null else clip.getItemAt(0).text?.toString()
        )
    }
    val palette = DeckColors
    val font = vm.options.font
    Box(
        Modifier.fillMaxWidth().weight(1f).background(palette.terminalBackground)
    ) {
        if (ready && rendererFailed) {
            Column(
                Modifier.align(Alignment.Center)
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Hint("无法加载本地终端，请启用或更新系统 Android WebView。当前连接状态见标签栏。", DeckColors.amber)
                OutlinedButton(onClick = { rendererFailed = false }) { Text("重新加载终端") }
            }
        } else if (ready)
            key(link) {
                AndroidView<android.view.View>(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        try {
                            TerminalView(ctx, tab).also { v ->
                                view = v
                                v.onPreedit = { composing = it }
                                v.onPasteRequest = ::confirmPaste
                                v.onRenderFailure = { rendererFailed = true }
                                v.onZoom = { vm.updateOptions(vm.options.copy(font = it)) }
                                v.onHistory = { history = it }
                                v.onError = { vm.notice(it) }
                            }
                        } catch (_: RuntimeException) {
                            rendererFailed = true
                            android.view.View(ctx)
                        }
                    },
                    onRelease = { v ->
                        if (v === view) view = null
                        (v as? TerminalView)?.release()
                    },
                    update = { v ->
                        if (v is TerminalView) {
                            v.onInput = { text -> input(text) }
                            v.configure(font, palette.terminal)
                        }
                    },
                )
            }
        else {
            Column(
                Modifier.align(Alignment.Center)
                    .verticalScroll(rememberScrollState())
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.phase in listOf(Phase.DIAL, Phase.TUNNEL))
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                else Mark(Glyph.Shield, if (state.phase == Phase.BLOCKED) DeckColors.danger else DeckColors.muted, 32)
                Status(state)
                Hint(state.note)
                Hint((route?.mode?.title ?: "无代理") + " → " + s.host)
                if (state.phase in listOf(Phase.BLOCKED, Phase.PROXY_ERROR, Phase.CLOSED)) {
                    if (challenge != null)
                        OutlinedButton(onClick = { hidden = false }) { Text("查看主机指纹") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.editor = s }) { Text("编辑配置") }
                        Primary("重新连接") { vm.reconnect(tab) }
                    }
                }
            }
        }
        if (composing.isNotEmpty())
            Text(
                composing,
                Modifier.align(Alignment.BottomStart)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(6.dp),
                color = DeckColors.accent,
            )
    }
    if (!focused && ready) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Hint(state.note, DeckColors.amber, Modifier.weight(1f))
            TextButton(onClick = { vm.reconnect(tab) }) {
                Text(if (tab.parent == null) "重连" else "返回管理")
            }
        }
    }
    if (focused && !rendererFailed) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).background(DeckColors.surface),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Keys.strip.forEach { (label, value) ->
                    val on = (ctrl && label == "Ctrl") || (alt && label == "Alt")
                    Box(
                        Modifier.height(40.dp)
                            .widthIn(min = 39.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (on) DeckColors.accent else DeckColors.surfaceElevated)
                            .border(1.dp, if (on) DeckColors.accent else DeckColors.hair, RoundedCornerShape(8.dp))
                            .clickable {
                                when (label) {
                                    "Ctrl" -> ctrl = !ctrl
                                    "Alt" -> alt = !alt
                                    else -> input(value)
                                }
                            }
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            fontSize = if (label in "←↑↓→") 20.sp else 14.sp,
                            fontFamily = Mono,
                            color = if (on) DeckColors.onAccent else DeckColors.ink,
                        )
                    }
                }
            }
            Action(Glyph.Keyboard, "键盘", DeckColors.accent) {
                if (keyboardOpen) view?.hideIme() else view?.showIme()
            }
            Box {
                Action(Glyph.More, "终端工具") { more = true }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    DropdownMenuItem(
                        text = { Text("快捷命令") },
                        leadingIcon = { Mark(Glyph.Terminal, DeckColors.muted, 18) },
                        onClick = {
                            more = false
                            shortcuts = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("选择与复制") },
                        leadingIcon = { Mark(Glyph.Copy, DeckColors.muted, 18) },
                        onClick = {
                            more = false
                            view?.history()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("粘贴") },
                        leadingIcon = { Mark(Glyph.Clipboard, DeckColors.muted, 18) },
                        onClick = {
                            more = false
                            getClipboard()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("增大字号") },
                        enabled = font < 30,
                        onClick = { vm.updateOptions(vm.options.copy(font = font + 1)) },
                    )
                    DropdownMenuItem(
                        text = { Text("减小字号") },
                        enabled = font > 9,
                        onClick = { vm.updateOptions(vm.options.copy(font = font - 1)) },
                    )
                    DropdownMenuItem(
                        text = { Text("断开", color = DeckColors.danger) },
                        onClick = {
                            more = false
                            end = true
                        },
                    )
                }
            }
        }
        if (!keyboardOpen) {
            Row(
                Modifier.fillMaxWidth().background(DeckColors.surfaceSubtle)
                    .horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Status(state)
                Hint(listOfNotNull(route?.mode?.title, state.latency?.let { "$it ms" }).joinToString(" · "))
                Hint("出口未验证", DeckColors.amber)
            }
        }
    }
    challenge?.let { issue ->
        if (!hidden) HostDialog(s, issue, { hidden = true }) { vm.trust(s, issue.observed, false) }
    }
    history?.let { content ->
        AlertDialog(
            onDismissRequest = { history = null },
            title = { Text("长按选择并复制") },
            text = {
                val scroll = rememberScrollState()
                LaunchedEffect(Unit) { scroll.scrollTo(scroll.maxValue) }
                SelectionContainer {
                    Text(
                        content.ifEmpty { "暂无输出" },
                        fontFamily = Mono,
                        fontSize = 13.sp,
                        modifier =
                            Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(scroll),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { history = null }) { Text("关闭") } },
        )
    }
    paste?.let { content ->
        AlertDialog(
            onDismissRequest = { paste = null },
            title = { Text("粘贴到 " + s.name + "？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Hint("共 " + content.length + " 个字符。换行可能立即执行命令。", DeckColors.amber)
                    Text(
                        content,
                        Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                        fontFamily = Mono,
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (focused) view?.paste(content)
                        paste = null
                    }
                ) {
                    Text("粘贴")
                }
            },
            dismissButton = { TextButton(onClick = { paste = null }) { Text("取消") } },
        )
    }
    if (shortcuts && focused)
        AlertDialog(
            onDismissRequest = { shortcuts = false },
            title = { Text("快捷命令") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ShortcutList(vm) { cmd ->
                        shortcuts = false
                        if (!tab.sendFrom(link, (cmd + "\r").toByteArray())) vm.notice("发送失败，连接已断开")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { shortcuts = false }) { Text("完成") } },
        )
    if (end) Verify("断开连接？", "此终端的现有连接会关闭。", "断开", true, { end = false }) { vm.closeTab(tab) }
}
