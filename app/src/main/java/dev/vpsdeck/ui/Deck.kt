package dev.vpsdeck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import dev.vpsdeck.*
import dev.vpsdeck.core.*

const val EXIT_NOTE = "实际代理出口未经验证。外部客户端的 DIRECT 分流规则可能直接访问目标，请核对该客户端的出站规则。"

@Composable
fun Deck(vm: DeckVm, authenticate: (Boolean) -> Unit) {
    val catalog = vm.catalog
    val snackbar = remember(catalog == null) { SnackbarHostState() }
    val view = LocalView.current
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    DisposableEffect(vm.page, vm.options.keepAwake, catalog != null) {
        view.keepScreenOn = vm.page == Page.TERMINAL && vm.options.keepAwake && catalog != null
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(vm, snackbar) {
        vm.notices.collect {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(it)
        }
    }
    DeckTheme(DeckThemeId.fromId(vm.options.theme), vm.options.black) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                if (catalog == null) Locked(vm, authenticate)
                else {
                    BackHandler(vm.editor != null || vm.page != Page.SERVERS) {
                        if (vm.editor != null) vm.editor = null
                        else if (vm.canNavigate()) vm.page = Page.SERVERS
                    }
                    when (val editor = vm.editor) {
                        is Server -> key(editor.id) { ServerForm(vm, editor) }
                        is Route -> key(editor.id) { RouteForm(vm, editor) }
                        else -> {
                            if (vm.panelServerId != null) PanelScreen(vm)
                            else Column(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    when (vm.page) {
                                        Page.SERVERS -> Servers(vm)
                                        Page.TERMINAL -> TerminalScreen(vm, keyboardOpen)
                                        Page.FILES -> FilesScreen(vm)
                                        Page.MONITOR -> MonitorScreen(vm)
                                        Page.SETTINGS -> Settings(vm)
                                    }
                                }
                                if (!keyboardOpen) Navigation(vm)
                            }
                        }
                    }
                    vm.testTrust?.let { (server, issue) ->
                        HostDialog(server, issue, { vm.testTrust = null }) {
                            vm.trust(server, issue.observed, true)
                        }
                    }
                }
                SnackbarHost(
                    snackbar,
                    Modifier.align(Alignment.BottomCenter)
                        .padding(bottom = if (keyboardOpen) 8.dp else 66.dp),
                )
            }
        }
    }
}

@Composable
private fun Navigation(vm: DeckVm) {
    HorizontalDivider(color = DeckColors.hair)
    Row(Modifier.fillMaxWidth().background(DeckColors.surfaceElevated).padding(vertical = 4.dp)) {
        Page.entries.forEach { page ->
            val current = vm.page == page
            val color by animateColorAsState(
                if (current) DeckColors.accent else DeckColors.mutedText,
                label = "nav",
            )
            val indicator by animateColorAsState(
                if (current) DeckColors.accentContainer else DeckColors.surfaceElevated,
                label = "indicator",
            )
            val icon =
                when (page) {
                    Page.SERVERS -> Glyph.Server
                    Page.TERMINAL -> Glyph.Terminal
                    Page.FILES -> Glyph.Folder
                    Page.MONITOR -> Glyph.Chart
                    Page.SETTINGS -> Glyph.Settings
                }
            Column(
                Modifier.weight(1f)
                    .selectable(selected = current, role = Role.Tab) {
                        if (vm.canNavigate()) vm.page = page
                    }
                    .padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(
                    Modifier.size(54.dp, 30.dp).background(indicator, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Mark(icon, if (current) DeckColors.onAccentContainer else color, 21)
                }
                Text(
                    page.title,
                    color = color,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun Locked(vm: DeckVm, auth: (Boolean) -> Unit) {
    var reset by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize()
            .background(Brush.radialGradient(listOf(DeckColors.accent.copy(.13f), DeckColors.background)))
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val badge = RoundedCornerShape(28.dp)
        Box(
            Modifier.size(92.dp)
                .background(DeckColors.accentContainer, badge)
                .border(1.dp, DeckColors.accent.copy(.38f), badge),
            contentAlignment = Alignment.Center,
        ) {
            Mark(Glyph.Layers, DeckColors.accent, 52)
        }
        Spacer(Modifier.height(18.dp))
        Text("VPS Deck", fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
        Spacer(Modifier.height(8.dp))
        Hint("私有终端与服务器管理")
        Spacer(Modifier.height(32.dp))
        if (vm.lockMessage.isNotEmpty()) {
            Hint(vm.lockMessage, DeckColors.amber)
            Spacer(Modifier.height(16.dp))
        }
        Primary(
            if (vm.busy) "正在处理…" else "验证身份并解锁",
            Modifier.widthIn(max = 360.dp).fillMaxWidth(),
            !vm.busy,
        ) {
            auth(false)
        }
        TextButton(enabled = !vm.busy, onClick = { auth(true) }) { Text("使用系统锁屏密码") }
        Spacer(Modifier.height(36.dp))
        Row(
            Modifier.background(DeckColors.surface, CircleShape)
                .border(1.dp, DeckColors.hair, CircleShape)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Mark(Glyph.Lock, DeckColors.muted, 15)
            Hint("凭据仅保存在此设备")
        }
        TextButton(onClick = { reset = true }, enabled = !vm.busy) {
            Text("重置本机数据", fontSize = 12.sp, color = DeckColors.mutedText)
        }
    }
    if (reset) WipeDialog(vm) { reset = false }
}

@Composable
fun WipeDialog(vm: DeckVm, dismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("清除全部本地数据？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint("将断开会话并永久删除服务器、凭据、主机指纹、代理、快捷命令和密钥。远程文件不受影响。", DeckColors.danger)
                Field("输入「清除」确认", text) { text = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    dismiss()
                    vm.wipe()
                },
                enabled = text == "清除",
            ) {
                Text("永久清除")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
fun HostDialog(s: Server, issue: ConnectionFailure.Trust, dismiss: () -> Unit, trust: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        icon = { Mark(Glyph.Shield, if (issue.changed) DeckColors.danger else DeckColors.amber, 30) },
        title = { Text(if (issue.changed) "主机密钥已改变" else "核对主机指纹") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(s.host + ":" + s.port, fontFamily = Mono)
                if (issue.changed) {
                    Hint("已阻止连接。请通过 VPS 控制台等独立渠道复核，确认原因后再编辑服务器指纹。", DeckColors.danger)
                    Hint("原指纹")
                    SelectionContainer { Text(s.fingerprint, fontFamily = Mono, fontSize = 14.sp) }
                } else Hint("首次连接尚未登录。请与可信渠道提供的 SSH 主机公钥指纹逐字比对后再信任。")
                Hint("收到的 SHA256 指纹")
                SelectionContainer {
                    Text(issue.observed, fontFamily = Mono, color = DeckColors.accent, fontSize = 15.sp)
                }
            }
        },
        confirmButton = {
            if (!issue.changed) TextButton(onClick = trust) { Text("已核对，信任并重连") }
            else TextButton(onClick = dismiss) { Text("保持阻止") }
        },
        dismissButton = { if (!issue.changed) TextButton(onClick = dismiss) { Text("取消") } },
    )
}
