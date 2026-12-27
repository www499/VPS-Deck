package dev.vpsdeck.core

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SftpProgressMonitor
import java.io.*
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class FileProblem(message: String) : IOException(message)

object Paths {
    fun child(parent: String, name: String): String {
        if (
            name.isBlank() ||
                name == "." ||
                name == ".." ||
                name.toByteArray().size > 255 ||
                name.any { it.isISOControl() || it in "/*?\\" }
        )
            throw FileProblem("文件名无效，暂不支持通配符、反斜杠或控制字符")
        return absolute(parent.trimEnd('/') + "/" + name)
    }

    fun absolute(path: String): String {
        if (path == "/") return path
        if (
            !path.startsWith('/') ||
                path.length > 4096 ||
                path.any { it.isISOControl() || it in "*?\\" } ||
                path.drop(1).split('/').any { it.isBlank() || it == "." || it == ".." }
        )
            throw FileProblem("请输入完整的绝对路径，不含通配符、空段或相对目录")
        return path
    }

    fun parent(path: String): String = absolute(path).substringBeforeLast('/').ifEmpty { "/" }
}

data class Item(
    val name: String,
    val path: String,
    val directory: Boolean,
    val link: Boolean,
    val regular: Boolean,
    val bytes: Long,
    val time: Long,
    val rights: String,
    val mode: Int,
)

data class SearchResult(
    val matches: List<Item>,
    val folders: Int,
    val skipped: Int,
    val limited: Boolean,
)

class Transfer(private val progress: (Long, Long) -> Unit = { _, _ -> }) {
    private val cancelled = AtomicBoolean()
    private var done = 0L
    var length = -1L
    val stopped
        get() = cancelled.get()

    fun cancel() {
        cancelled.set(true)
    }

    fun check() {
        if (stopped) throw FileProblem("已取消传输")
    }

    internal val monitor =
        object : SftpProgressMonitor {
            override fun init(op: Int, src: String?, dest: String?, max: Long) {
                done = 0
                if (max >= 0) length = max
                progress(0, length)
            }

            override fun count(count: Long): Boolean {
                done += count
                progress(done, length)
                return !stopped
            }

            override fun end() {
                progress(done, length)
            }
        }
}

fun <T> Link.files(block: RemoteFiles.() -> T): T {
    verify()
    val channel = session.openChannel("sftp") as ChannelSftp
    try {
        channel.connect(10000)
        verify()
        return RemoteFiles(channel).block()
    } catch (e: SftpException) {
        throw FileProblem(
            when (e.id) {
                ChannelSftp.SSH_FX_PERMISSION_DENIED -> "远程用户权限不足"
                ChannelSftp.SSH_FX_NO_SUCH_FILE -> "文件或目录不存在"
                ChannelSftp.SSH_FX_OP_UNSUPPORTED -> "服务器不支持所需的安全文件操作"
                else -> "SFTP 操作失败，请检查路径、权限和可用空间"
            }
        )
    } finally {
        channel.disconnect()
    }
}

class RemoteFiles internal constructor(private val s: ChannelSftp) {
    val home: String
        get() = Paths.absolute(s.home)

    private fun safe(path: String) =
        Paths.absolute(path).also { if (it == "/") throw FileProblem("禁止操作根目录") }

    private fun entry(name: String, path: String, a: SftpATTRS) =
        Item(
            name,
            path,
            a.isDir,
            a.isLink,
            a.isReg,
            a.size,
            a.mTime.toLong() * 1000,
            a.permissionsString,
            a.permissions and 511,
        )

    fun list(path: String): List<Item> {
        val dir = Paths.absolute(path)
        val attrs = s.lstat(dir)
        if (!attrs.isDir || attrs.isLink) throw FileProblem("请选择真实目录")
        val items = mutableListOf<Item>()
        var over = false
        s.ls(dir) { file ->
            if (file.filename !in listOf(".", "..")) {
                if (items.size >= 10000) {
                    over = true
                    return@ls ChannelSftp.LsEntrySelector.BREAK
                }
                if ('/' in file.filename || file.filename.isEmpty()) throw FileProblem("不安全的远程目录项")
                val full = dir.trimEnd('/') + "/" + file.filename
                items += entry(file.filename, full, file.attrs)
            }
            ChannelSftp.LsEntrySelector.CONTINUE
        }
        if (over) throw FileProblem("目录超过 10000 项，请输入更具体的路径")
        if (items.map { it.path }.toSet().size != items.size) throw FileProblem("目录出现重复项目，已停止")
        return items.sortedWith(
            compareByDescending<Item> { it.directory }.thenBy { it.name.lowercase() }
        )
    }

