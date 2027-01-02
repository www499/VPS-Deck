package dev.vpsdeck.ui

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import dev.vpsdeck.DeckVm
import dev.vpsdeck.PanelErrorKind
import dev.vpsdeck.core.*
import dev.vpsdeck.terminal.PanelView

@Composable
fun PanelScreen(vm: DeckVm) {
    val server = vm.catalog?.servers?.singleOrNull { it.id == vm.panelServerId } ?: return
    val route = vm.catalog?.routes?.singleOrNull { it.id == server.routeId }
    val label = route?.let { "${it.mode.title} · ${it.name}" } ?: "未配置代理"
    val entry = vm.panelEntry
    val error = vm.panelError
    var menu by remember { mutableStateOf(false) }
    var progress by remember(entry) { mutableIntStateOf(0) }
    var web by remember(entry) { mutableStateOf<PanelView?>(null) }
    var httpStatus by remember(entry) { mutableStateOf<Int?>(null) }
    val edit = {
        vm.closePanel()
        vm.editor = server
    }
    val reconnect = {
        httpStatus = null
        vm.openPanel(server)
    }
    BackHandler {
        val view = web
        if (view != null && view.canGoBack()) view.goBack() else vm.closePanel()
    }
    Column(Modifier.fillMaxSize().background(DeckColors.background)) {
        Row(
            Modifier.fillMaxWidth().background(DeckColors.surfaceElevated)
                .heightIn(min = 68.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(Glyph.Back, "关闭面板", DeckColors.ink, vm::closePanel)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        server.name, Modifier.weight(1f, fill = false), fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold, color = DeckColors.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.widthIn(max = 142.dp)) {
                        TagBadge(label, if (error == null) DeckColors.secondary else DeckColors.amber)
                    }
                }
                Text(
                    runCatching { server.panelDisplayUrl() }.getOrDefault("面板配置无效"),
                    fontFamily = Mono, fontSize = 12.sp, color = DeckColors.mutedText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Action(Glyph.Refresh, "刷新面板") {
                web?.reload() ?: reconnect()
            }
            Box {
                Action(Glyph.More, "面板操作") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("网页后退") }, enabled = web?.canGoBack() == true,
                        onClick = {
                            menu = false
                            web?.goBack()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("网页前进") }, enabled = web?.canGoForward() == true,
                        onClick = {
                            menu = false
                            web?.goForward()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("清除面板会话") },
                        onClick = {
                            menu = false
                            reconnect()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("编辑面板配置") },
                        onClick = {
                            menu = false
                            edit()
                        },
                    )
                }
            }
        }
        HorizontalDivider(color = DeckColors.hair)
        if (error == null) httpStatus?.let { status ->
            Row(
                Modifier.fillMaxWidth().background(DeckColors.amber.copy(alpha = 0.10f))
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text("服务端返回 HTTP $status", color = DeckColors.label(DeckColors.amber),
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Hint(when (status) {
                        404 -> "代理已连通，请核对面板路径或主机"
                        403 -> "代理已连通，面板拒绝访问"
                        in 500..599 -> "代理已连通，远程面板服务异常"
                        else -> "代理已连通，请核对面板配置"
                    })
                }
                TextButton(onClick = edit) { Text("编辑配置") }
                TextButton(onClick = reconnect) { Text("重新连接") }
                Action(Glyph.Close, "关闭提示") { httpStatus = null }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (error != null) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                    Panel {
                        IconBadge(Glyph.Shield, DeckColors.amber)
                        val title = when (error.kind) {
                            PanelErrorKind.DEVICE -> "本机 WebView 异常"
                            PanelErrorKind.NETWORK -> "网络或代理连接失败"
                            PanelErrorKind.TLS -> "HTTPS / TLS 握手失败"
                        }
                        Text(title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                        Hint(error.detail, DeckColors.danger)
                        Primary("重新连接", Modifier.fillMaxWidth(), run = reconnect)
                        if (error.kind != PanelErrorKind.DEVICE)
                            TextButton(onClick = edit, modifier = Modifier.fillMaxWidth()) { Text("编辑配置") }
                    }
                }
            } else if (entry != null) {
                val background = DeckColors.background.toArgb()
                key(entry) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            val holder = FrameLayout(context).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                            }
                            try {
                                val view = PanelView(
                                    context, entry.toUri().port,
                                    blocked = { vm.notice("已阻止面板访问外部地址") },
                                    failed = { vm.panelFailed(entry, it) },
                                    progress = { progress = it },
                                    httpError = { status -> httpStatus = status.takeUnless { it == 401 } },
                                    pageStarted = { httpStatus = null },
                                )
                                if (vm.attachPanel(entry, view::release)) {
                                    web = view
                                    view.setBackgroundColor(background)
                                    holder.addView(view)
                                    view.enter(entry)
                                } else view.release()
                            } catch (_: Exception) {
                                holder.post { vm.panelFailed(entry, "WebView 初始化失败") }
                            }
                            holder
                        },
                        onRelease = { holder -> (holder.getChildAt(0) as? PanelView)?.release() },
                    )
                }
            }
            if (error == null && vm.panelTrust == null && progress < 100) {
                if (progress == 0 && httpStatus == null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IconBadge(Glyph.Layers, DeckColors.secondary)
                        Text("正在加载 S-UI 面板", color = DeckColors.ink, fontWeight = FontWeight.SemiBold)
                    }
                }
                val bar = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(3.dp)
                if (progress == 0) LinearProgressIndicator(bar, color = DeckColors.accent)
                else LinearProgressIndicator({ progress / 100f }, bar, color = DeckColors.accent)
            }
        }
    }
    vm.panelTrust?.let { (s, issue) ->
        PanelCertDialog(s, issue, vm::closePanel) { vm.trustPanelCert(s, issue.observed) }
    }
}

@Composable
private fun PanelCertDialog(
    server: Server, issue: ConnectionFailure.Trust, dismiss: () -> Unit, trust: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        icon = { Mark(Glyph.Shield, if (issue.changed) DeckColors.danger else DeckColors.amber, 30) },
        title = { Text(if (issue.changed) "面板证书已改变" else "核对面板证书指纹") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(server.panelDisplayUrl(), fontFamily = Mono)
                if (issue.changed) {
                    Hint("已阻止连接。请通过 VPS 控制台核实变更原因，再编辑面板配置。", DeckColors.danger)
                    Hint("原指纹")
                    SelectionContainer { Text(server.panelCertPin, fontFamily = Mono, fontSize = 14.sp) }
                } else Hint("系统无法验证证书或主机名。请通过独立可信渠道逐字核对证书指纹后再信任。")
                Hint("收到的 SHA256 指纹")
                SelectionContainer {
                    Text(issue.observed, fontFamily = Mono, color = DeckColors.accent, fontSize = 15.sp)
                }
            }
        },
        confirmButton = {
            if (issue.changed) TextButton(onClick = dismiss) { Text("保持阻止") }
            else TextButton(onClick = trust) { Text("已核对，信任并重载") }
        },
        dismissButton = { if (!issue.changed) TextButton(onClick = dismiss) { Text("取消") } },
    )
}
