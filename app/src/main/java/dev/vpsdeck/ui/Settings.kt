package dev.vpsdeck.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.vpsdeck.*
import dev.vpsdeck.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Settings(vm: DeckVm) {
    val opts = vm.options
    var del by remember { mutableStateOf<Route?>(null) }
    var wipe by remember { mutableStateOf(false) }
    Column {
        Heading("设置") { Action(Glyph.Lock, "立即锁定", DeckColors.accent) { vm.lock() } }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("外观与主题")
            ThemeGrid(DeckThemeId.fromId(opts.theme), opts.black) { theme ->
                vm.updateOptions(opts.copy(theme = theme.id))
            }
            Panel {
                Toggle("OLED 纯黑", opts.black, if (DeckColors.isLight) "仅在深色主题下生效" else null) {
                    vm.updateOptions(opts.copy(black = it))
                }
            }
            Section("网络路径")
            Panel {
                vm.catalog!!.routes.forEach { r ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Mark(Glyph.Route, DeckColors.accent, 19)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Hint(r.mode.title + " · " + r.address + ":" + r.port)
                        }
                        Action(Glyph.Edit, "编辑代理") { vm.editor = r }
                        Action(Glyph.Trash, "删除代理") { del = r }
                    }
                    HorizontalDivider(color = DeckColors.hair)
                }
                TextButton(onClick = { vm.editor = Route() }) {
                    Mark(Glyph.Add, DeckColors.accent, 19)
                    Text("  添加代理")
                }
                ExitNotice()
                Hint(Route.VPN_REASON)
            }
            Section("终端")
            Panel {
                Toggle(
                    "解锁后自动连接",
                    opts.auto,
                    vm.catalog!!.servers.firstOrNull { it.auto }?.let { "默认服务器 · " + it.name }
                        ?: "请在服务器配置中指定默认服务器",
                ) {
                    vm.updateOptions(opts.copy(auto = it))
                }
                Toggle("终端保持亮屏", opts.keepAwake) { vm.updateOptions(opts.copy(keepAwake = it)) }
                Text("终端字号  " + opts.font + " px")
                var size by remember(opts.font) { mutableFloatStateOf(opts.font.toFloat()) }
                Slider(
                    value = size,
                    onValueChange = { size = it },
                    valueRange = 9f..30f,
                    steps = 20,
                    onValueChangeFinished = { vm.updateOptions(opts.copy(font = size.toInt())) },
                )
                TerminalPreview(DeckColors.terminal, size.toInt())
            }
            Section("快捷命令")
            Panel { ShortcutList(vm) }
            Section("安全")
            Panel {
                Text("切换到后台后锁定")
                ScrollRow {
                    listOf(0, 15, 30, 60, 300).forEach { sec ->
                        Pick(
                            when (sec) {
                                0 -> "立即"
                                60 -> "1 分钟"
                                300 -> "5 分钟"
                                else -> "$sec 秒"
                            },
                            opts.lockSeconds == sec,
                        ) {
                            vm.updateOptions(opts.copy(lockSeconds = sec))
                        }
                    }
                }
                Hint("锁屏立即断开。前台无操作 15 分钟也会锁定。锁定会关闭所有 SSH 通道、清除内存终端记录。可通过 tmux 保持远程任务。")
                Hint("加密存储使用 Android Keystore。未启用云备份，应用不上传凭据或终端记录。请使用可信输入法与文件提供程序。")
                HorizontalDivider(color = DeckColors.hair)
                TextButton(onClick = { wipe = true }) { Text("清除本机全部数据", color = DeckColors.danger) }
            }
            LicenseSection()
            Hint("VPS Deck   ·   本机运行   ·   无广告与统计 SDK")
            Spacer(Modifier.height(12.dp))
        }
    }
    del?.let { r ->
        Verify("删除代理？", r.name + " 将从本机移除，已关联的代理不可删除。", "删除", true, { del = null }) {
            vm.deleteRoute(r)
            del = null
        }
    }
    if (wipe) WipeDialog(vm) { wipe = false }
}

