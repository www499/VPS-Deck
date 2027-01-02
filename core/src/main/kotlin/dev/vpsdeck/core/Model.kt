package dev.vpsdeck.core

import java.util.UUID

enum class Mode(val title: String) {
    SOCKS5("SOCKS5"),
    CONNECT("HTTP CONNECT"),
    VPN("系统 VPN"),
}

enum class Auth {
    PASSWORD,
    KEY,
}

enum class Phase(val title: String) {
    CLOSED("未连接"),
    DIAL("正在连接代理"),
    TUNNEL("已连接代理"),
    ONLINE("SSH 已连接"),
    PROXY_ERROR("代理不可用"),
    BLOCKED("连接已阻止"),
    OFFLINE("会话已断开"),
    RETRY("等待重连"),
}

data class Route(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "本地代理",
    val mode: Mode = Mode.SOCKS5,
    val address: String = "127.0.0.1",
    val port: Int = 1080,
    val user: String = "",
    val password: String = "",
) {
    override fun toString() = "Route($mode)"

    fun validate() {
        require(mode != Mode.VPN) { VPN_REASON }
        require(name.isNotBlank()) { "请填写代理名称" }
        require(port in 1..65535) { "代理端口应在 1 到 65535 之间" }
        require(Address.literal(address) != null) { "代理仅接受 IPv4、IPv6 地址或 localhost" }
        Address.proxy(this)
        require(user.isEmpty() == password.isEmpty()) { "代理用户名与密码须同时填写或留空" }
        require(user.toByteArray().size <= 255 && password.toByteArray().size <= 255) {
            "代理凭据不能超过 255 字节"
        }
        require(mode != Mode.CONNECT || ':' !in user) { "HTTP 代理用户名不能包含冒号" }
    }

    companion object {
        const val VPN_REASON = "无法可靠确认第三方 VPN 对本应用的路由覆盖、分流和断线保护，独立 VPN 模式已禁用。可选用 VPN 客户端提供的本地代理端口。"
    }
}

data class Server(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val host: String = "",
    val port: Int = 22,
    val user: String = "",
    val routeId: String = "",
    val auth: Auth = Auth.PASSWORD,
    val secret: String = "",
    val passphrase: String = "",
    val fingerprint: String = "",
    val group: String = "",
    val notes: String = "",
    val directory: String = "",
    val favorite: Boolean = false,
    val auto: Boolean = false,
    val tmux: Boolean = false,
    val reconnect: Boolean = true,
    val panelEnabled: Boolean = false,
    val panelHttps: Boolean = false,
    val panelHost: String = "",
    val panelPort: Int = 2095,
    val panelPath: String = "/app/",
    val panelCertPin: String = "",
) {
    override fun toString() = "Server($id)"

    fun effectivePanelHost() = panelHost.trim().ifEmpty { host.trim() }

    fun normalizedPanelPath() =
        panelPath.trim().ifEmpty { "/app/" }.let { if (it.startsWith('/')) it else "/$it" }

    internal fun panelAuthority(): String {
        val name = Address.target(effectivePanelHost()).authority
        return if (panelPort == (if (panelHttps) 443 else 80)) name else "$name:$panelPort"
    }

    fun panelDisplayUrl() =
        (if (panelHttps) "https://" else "http://") + panelAuthority() + normalizedPanelPath()

    internal fun validatePanel() {
        require(panelEnabled) { "未启用 S-UI 面板" }
        Address.target(effectivePanelHost())
        require(panelPort in 1..65535) { "面板端口应在 1 到 65535 之间" }
        require(
            panelPath.length <= 256 && panelPath.startsWith('/') && !panelPath.startsWith("//") &&
                panelPath.none { it.isISOControl() || it.isWhitespace() || it in "?#\\" }
        ) { "面板路径须以单个 / 开头，不含空白、查询或片段，最多 256 个字符" }
        require(panelCertPin.isEmpty() || Regex("SHA256:[A-Za-z0-9+/]{43}").matches(panelCertPin)) {
            "证书指纹应为 SHA256: 和 43 位 Base64 字符"
        }
    }

    fun validate() {
        require(name.isNotBlank()) { "请填写服务器名称" }
        Address.target(host)
        if (panelEnabled) validatePanel()
        require(port in 1..65535) { "SSH 端口应在 1 到 65535 之间" }
        require(user.isNotBlank() && user.none { it.isISOControl() }) { "请填写有效用户名" }
        require(routeId.isNotBlank()) { "必须选择代理" }
        require(secret.isNotEmpty()) { "请输入密码或导入私钥" }
        if (auth == Auth.KEY) {
            require(
                secret.length <= KEY_LIMIT &&
                    secret.startsWith("-----BEGIN ") &&
                    secret.contains("PRIVATE KEY-----")
            ) {
                "请选择 OpenSSH 或 PEM 私钥文件"
            }
        }
        require(fingerprint.isEmpty() || Regex("SHA256:[A-Za-z0-9+/]{43}").matches(fingerprint)) {
            "指纹格式应为 SHA256: 和 43 位 Base64 字符"
        }
        require(
            directory.none { it.isISOControl() } &&
                (directory.isBlank() || directory.startsWith("/"))
        ) {
            "启动目录必须是无控制字符的绝对路径"
        }
    }

    companion object {
        const val KEY_LIMIT = 128 * 1024
    }
}

data class ConnectionState(
    val phase: Phase = Phase.CLOSED,
    val note: String = "",
    val latency: Long? = null,
)

sealed class ConnectionFailure(message: String) : Exception(message) {
    class Blocked(reason: String) : ConnectionFailure(reason)

    class Proxy(reason: String) : ConnectionFailure(reason)

    class Tls(reason: String) : ConnectionFailure(reason)

    class Device(reason: String) : ConnectionFailure(reason)

    class Trust(val observed: String, val changed: Boolean) :
        ConnectionFailure(if (changed) "主机指纹改变，必须重新核实" else "需要核实主机指纹")

    class Login : ConnectionFailure("SSH 身份验证失败，请检查用户名和凭据")

    class Key : ConnectionFailure("无法读取私钥，请检查格式和口令")

    class Transport : ConnectionFailure("SSH 握手或通道失败，连接已关闭")

    class Network : ConnectionFailure("网络已变化或不可用，已关闭连接")
}

fun shellQuote(value: String): String {
    require('\u0000' !in value)
    return "'" + value.replace("'", "'\"'\"'") + "'"
}