    /** Explicit, bounded read-only search. Never follow a directory link or pass a glob to SFTP. */
    fun search(
        root: String,
        query: String,
        hidden: Boolean = false,
        confirmed: Boolean = false,
        cancelled: () -> Boolean = { false },
    ): SearchResult {
        if (!confirmed) throw FileProblem("需要确认搜索子目录")
        if (query.isBlank()) throw FileProblem("请填写文件名关键词")
        val queue = java.util.ArrayDeque<Pair<String, Int>>()
        queue.add(Paths.absolute(root) to 0)
        val matches = mutableListOf<Item>()
        var folders = 0
        var visited = 0
        var skipped = 0
        var limited = false
        val started = System.nanoTime()
        while (queue.isNotEmpty()) {
            if (cancelled()) throw FileProblem("已取消搜索")
            if (folders >= 128 || System.nanoTime() - started >= 20000000000L) {
                limited = true
                break
            }
            val (dir, depth) = queue.removeFirst()
            val children =
                try {
                    if (s.realpath(dir) != dir) {
                        skipped++
                        continue
                    }
                    list(dir)
                } catch (e: SftpException) {
                    if (
                        e.id != ChannelSftp.SSH_FX_PERMISSION_DENIED &&
                            e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE
                    )
                        throw e
                    skipped++
                    continue
                } catch (_: FileProblem) {
                    skipped++
                    continue
                }
            folders++
            for (child in children) {
                if (++visited > 5000 || matches.size >= 200)
                    return SearchResult(matches, folders, skipped, true)
                if (!hidden && child.name.startsWith('.')) continue
                if (runCatching { Paths.absolute(child.path) }.isFailure) {
                    skipped++
                    continue
                }
                if (child.name.contains(query, true)) matches += child
                if (child.directory && !child.link) {
                    if (depth >= 8 || queue.size + folders >= 128) limited = true
                    else queue.addLast(child.path to depth + 1)
                }
            }
        }
        return SearchResult(matches, folders, skipped, limited)
    }

