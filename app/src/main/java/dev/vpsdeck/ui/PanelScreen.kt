package dev.vpsdeck.ui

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
            Action(Glyph.Refresh, "刷新面板") { web?.reload() ?: vm.openPanel(server) }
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
                            vm.openPanel(server)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("编辑面板配置") },
                        onClick = {
                            menu = false
                            vm.closePanel()
                            vm.editor = server
                        },
                    )
                }
            }
        }
        HorizontalDivider(color = DeckColors.hair)
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (error != null) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                    Panel {
                        IconBadge(Glyph.Shield, DeckColors.amber)
                        Text("面板连接已阻止", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                        Hint(error, DeckColors.danger)
                        Hint("请检查面板地址与所选代理。连接失败时不会回退直连。")
                        Primary("重新连接", Modifier.fillMaxWidth()) { vm.openPanel(server) }
                    }
                }
            } else if (entry != null) {
                val background = DeckColors.background.toArgb()
                key(entry) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            val holder = FrameLayout(context)
                            try {
                                val view = PanelView(
                                    context, entry.toUri().port,
                                    blocked = { vm.notice("已阻止面板访问外部地址") },
                                    failed = { vm.panelFailed(entry) },
                                    progress = { progress = it },
                                )
                                if (vm.attachPanel(entry, view::release)) {
                                    web = view
                                    view.setBackgroundColor(background)
                                    holder.addView(view)
                                    view.enter(entry)
                                } else view.release()
                            } catch (_: Exception) {
                                holder.post { vm.panelFailed(entry) }
                            }
                            holder
                        },
                        onRelease = { holder -> (holder.getChildAt(0) as? PanelView)?.release() },
                    )
                }
            }
            if (error == null && progress < 100) {
                if (progress == 0) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IconBadge(Glyph.Layers, DeckColors.secondary)
                        Text("正在加载 S-UI 面板", color = DeckColors.ink, fontWeight = FontWeight.SemiBold)
                        Hint("正在通过所选代理建立连接")
                    }
                }
                val bar = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(3.dp)
                if (progress == 0) LinearProgressIndicator(bar, color = DeckColors.accent)
                else LinearProgressIndicator({ progress / 100f }, bar, color = DeckColors.accent)
            }
        }
        HorizontalDivider(color = DeckColors.hair)
        Row(
            Modifier.fillMaxWidth().background(DeckColors.surfaceElevated)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Mark(Glyph.Route, DeckColors.secondary, 15)
            Text(
                "代理转发 · $label · 仅允许当前面板流量", color = DeckColors.mutedText,
                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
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
