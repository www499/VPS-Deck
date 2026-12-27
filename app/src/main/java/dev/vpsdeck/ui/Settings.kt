package dev.vpsdeck.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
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
        Heading("设置") { Action(Glyph.Lock, "立即锁定", Accent) { vm.lock() } }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("网络路径")
            Panel {
                vm.catalog!!.routes.forEach { r ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Mark(Glyph.Route, Accent, 19)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Hint(r.mode.title + " · " + r.address + ":" + r.port)
                        }
                        Action(Glyph.Edit, "编辑代理") { vm.editor = r }
                        Action(Glyph.Trash, "删除代理") { del = r }
                    }
                    HorizontalDivider(color = Hair)
                }
                TextButton(onClick = { vm.editor = Route() }) {
                    Mark(Glyph.Add, Accent, 19)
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
                Toggle("OLED 纯黑", opts.black) { vm.updateOptions(opts.copy(black = it)) }
                Text("终端字号  " + opts.font + " px")
                var size by remember(opts.font) { mutableFloatStateOf(opts.font.toFloat()) }
                Slider(
                    value = size,
                    onValueChange = { size = it },
                    valueRange = 9f..30f,
                    steps = 20,
                    onValueChangeFinished = { vm.updateOptions(opts.copy(font = size.toInt())) },
                )
                Text(
                    "VPS Deck  /  中文 UTF-8",
                    fontFamily = Mono,
                    fontSize = size.toInt().sp,
                    color = Accent,
                )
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
                HorizontalDivider(color = Hair)
                TextButton(onClick = { wipe = true }) { Text("清除本机全部数据", color = Danger) }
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
