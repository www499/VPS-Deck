package dev.vpsdeck.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.vpsdeck.*
import dev.vpsdeck.store.Shortcut

@Composable
fun ShortcutList(vm: DeckVm, run: ((String) -> Unit)? = null) {
    val shortcuts = vm.catalog?.shortcuts.orEmpty()
    var editor by remember { mutableStateOf<Int?>(null) }
    var delete by remember { mutableStateOf<Int?>(null) }
    var execute by remember { mutableStateOf<Shortcut?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (shortcuts.isEmpty()) Hint("可保存常用的单行命令。请勿在命令里填写密码或令牌。")
        shortcuts.forEachIndexed { index, shortcut ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(shortcut.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        shortcut.command,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                            .background(DeckColors.surfaceSubtle, ControlShape)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        color = DeckColors.ink,
                        fontFamily = Mono,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (run == null) {
                    Action(Glyph.Edit, "编辑命令") { editor = index }
                    Action(Glyph.Trash, "删除命令") { delete = index }
                } else {
                    TextButton(onClick = { execute = shortcut }) { Text("执行") }
                }
            }
            HorizontalDivider(color = DeckColors.hair)
        }
        TextButton(onClick = { editor = -1 }) {
            Mark(Glyph.Add, DeckColors.accent, 18)
            Text("  新建快捷命令")
        }
    }
    editor?.let { idx ->
        val item = shortcuts.getOrNull(idx)
        var title by remember { mutableStateOf(item?.title.orEmpty()) }
        var cmd by remember { mutableStateOf(item?.command.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editor = null },
            title = { Text("快捷命令") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field("名称", title) { title = it }
                    Field("命令", cmd) { cmd = it }
                    Hint("保存到本机加密目录。每次执行前都需要确认。")
                }
            },
            confirmButton = {
                TextButton(
                    enabled =
                        !vm.busy &&
                            title.isNotBlank() &&
                            cmd.isNotBlank() &&
                            cmd.none { it.isISOControl() } &&
                            cmd.length <= 4096,
                    onClick = {
                        val entry = Shortcut(title.trim(), cmd)
                        vm.change({ c ->
                            val list = c.shortcuts.toMutableList()
                            if (idx < 0) list.add(entry) else list[idx] = entry
                            c.copy(shortcuts = list)
                        }) {
                            editor = null
                        }
                    },
                ) {
                    Text("保存")
                }
            },
            dismissButton = { TextButton(onClick = { editor = null }) { Text("取消") } },
        )
    }
    delete?.let { idx ->
        Verify(
            "删除快捷命令？",
            shortcuts.getOrNull(idx)?.title.orEmpty(),
            "删除",
            true,
            { delete = null },
        ) {
            vm.change({ it.copy(shortcuts = it.shortcuts.filterIndexed { i, _ -> i != idx }) }) {
                delete = null
            }
        }
    }
    execute?.let { item ->
        AlertDialog(
            onDismissRequest = { execute = null },
            title = { Text("发送并回车？") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Hint("确认当前终端位于预期的 Shell 提示符，命令会原样发送。", DeckColors.amber)
                    Text(
                        item.command,
                        Modifier.fillMaxWidth().background(DeckColors.surfaceSubtle, ControlShape).padding(12.dp),
                        fontFamily = Mono,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        execute = null
                        run?.invoke(item.command)
                    }
                ) {
                    Text("确认执行")
                }
            },
            dismissButton = { TextButton(onClick = { execute = null }) { Text("取消") } },
        )
    }
}
