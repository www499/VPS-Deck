package dev.vpsdeck.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.vpsdeck.*
import dev.vpsdeck.core.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*

private data class Local(val uri: Uri, val name: String, val size: Long)

private class Document(val path: String, val original: String) {
    var value by mutableStateOf(original)
    var backup by mutableStateOf(true)
}

private class Input(
    val title: String,
    val label: String,
    initial: String = "",
    val detail: String = "",
    val action: (String) -> Unit,
) {
    var value by mutableStateOf(initial)
}

private class Ask(
    val title: String,
    val detail: String,
    val button: String,
    val danger: Boolean = false,
    val ok: () -> Unit,
)

private class Browser(
    val vm: DeckVm,
    val link: Link,
    val scope: CoroutineScope,
    val context: Context,
) {
    var directory by mutableStateOf("")
    var entries by mutableStateOf<List<Item>>(emptyList())
    var filter by mutableStateOf("")
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    var edit by mutableStateOf<Document?>(null)
    var input by mutableStateOf<Input?>(null)
    var ask by mutableStateOf<Ask?>(null)
    var pendingDownload by mutableStateOf<Item?>(null)
    var transfer by mutableStateOf<Transfer?>(null)
    var completed by mutableLongStateOf(0L)
    var total by mutableLongStateOf(-1L)
    var label by mutableStateOf("")
    var hidden by mutableStateOf(false)
    var results by mutableStateOf<SearchResult?>(null)
    var searchingTree by mutableStateOf(false)
    @Volatile var stopSearch = false

    fun searchChildren() {
        val query = filter.trim()
        val root = directory
        val includeHidden = hidden
        ask =
            Ask(
                "搜索所有子目录？",
                root + "\n查找包含「" + query + "」的名称。最多读取 128 个目录、5000 项，显示前 200 个结果。不跟随符号链接。",
                "搜索",
            ) {
                stopSearch = false
                searchingTree = true
                results = null
                request({ search(root, query, includeHidden, true) { stopSearch } }) {
                    results = it
                }
            }
    }

    fun <T> request(block: RemoteFiles.() -> T, finish: (T) -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { link.files(block) }
                busy = false
                transfer = null
                searchingTree = false
                finish(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                busy = false
                searchingTree = false
                error =
                    when {
                        transfer?.stopped == true -> "操作已取消。下载时请检查本地是否有未完成文件。"
                        e is FileProblem -> e.message ?: "文件操作失败"
                        else -> "无法操作文件，请检查 SFTP 子系统、目录权限与存储空间"
                    }
                transfer = null
            }
        }
    }

    fun load(path: String = directory) {
        request({
            val dest = path.ifBlank { home }
            dest to list(dest)
        }) { (p, files) ->
            if (directory != p || results != null) filter = ""
            results = null
            directory = p
            entries = files
        }
    }

    fun mutate(block: RemoteFiles.() -> Unit) = request(block) { load() }

    fun text(item: Item) {
        request({ readText(item.path) }) { edit = Document(item.path, it) }
    }

    fun make(folder: Boolean) {
        input =
            Input(if (folder) "新建文件夹" else "新建文件", "名称") { name ->
                val dest = Paths.child(directory, name)
                mutate { if (folder) mkdir(dest) else upload(dest, byteArrayOf().inputStream(), 0) }
            }
    }

    fun rename(item: Item) {
        input =
            Input("重命名或移动", "新绝对路径", item.path, "可修改目录或文件名。不会主动覆盖同名目标。") { path ->
                Paths.absolute(path)
                ask =
                    Ask("移动项目？", item.path + "\n→ " + path, "移动") {
                        mutate { move(item.path, path) }
                    }
            }
    }

    fun rights(item: Item) {
        input =
            Input(
                "修改文件权限",
                "三位八进制",
                item.mode.toString(8).padStart(3, '0'),
                item.rights + "  ·  " + item.name,
            ) { mode ->
                if (!Regex("[0-7]{3}").matches(mode)) throw FileProblem("请输入三位八进制数字")
                ask =
                    Ask("更改权限？", item.path + "\n" + item.rights + " → " + mode, "更改", true) {
                        mutate { chmod(item.path, mode) }
                    }
            }
    }

    fun delete(item: Item, tree: Boolean) {
        if (tree) {
            input =
                Input(
                    "递归删除",
                    "输入目录名确认",
                    detail = "永久删除 " + item.path + " 和其中所有内容，不跟随符号链接。中断可能只删除部分内容。",
                ) { name ->
                    if (name != item.name) throw FileProblem("目录名不一致")
                    ask =
                        Ask("确认永久删除目录树？", item.path, "递归删除", true) {
                            mutate { remove(item.path, true) }
                        }
                }
        } else
            ask =
                Ask(
                    "确认删除？",
                    item.path + if (item.directory) "\n只删除空目录。" else "\n此操作无法撤销。",
                    "删除",
                    true,
                ) {
                    mutate { remove(item.path) }
                }
    }

    fun begin(name: String): Transfer {
        completed = 0
        total = -1
        label = name
        var last = 0L
        return Transfer { done, size ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (done == size || done == 0L || now - last >= 120) {
                last = now
                scope.launch {
                    completed = done
                    total = size
                }
            }
        }
            .also { transfer = it }
    }

    fun uploadLocal(uri: Uri) {
        scope.launch {
            try {
                val metadata =
                    withContext(Dispatchers.IO) {
                        require(uri.scheme == "content")
                        val fields = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                        context.contentResolver.query(uri, fields, null, null, null)?.use { cursor
                            ->
                            check(cursor.moveToFirst())
                            val name =
                                cursor.getString(
                                    cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                                )
                            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                            Local(
                                uri,
                                name ?: "upload",
                                if (size < 0 || cursor.isNull(size)) -1 else cursor.getLong(size),
                            )
                        } ?: Local(uri, "upload", -1)
                    }
                input =
                    Input("上传文件", "远程文件名", metadata.name, bytes(metadata.size)) { name ->
                        val dest = Paths.child(directory, name)
                        request({ lookup(dest) }) { found ->
                            if (found != null && !found.regular) {
                                error = "不能覆盖目录、链接或特殊文件"
                                return@request
                            }
                            ask =
                                Ask(
                                    if (found == null) "确认上传？" else "覆盖远程文件？",
                                    dest +
                                        if (found != null) "\n将替换原文件。所有者、扩展属性和 ACL 可能改变。" else "",
                                    if (found == null) "上传" else "覆盖",
                                    found != null,
                                ) {
                                    val task = begin("上传 · $name")
                                    mutate {
                                        requireNotNull(
                                                context.contentResolver.openInputStream(
                                                    metadata.uri
                                                )
                                            )
                                            .use {
                                                upload(dest, it, metadata.size, found != null, task)
                                            }
                                    }
                                }
                        }
                    }
            } catch (_: Exception) {
                error = "无法读取选中的文件"
            }
        }
    }

    fun downloadTo(uri: Uri) {
        val item = pendingDownload ?: return
        pendingDownload = null
        if (uri.scheme != "content") {
            error = "请选择系统文件提供程序"
            return
        }
        val task = begin("下载 · " + item.name)
        request({
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                download(item.path, it, task)
            }
        }) {
            vm.notice("已保存到所选位置")
        }
    }

    fun save(doc: Document) {
        val content = doc.value
        ask =
            Ask(
                "确认覆盖远程文件？",
                doc.path +
                    (if (doc.backup) "\n先保存一份 .bak 备份。" else "\n未启用备份。") +
                    "\n通过临时文件替换，所有者、扩展属性及 ACL 可能改变。",
                "保存",
                true,
            ) {
                request({ saveText(doc.path, doc.original, content, doc.backup) }) { backup ->
                    edit = null
                    vm.notice(backup?.let { "已保存，备份位于 $it" } ?: "修改已保存")
                    load()
                }
            }
    }

    fun exitEdit() {
        val doc = edit ?: return
        if (doc.value != doc.original) ask = Ask("放弃未保存修改？", doc.path, "放弃", true) { edit = null }
        else edit = null
    }
}

