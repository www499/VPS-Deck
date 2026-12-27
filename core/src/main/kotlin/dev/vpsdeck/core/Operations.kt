package dev.vpsdeck.core

import java.io.IOException

enum class Operation(val verb: String, val label: String) {
    START("start", "启动"),
    STOP("stop", "停止"),
    RESTART("restart", "重启"),
}

sealed interface Managed {
    val id: String
    val name: String
    val state: String
}

data class UnitInfo(
    override val id: String,
    override val state: String,
    val detail: String,
    val enabled: String,
    val description: String,
) : Managed {
    override val name
        get() = id.removeSuffix(".service")
}

data class ContainerInfo(
    override val id: String,
    override val name: String,
    val image: String,
    override val state: String,
    val summary: String,
    val cpu: String,
    val memory: String,
) : Managed

class RemoteProblem(reason: String) : IOException(reason)

internal object Management {
    private val unitPattern = Regex("""[A-Za-z0-9:_.@\\-]{1,247}\.service""")
    private val idPattern = Regex("[a-f0-9]{64}")
    const val SERVICES =
        "LC_ALL=C SYSTEMD_COLORS=0 systemctl --no-pager --no-legend --full --plain --all --type=service list-units"
    const val ENABLED =
        "LC_ALL=C SYSTEMD_COLORS=0 systemctl --no-pager --no-legend --full --type=service list-unit-files"
    // Explicit Unix sockets avoid accidentally following a remote Docker context on the server.
    const val LOCAL_DOCKER =
        "sock=/var/run/docker.sock; user_sock=/run/user/\$(id -u)/docker.sock; " +
            "if [ -S \"\$user_sock\" ]; then sock=\$user_sock; fi; " +
            "unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS DOCKER_TLS_VERIFY DOCKER_CERT_PATH; docker -H \"unix://\$sock\" "
    const val PS =
        "ps -a --no-trunc --format '{{.ID}}\\t{{.Names}}\\t{{.Image}}\\t{{.State}}\\t{{.Status}}'"
    const val STATS =
        "stats --no-stream --no-trunc --format '{{.ID}}\\t{{.CPUPerc}}\\t{{.MemUsage}}'"

    fun unit(id: String): String {
        require(unitPattern.matches(id) && !id.startsWith('-') && !id.startsWith('.'))
        return shellQuote(id)
    }

    fun container(id: String): String {
        require(idPattern.matches(id))
        return shellQuote(id)
    }

    fun shell(id: String) = LOCAL_DOCKER + "exec -it " + container(id) + " /bin/sh"

    fun action(target: Managed, op: Operation) =
        when (target) {
            is UnitInfo ->
                "LC_ALL=C systemctl --no-pager --no-ask-password " +
                    op.verb +
                    " -- " +
                    unit(target.id)
            is ContainerInfo -> LOCAL_DOCKER + op.verb + " " + container(target.id)
        }

    fun logs(target: Managed) =
        when (target) {
            is UnitInfo ->
                "LC_ALL=C journalctl --no-pager --quiet --lines=160 --output=short-iso --unit=" +
                    unit(target.id)
            is ContainerInfo ->
                LOCAL_DOCKER + "logs --tail 160 --timestamps " + container(target.id) + " 2>&1"
        }

    fun units(rows: String, files: String): List<UnitInfo> {
        val services = linkedMapOf<String, UnitInfo>()
        val spaces = Regex("\\s+")
        fun ok(id: String) = runCatching { unit(id) }.isSuccess
        for (line in rows.lineSequence()) {
            val parts = line.trim().removePrefix("●").trim().split(spaces, limit = 5)
            if (parts.size < 4 || !ok(parts[0])) continue
            services[parts[0]] =
                UnitInfo(parts[0], parts[2], parts[3], "", parts.getOrNull(4).orEmpty())
        }
        for (line in files.lineSequence()) {
            val parts = line.trim().split(spaces, limit = 3)
            if (parts.size < 2 || !ok(parts[0])) continue
            val id = parts[0]
            val s = services[id] ?: UnitInfo(id, "inactive", "", "", "")
            services[id] = s.copy(enabled = parts[1])
        }
        return services.values.sortedWith(
            compareByDescending<UnitInfo> { it.state == "failed" }
                .thenByDescending { it.state == "active" }
                .thenBy { it.id }
        )
    }

    fun containers(ps: String, stats: String): List<ContainerInfo> {
        val load =
            stats
                .lineSequence()
                .map { it.split('\t') }
                .filter { it.size == 3 }
                .associateBy { it[0] }
        return ps.lineSequence()
            .map { it.split('\t', limit = 5) }
            .filter { it.size == 5 && idPattern.matches(it[0]) }
            .map { fields ->
                val (id, name, image, state, status) = fields
                val value = load[id]
                ContainerInfo(
                    id,
                    name,
                    image,
                    state,
                    status,
                    value?.get(1).orEmpty(),
                    value?.get(2).orEmpty(),
                )
            }
            .distinctBy { it.id }
            .toList()
    }
}

private fun Output.requireSuccess(service: Boolean): String {
    if (code != 0) {
        val msg = errors + " " + text
        throw RemoteProblem(
            when {
                code == 127 -> if (service) "找不到 systemd 命令" else "找不到 Docker CLI"
                msg.contains("permission denied", true) ||
                    msg.contains("authentication", true) ||
                    msg.contains("access denied", true) -> "当前用户权限不足，未尝试提权"
                service -> "systemd 不可用或操作未完成，请检查服务状态与权限"
                else -> "Docker 不可用或操作失败，请检查本机守护进程与套接字权限"
            }
        )
    }
    return text
}

fun Link.services(): List<UnitInfo> {
    val list = execute(Management.SERVICES, limit = 1024 * 1024)
    list.requireSuccess(true)
    val files = execute(Management.ENABLED, limit = 512 * 1024)
    if (list.truncated || files.truncated) throw RemoteProblem("服务列表过大，请使用终端")
    return Management.units(list.text, if (files.code == 0) files.text else "")
}

fun Link.containers(): List<ContainerInfo> {
    val ps = execute(Management.LOCAL_DOCKER + Management.PS)
    ps.requireSuccess(false)
    if (ps.truncated) throw RemoteProblem("容器列表过大，请使用终端")
    val stats =
        if (ps.text.isBlank()) ""
        else
            runCatching {
                    execute(Management.LOCAL_DOCKER + Management.STATS, 15000).requireSuccess(false)
                }
                .getOrDefault("")
    return Management.containers(ps.text, stats)
}

fun Link.control(target: Managed, operation: Operation, confirmed: Boolean) {
    require(confirmed)
    execute(Management.action(target, operation), timeoutMs = 30000)
        .requireSuccess(target is UnitInfo)
}

fun Link.logs(target: Managed): String {
    val result = execute(Management.logs(target), limit = 192 * 1024)
    val data = result.requireSuccess(target is UnitInfo)
    return data.ifBlank { "无可见日志，请检查权限或日志驱动。" } + if (result.truncated) "\n[日志已截断]" else ""
}

fun Link.containerShell(id: String, cols: Int = 80, rows: Int = 24) =
    pty(Management.shell(id), cols, rows)
