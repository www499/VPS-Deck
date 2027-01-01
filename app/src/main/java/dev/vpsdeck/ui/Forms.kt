package dev.vpsdeck.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import dev.vpsdeck.*
import dev.vpsdeck.core.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*

@Composable
private fun Form(
    vm: DeckVm,
    title: String,
    ready: Boolean = true,
    save: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Heading(title, { vm.editor = null }) {
            TextButton(onClick = save, enabled = ready && !vm.busy) { Text("保存") }
        }
        Column(
            Modifier.fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            body()
            Spacer(Modifier.height(10.dp))
            Primary("保存配置", Modifier.fillMaxWidth(), ready && !vm.busy, save)
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
fun RouteForm(vm: DeckVm, original: Route) {
    var r by remember { mutableStateOf(original) }
    var port by remember { mutableStateOf(original.port.toString()) }
    val editing = vm.catalog?.routes?.any { it.id == r.id } == true
    var confirm by remember { mutableStateOf(false) }
    fun persist() {
        val updated =
            r.copy(name = r.name.trim(), address = r.address.trim(), port = port.toIntOrNull() ?: 0)
        try {
            updated.validate()
        } catch (e: IllegalArgumentException) {
            vm.notice(e.message ?: "代理配置无效")
            return
        }
        if (editing && vm.catalog!!.servers.any { it.routeId == original.id } && !confirm) {
            confirm = true
            return
        }
        vm.saveRoute(updated)
    }
    Form(vm, if (editing) "编辑代理" else "配置代理", save = ::persist) {
        Section("连接方式")
        Panel {
            ScrollRow {
                listOf(Mode.SOCKS5, Mode.CONNECT).forEach { type ->
                    Pick(type.title, r.mode == type) { r = r.copy(mode = type) }
                }
            }
            Field("名称", r.name) { r = r.copy(name = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Field("代理 IP", r.address, Modifier.weight(2f)) { r = r.copy(address = it) }
                Field("端口", port, Modifier.weight(1f), number = true) {
                    port = it.filter(Char::isDigit).take(5)
                }
            }
            Hint("复用手机代理时填写 127.0.0.1 或 ::1，并使用客户端实际开放的端口。域名由代理端解析。")
        }
        Section("代理认证 · 可选")
        Panel {
            Field("用户名", r.user) { r = r.copy(user = it) }
            Field("密码", r.password, secret = true) { r = r.copy(password = it) }
            Hint("SOCKS5 与 HTTP CONNECT 的代理认证本身不加密。建议只使用本机或可信隔离网络的代理。", DeckColors.amber)
        }
        ExitNotice()
        HorizontalDivider(color = DeckColors.hair)
        Text("系统 VPN · 已禁用", color = DeckColors.mutedText)
        Hint(Route.VPN_REASON)
    }
    if (confirm)
        Verify("更新代理？", "将断开所有使用此代理的连接。重新连接时使用新配置。", "更新", dismiss = { confirm = false }) {
            persist()
            confirm = false
        }
}

private fun readKey(context: Context, uri: Uri): String {
    require(uri.scheme == "content")
    val out = ByteArrayOutputStream()
    requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
        val buf = ByteArray(8192)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            require(out.size() + n <= Server.KEY_LIMIT)
            out.write(buf, 0, n)
        }
        buf.fill(0)
    }
    val text = out.toString("UTF-8").trim().replace("\r\n", "\n") + "\n"
    require(text.startsWith("-----BEGIN ") && text.contains("PRIVATE KEY-----"))
    return text
}

@Composable
fun ServerForm(vm: DeckVm, original: Server) {
    var s by remember { mutableStateOf(original) }
    var port by remember { mutableStateOf(s.port.toString()) }
    var panelPort by remember { mutableStateOf(s.panelPort.toString()) }
    val routes = vm.catalog!!.routes
    val editing = vm.catalog!!.servers.any { it.id == s.id }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val keyFile =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    try {
                        val key = withContext(Dispatchers.IO) { readKey(context, uri) }
                        s = s.copy(auth = Auth.KEY, secret = key, passphrase = "")
                        vm.notice("私钥已读入，保存后加密存储")
                    } catch (_: Exception) {
                        vm.notice("无法读取。请选用不超过 128 KiB 的 OpenSSH 或 PEM 私钥")
                    }
                }
        }
    fun persist() {
        val updated =
            s.copy(
                name = s.name.trim(),
                host = s.host.trim(),
                user = s.user.trim(),
                port = port.toIntOrNull() ?: 0,
                group = s.group.trim(),
                fingerprint = s.fingerprint.trim().trimEnd('='),
                panelHost = s.panelHost.trim(),
                panelPort = panelPort.toIntOrNull() ?: if (s.panelEnabled) 0 else 2095,
                panelPath = s.normalizedPanelPath(),
                panelCertPin = s.panelCertPin.trim().trimEnd('='),
            )
        if (
            editing &&
                (original.host != updated.host || original.port != updated.port) &&
                original.fingerprint.isNotEmpty() &&
                original.fingerprint == updated.fingerprint
        ) {
            vm.notice("主机或端口已变化，请更新指纹或清空后重新核对")
            return
        }
        if (updated.panelEnabled && updated.panelHttps && original.panelCertPin.isNotEmpty() &&
            original.panelCertPin == updated.panelCertPin &&
            (original.effectivePanelHost() != updated.effectivePanelHost() ||
                original.panelPort != updated.panelPort)
        ) {
            vm.notice("面板主机或端口已变化，请更新证书指纹或清空后重新核对")
            return
        }
        try {
            updated.validate()
        } catch (e: IllegalArgumentException) {
            vm.notice(e.message ?: "配置无效")
            return
        }
        if (editing && !confirm) {
            confirm = true
            return
        }
        vm.saveServer(updated)
    }
    Form(vm, if (editing) "编辑服务器" else "添加服务器", save = ::persist) {
        Section("主机")
        Panel {
            Field("显示名称", s.name, placeholder = "例如 · 东京开发机") { s = s.copy(name = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Field("IP 或域名", s.host, Modifier.weight(2.15f)) { s = s.copy(host = it) }
                Field("SSH 端口", port, Modifier.weight(1f), number = true) {
                    port = it.filter(Char::isDigit).take(5)
                }
            }
            Field("用户名", s.user) { s = s.copy(user = it) }
        }
        Section("必经代理")
        Panel {
            ScrollRow {
                routes.forEach { r ->
                    Pick(r.name + " · " + r.mode.title, r.id == s.routeId) {
                        s = s.copy(routeId = r.id)
                    }
                }
            }
            Hint("代理不可用时禁止连接，不会回退直连。可在设置中管理代理。")
        }
        Section("身份验证")
        Panel {
            ScrollRow {
                Auth.entries.forEach { type ->
                    Pick(if (type == Auth.KEY) "SSH 私钥" else "密码", s.auth == type) {
                        if (type != s.auth) s = s.copy(auth = type, secret = "", passphrase = "")
                    }
                }
            }
            if (s.auth == Auth.PASSWORD) {
                Field("登录密码", s.secret, secret = true) { s = s.copy(secret = it) }
            } else {
                OutlinedButton(onClick = { keyFile.launch(arrayOf("*/*")) }, shape = ControlShape) {
                    Mark(Glyph.File, DeckColors.accent, 18)
                    Spacer(Modifier.width(8.dp))
                    Text(if (s.secret.isBlank()) "选择私钥文件" else "已导入 · 更换私钥")
                }
                Hint("支持 OpenSSH Ed25519、RSA 和常见 PEM。选择私钥本身，不要选择 .pub 文件。")
                Field("私钥口令 · 可选", s.passphrase, secret = true) { s = s.copy(passphrase = it) }
            }
            Field("主机公钥指纹 · 可选", s.fingerprint, placeholder = "SHA256:…") {
                s = s.copy(fingerprint = it)
            }
            Hint("可预填独立核对的指纹。留空时会在首次连接前询问。更换指纹须先通过服务商控制台核实。")
        }
        Section("S-UI 面板")
        Panel {
            Toggle("启用 S-UI 面板", s.panelEnabled, "所有面板流量经所选代理转发，禁止直连") {
                s = s.copy(panelEnabled = it)
            }
            if (s.panelEnabled) {
                ScrollRow {
                    Pick("HTTP", !s.panelHttps) { s = s.copy(panelHttps = false) }
                    Pick("HTTPS", s.panelHttps) { s = s.copy(panelHttps = true) }
                }
                if (!s.panelHttps) Hint("HTTP 不加密登录凭据，建议使用 HTTPS。", DeckColors.amber)
                Field("面板主机 · 可选", s.panelHost, placeholder = s.host.ifBlank { "默认使用服务器主机" }) {
                    s = s.copy(panelHost = it)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field("面板端口", panelPort, Modifier.weight(1f), number = true) {
                        panelPort = it.filter(Char::isDigit).take(5)
                    }
                    Field("面板路径", s.panelPath, Modifier.weight(1.6f), placeholder = "/app/") {
                        s = s.copy(panelPath = it)
                    }
                }
                if (s.panelHttps) {
                    Field("TLS 证书指纹 · 可选", s.panelCertPin, placeholder = "SHA256:…") {
                        s = s.copy(panelCertPin = it)
                    }
                    Hint("留空时校验系统信任链和主机名。使用自签名证书时，请通过独立渠道核对 SHA256 指纹。")
                }
            }
        }
        Section("组织与启动")
        Panel {
            Field("分组", s.group) { s = s.copy(group = it) }
            Field("备注", s.notes, lines = 2) { s = s.copy(notes = it) }
            Field("启动目录", s.directory, placeholder = "默认使用远程用户主目录") { s = s.copy(directory = it) }
            Toggle("收藏", s.favorite) { s = s.copy(favorite = it) }
            Toggle("设为默认并自动连接", s.auto, "解锁后启动，会替换原默认服务器。可在设置中暂停。") { s = s.copy(auto = it) }
            Toggle("中断后自动重连", s.reconnect, "重新校验代理与主机指纹，最多连续重试 6 次。") { s = s.copy(reconnect = it) }
            Toggle("使用 tmux 恢复会话", s.tmux, "需要服务器已安装 tmux。创建或附着到 vpsdeck 会话。") { s = s.copy(tmux = it) }
        }
    }
    if (confirm)
        Verify(
            "保存并断开现有连接？",
            if (original.fingerprint.isNotEmpty() && original.fingerprint != s.fingerprint)
                "你正在修改或清空已信任的指纹。只有在通过独立渠道验证后才能继续。"
            else if (original.panelCertPin.isNotEmpty() && original.panelCertPin != s.panelCertPin)
                "你正在修改或清空已信任的面板证书指纹，请先通过独立渠道核实。"
            else "当前服务器的现有会话会被关闭。",
            "保存",
            true,
            { confirm = false },
        ) {
            persist()
            confirm = false
        }
}