@Composable
fun FilesScreen(vm: DeckVm) {
    ConnectedPane(vm, "文件") { _, link, server ->
        val scope = rememberCoroutineScope()
        val ctx = LocalContext.current
        val b = remember { Browser(vm, link, scope, ctx) }
        val pick =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
                it?.let(b::uploadLocal)
            }
        val destination =
            rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/octet-stream")
            ) {
                it?.let(b::downloadTo)
            }
        LaunchedEffect(link) { b.load(server.directory) }
        val dirty = b.edit?.let { it.original != it.value } ?: false
        DisposableEffect(b, b.busy, dirty) {
            vm.fileNavigationBlock =
                when {
                    b.busy -> "正在操作文件，请等待完成或取消传输"
                    dirty -> "请先保存修改，或返回目录放弃修改"
                    else -> null
                }
            onDispose { vm.fileNavigationBlock = null }
        }
        DisposableEffect(b) {
            onDispose {
                b.stopSearch = true
                b.transfer?.cancel()
            }
        }
        BackHandler(
            b.edit != null || b.results != null || b.directory !in listOf("", "/") || b.busy
        ) {
            when {
                b.busy -> {
                    b.stopSearch = true
                    b.transfer?.cancel()
                }
                b.edit != null -> b.exitEdit()
                b.results != null -> {
                    b.results = null
                    b.filter = ""
                }
                else -> b.load(Paths.parent(b.directory))
            }
        }
        if (b.error.isNotBlank())
            Hint(b.error, DeckColors.danger, Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
        if (b.busy) {
            val task = b.transfer
            if (b.searchingTree)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Hint("正在搜索子目录…", DeckColors.accent, Modifier.weight(1f))
                    TextButton(onClick = { b.stopSearch = true }) { Text("取消搜索") }
                }
            else if (task == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Hint(b.label, DeckColors.accent)
                            Hint(bytes(b.completed) + " / " + bytes(b.total))
                        }
                        TextButton(onClick = { task.cancel() }) { Text("取消传输") }
                    }
                    if (b.total > 0)
                        LinearProgressIndicator(
                            progress = { (b.completed.toFloat() / b.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
        }
        val editor = b.edit
        if (editor == null) {
            Directory(b, { pick.launch(arrayOf("*/*")) }) { item ->
                b.ask =
                    Ask("下载文件？", item.path + "\n将由系统选择保存位置，请检查是否有同名文件。", "选择位置") {
                        b.pendingDownload = item
                        destination.launch(item.name)
                    }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Action(Glyph.Back, "返回目录") { if (!b.busy) b.exitEdit() }
                Text(
                    editor.path,
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = Mono,
                )
                TextButton(
                    onClick = { b.save(editor) },
                    enabled = !b.busy && editor.original != editor.value,
                ) {
                    Text("保存")
                }
            }
            Row(
                Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = editor.backup, onCheckedChange = { editor.backup = it })
                Text("保存前备份", fontSize = 14.sp)
            }
            OutlinedTextField(
                editor.value,
                { editor.value = it },
                Modifier.weight(1f).fillMaxWidth().padding(10.dp),
                textStyle = LocalTextStyle.current.copy(fontFamily = Mono, fontSize = 14.sp),
                enabled = !b.busy,
            )
        }
        b.ask?.let { q ->
            Verify(q.title, q.detail, q.button, q.danger, { b.ask = null }) {
                b.ask = null
                q.ok()
            }
        }
        b.input?.let { model ->
            var invalid by remember(model) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { b.input = null },
                title = { Text(model.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (model.detail.isNotEmpty()) Hint(model.detail)
                        Field(model.label, model.value) { model.value = it }
                        if (invalid.isNotEmpty()) Hint(invalid, DeckColors.danger)
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            try {
                                model.action(model.value)
                                b.input = null
                            } catch (e: FileProblem) {
                                invalid = e.message ?: "名称无效"
                            }
                        }
                    ) {
                        Text("继续")
                    }
                },
                dismissButton = { TextButton(onClick = { b.input = null }) { Text("取消") } },
            )
        }
    }
}