@Composable
private fun LicenseSection() {
    val context = LocalContext.current
    val version = remember {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    var selected by remember { mutableStateOf<Int?>(null) }
    val entries = remember {
        listOf(
            "AndroidX · Kotlin · Okio" to "Apache-2.0.txt",
            "JSch" to "jsch-LICENSE.txt",
            "JZlib" to "jsch-LICENSE.JZlib.txt",
            "jBCrypt" to "jsch-LICENSE.jBCrypt.txt",
            "Bouncy Castle" to "bouncycastle-MIT.txt",
            "xterm.js" to "xterm-MIT.txt",
        )
    }
    Section("关于 · v" + version)
    TextButton(onClick = { selected = -1 }) { Text("开源组件和许可证") }
    selected?.let { index ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(if (index < 0) "开源组件" else entries[index].first) },
            text = {
                key(index) {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        if (index < 0) {
                            entries.forEachIndexed { i, (name, _) ->
                                TextButton(onClick = { selected = i }) { Text(name) }
                            }
                        } else {
                            val data by
                                produceState("", index) {
                                    value =
                                        withContext(Dispatchers.IO) {
                                            context.assets
                                                .open(entries[index].second)
                                                .bufferedReader()
                                                .use { it.readText() }
                                        }
                                }
                            Text(data, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selected = if (index < 0) null else -1 }) {
                    Text(if (index < 0) "完成" else "返回")
                }
            },
        )
    }
}

@Composable
private fun ThemeGrid(selected: DeckThemeId, oled: Boolean, select: (DeckThemeId) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DeckThemeId.entries.chunked(2).forEach { pair ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { theme ->
                    val chosen = theme == selected
                    val palette = remember(theme, oled) { theme.resolve(oled) }
                    Column(
                        Modifier.weight(1f).fillMaxHeight().clip(Curve)
                            .background(DeckColors.surface)
                            .border(
                                if (chosen) 2.dp else 1.dp,
                                if (chosen) DeckColors.accent else DeckColors.hair,
                                Curve,
                            )
                            .selectable(chosen, role = Role.RadioButton) { select(theme) }
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MiniDashboard(palette, chosen)
                        Text(
                            theme.title,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                theme.subtitle,
                                color = DeckColors.mutedText,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                            Text(
                                if (palette.isLight) "浅色" else "深色",
                                Modifier.background(palette.surfaceElevated, CircleShape)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                color = palette.ink,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                            )
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MiniDashboard(colors: DeckPalette, chosen: Boolean) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.fillMaxWidth().background(colors.background, shape)
            .border(1.dp, colors.hair, shape).padding(9.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Mark(Glyph.Layers, colors.accent, 13)
                Box(Modifier.size(40.dp, 4.dp).background(colors.ink, CircleShape))
            }
            Row(
                Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(6.dp)).padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Mark(Glyph.Server, colors.secondary, 16)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth(.65f).height(3.dp).background(colors.ink, CircleShape))
                    Box(Modifier.fillMaxWidth(.88f).height(3.dp).background(colors.hair, CircleShape))
                }
                Box(Modifier.size(18.dp, 8.dp).background(colors.accent, CircleShape))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf(colors.accent, colors.secondary, colors.success, colors.amber).forEach {
                    Box(Modifier.size(9.dp).background(it, CircleShape))
                }
            }
        }
        if (chosen) {
            Box(
                Modifier.align(Alignment.TopEnd).size(18.dp).background(colors.accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Mark(Glyph.Check, colors.onAccent, 14)
            }
        }
    }
}

@Composable
private fun TerminalPreview(colors: TerminalPalette, size: Int) {
    val prompt = buildAnnotatedString {
        withStyle(SpanStyle(color = colors.green.asColor())) { append("ops@deck") }
        withStyle(SpanStyle(color = colors.blue.asColor())) { append(" ~ ") }
        append("$ uptime\n")
        withStyle(SpanStyle(color = colors.magenta.asColor())) { append("运行时间 ") }
        append("8d 02h 16m ")
        withStyle(SpanStyle(color = colors.cursor.asColor())) { append("█") }
    }
    Text(
        prompt,
        Modifier.fillMaxWidth().background(colors.background.asColor(), ControlShape)
            .border(1.dp, if (DeckColors.isLight) DeckColors.outline.copy(alpha = .45f) else DeckColors.hair, ControlShape)
            .padding(12.dp),
        fontFamily = Mono,
        fontSize = size.sp,
        lineHeight = (size * 1.45f).sp,
        color = colors.foreground.asColor(),
    )
}