    fun lookup(path: String): Item? =
        try {
            val attrs = s.lstat(Paths.absolute(path))
            entry(path.substringAfterLast('/'), path, attrs)
        } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null else throw e
        }

    private fun regular(path: String): Item {
        val info = lookup(safe(path))
        if (info == null || info.link || !info.regular) throw FileProblem("只能读取或替换普通文件")
        return info
    }

    fun mkdir(path: String) {
        s.mkdir(safe(path))
    }

    fun move(from: String, to: String) {
        safe(from)
        safe(to)
        if (lookup(to) != null) throw FileProblem("目标已存在，请选择其他名称")
        // Prefer hard links for regular files on OpenSSH to avoid clobbering another inode.
        val item = lookup(from) ?: throw FileProblem("文件已不存在")
        if (item.regular && s.getExtension("hardlink@openssh.com") != null) {
            s.hardlink(from, to)
            try {
                s.rm(from)
            } catch (_: SftpException) {
                throw FileProblem("新路径已创建，但原路径未能移除，请刷新")
            }
        } else {
            s.rename(from, to)
        }
    }

    fun chmod(path: String, octal: String) {
        if (!Regex("[0-7]{3}").matches(octal)) throw FileProblem("请输入三位八进制权限，例如 640")
        if (lookup(safe(path))?.link != false) throw FileProblem("不跟随符号链接修改权限")
        s.chmod(octal.toInt(8), path)
    }

    fun download(path: String, dst: OutputStream, transfer: Transfer = Transfer()) {
        val file = regular(path)
        transfer.check()
        transfer.length = file.bytes
        s.get(path, dst, transfer.monitor, ChannelSftp.OVERWRITE, 0L)
        transfer.check()
        dst.flush()
    }

    fun upload(
        path: String,
        src: InputStream,
        size: Long,
        replace: Boolean = false,
        transfer: Transfer = Transfer(),
    ) {
        install(path, src, size, replace, transfer, null)
    }

    private fun install(
        path: String,
        src: InputStream,
        size: Long,
        replace: Boolean,
        transfer: Transfer,
        expected: ByteArray?,
    ) {
        safe(path)
        transfer.check()
        val old = lookup(path)
        if (old != null && !replace) throw FileProblem("文件已存在，请先确认覆盖")
        if (old != null && (old.link || !old.regular)) throw FileProblem("不能覆盖目录、特殊文件或符号链接")
        if (replace && old == null) throw FileProblem("原文件已不存在，请刷新")
        val staging = Paths.child(Paths.parent(path), ".vpsdeck-" + UUID.randomUUID())
        val temp = Paths.child(staging, "data")
        s.mkdir(staging)
        try {
            s.chmod(448, staging)
            transfer.length = size
            s.put(src, temp, transfer.monitor, ChannelSftp.OVERWRITE)
            transfer.check()
            if (size >= 0 && s.lstat(temp).size != size) throw FileProblem("传输长度不匹配，未提交")
            s.chmod(old?.mode ?: 384, temp)
            if (old != null) {
                if (
                    regular(path) != old ||
                        (expected != null && !readBytes(path).contentEquals(expected))
                )
                    throw FileProblem("远程文件已变化，请重新打开")
                transfer.check()
                s.rename(temp, path)
            } else {
                // OpenSSH hardlink fails atomically on EEXIST. Do not silently replace a concurrent
                // creation.
                if (s.getExtension("hardlink@openssh.com") != null) s.hardlink(temp, path)
                else if (s.getExtension("posix-rename@openssh.com") == null) s.rename(temp, path)
                else throw FileProblem("服务器缺少安全的新建文件操作")
            }
        } finally {
            runCatching { s.rm(temp) }
            runCatching { s.rmdir(staging) }
        }
    }

    private fun readBytes(path: String): ByteArray {
        val limit = 512 * 1024
        if (regular(path).bytes > limit) throw FileProblem("仅支持编辑 512 KiB 内的 UTF-8 文本")
        val out = ByteArrayOutputStream()
        s.get(path).use { stream ->
            val buf = ByteArray(8192)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                if (out.size() + n > limit) throw FileProblem("超过文本大小限制")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    fun readText(path: String): String {
        val data = readBytes(path)
        if (data.any { it == 0.toByte() }) throw FileProblem("不支持编辑二进制文件")
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString()
        } catch (_: Exception) {
            throw FileProblem("文本不是有效的 UTF-8")
        }
    }

    fun saveText(path: String, before: String, after: String, backup: Boolean): String? {
        val original = before.toByteArray()
        val data = after.toByteArray()
        if (data.size > 512 * 1024) throw FileProblem("编辑结果超过 512 KiB")
        if (!readBytes(path).contentEquals(original)) throw FileProblem("远程文件已变化，请重新打开")
        val copy = if (backup) path + ".bak." + System.currentTimeMillis() else null
        if (copy != null)
            install(copy, original.inputStream(), original.size.toLong(), false, Transfer(), null)
        install(path, data.inputStream(), data.size.toLong(), true, Transfer(), original)
        return copy
    }

    fun remove(path: String, recursive: Boolean = false) {
        val root = lookup(safe(path)) ?: throw FileProblem("目标不存在")
        if (!root.directory || root.link) {
            s.rm(path)
            return
        }
        if (!recursive) {
            s.rmdir(path)
            return
        }
        val plan = mutableListOf<Item>()
        fun visit(node: Item, depth: Int) {
            safe(node.path)
            if (depth > 16 || plan.size >= 1000) throw FileProblem("操作超过 16 层或 1000 项限制")
            plan += node
            if (node.directory && !node.link) list(node.path).forEach { visit(it, depth + 1) }
        }
        visit(root, 0)
        plan.asReversed().forEach { item ->
            if (s.realpath(Paths.parent(item.path)) != Paths.parent(item.path))
                throw FileProblem("检测到路径包含链接，已停止")
            val now = lookup(item.path) ?: throw FileProblem("目标已变化，已停止")
            if (now.link != item.link || now.directory != item.directory)
                throw FileProblem("目录类型已变化，已停止")
            if (item.directory && !item.link) s.rmdir(item.path) else s.rm(item.path)
        }
    }
}