@Composable
private fun ColumnScope.Directory(b: Browser, pick: () -> Unit, download: (Item) -> Unit) {
    var extra by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val visible =
        b.results?.matches
            ?: remember(b.entries, b.filter, b.hidden) {
                b.entries.filter {
                    (b.hidden || !it.name.startsWith('.')) && it.name.contains(b.filter, true)
                }
            }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Action(Glyph.Back, "上级目录") {
            if (!b.busy && b.directory.isNotEmpty()) b.load(Paths.parent(b.directory))
        }
        Text(
            b.directory.ifEmpty { "主目录" },
            Modifier.weight(1f).clip(CircleShape).background(DeckColors.accentContainer)
                .clickable(enabled = !b.busy) {
                    b.input = Input("跳转到目录", "绝对路径", b.directory) { b.load(Paths.absolute(it)) }
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontFamily = Mono,
            color = DeckColors.onAccentContainer,
        )
        Action(Glyph.Search, "搜索当前目录") {
            if (!b.busy) {
                searching = !searching
                if (!searching) {
                    b.filter = ""
                    b.results = null
                }
            }
        }
        Action(Glyph.Refresh, "刷新文件") { if (!b.busy) b.load() }
        Box {
            Action(Glyph.More, "文件操作") { if (!b.busy) extra = true }
            DropdownMenu(expanded = extra, onDismissRequest = { extra = false }) {
                DropdownMenuItem(
                    text = { Text("返回主目录") },
                    onClick = {
                        extra = false
                        b.load("")
                    },
                )
                DropdownMenuItem(
                    text = { Text("上传文件") },
                    enabled = b.directory.isNotBlank(),
                    onClick = {
                        extra = false
                        pick()
                    },
                )
                DropdownMenuItem(
                    text = { Text("新建文件") },
                    enabled = b.directory.isNotBlank(),
                    onClick = {
                        extra = false
                        b.make(false)
                    },
                )
                DropdownMenuItem(
                    text = { Text("新建文件夹") },
                    enabled = b.directory.isNotBlank(),
                    onClick = {
                        extra = false
                        b.make(true)
                    },
                )
                DropdownMenuItem(
                    text = { Text(if (b.hidden) "隐藏点文件" else "显示点文件") },
                    onClick = {
                        extra = false
                        b.results = null
                        b.hidden = !b.hidden
                    },
                )
            }
        }
    }
    if (searching && !b.searchingTree)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Field("按名称搜索", b.filter, Modifier.weight(1f)) {
                b.results = null
                b.filter = it
            }
            TextButton(
                onClick = { b.searchChildren() },
                enabled = b.filter.isNotBlank() && b.directory.isNotEmpty() && !b.busy,
            ) {
                Text("含子目录")
            }
        }
    b.results?.let { r ->
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Hint(
                "已查 " +
                    r.folders +
                    " 个目录 · 跳过 " +
                    r.skipped +
                    " 项" +
                    if (r.limited) " · 仅部分结果" else "",
                if (r.limited) DeckColors.amber else DeckColors.accent,
                Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    b.results = null
                    b.filter = ""
                }
            ) {
                Text("退出搜索")
            }
        }
    }
    Hint(
        "SFTP   /   " + visible.size + " 项" + if (!b.hidden) "   ·   不显示点文件" else "",
        DeckColors.muted,
        Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
    )
    val stamp = remember { SimpleDateFormat("MM-dd HH:mm", Locale.ROOT) }
    key(b.directory) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 14.dp)) {
            items(visible, key = { it.path }) { item ->
                var menu by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !b.busy) {
                            when {
                                item.directory -> b.load(item.path)
                                item.regular -> b.text(item)
                                else -> menu = true
                            }
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when {
                        item.directory -> IconBadge(Glyph.Folder, DeckColors.accent)
                        item.link -> IconBadge(Glyph.Route, DeckColors.secondary)
                        else -> IconBadge(Glyph.File, DeckColors.muted)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 15.sp,
                        )
                        if (b.results != null) Hint(Paths.parent(item.path), DeckColors.secondary)
                        Text(
                            item.rights +
                                "  " +
                                stamp.format(Date(item.time)) +
                                if (item.regular) "  " + bytes(item.bytes) else "",
                            fontFamily = Mono,
                            color = DeckColors.mutedText,
                            fontSize = 11.sp,
                            lineHeight = 18.sp,
                        )
                    }
                    Box {
                        Action(Glyph.More, "项目操作") { if (!b.busy) menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (item.regular) {
                                DropdownMenuItem(
                                    text = { Text("下载") },
                                    onClick = {
                                        menu = false
                                        download(item)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("编辑文本") },
                                    onClick = {
                                        menu = false
                                        b.text(item)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("重命名或移动") },
                                onClick = {
                                    menu = false
                                    b.rename(item)
                                },
                            )
                            if (!item.link)
                                DropdownMenuItem(
                                    text = { Text("权限 · " + item.mode.toString(8)) },
                                    onClick = {
                                        menu = false
                                        b.rights(item)
                                    },
                                )
                            DropdownMenuItem(
                                text = {
                                    Text(if (item.directory) "删除空目录" else "删除", color = DeckColors.danger)
                                },
                                onClick = {
                                    menu = false
                                    b.delete(item, false)
                                },
                            )
                            if (item.directory)
                                DropdownMenuItem(
                                    text = { Text("递归删除", color = DeckColors.danger) },
                                    onClick = {
                                        menu = false
                                        b.delete(item, true)
                                    },
                                )
                        }
                    }
                }
                HorizontalDivider(color = DeckColors.hair)
            }
        }
    }
}
