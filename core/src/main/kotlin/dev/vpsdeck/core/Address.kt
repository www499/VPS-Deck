package dev.vpsdeck.core

import java.net.IDN
import java.net.InetAddress

/** Target names are never passed to a resolver, including in validation and logging. */
internal object Address {
    data class Target(val ascii: String, val literal: ByteArray?) {
        val authority: String
            get() = if (literal?.size == 16) "[$ascii]" else ascii
    }

    fun target(raw: String): Target {
        val host = raw.removeSurrounding("[", "]")
        require(host == raw || (':' in host && '[' !in host && ']' !in host)) { "方括号仅用于 IPv6" }
        require(host.isNotBlank() && host == host.trim() && host.none { it.isISOControl() }) {
            "主机地址无效"
        }
        literal(host)?.let {
            return Target(if (host.equals("localhost", true)) "127.0.0.1" else host, it)
        }
        require(host.none { it in ":/%[]@" } && !host.all { it.isDigit() || it == '.' }) {
            "请输入有效的主机名或 IP"
        }
        val name = runCatching { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
        require(
            name != null &&
                name.length in 1..253 &&
                name.trimEnd('.').split('.').all { it.length in 1..63 }
        ) {
            "域名无效"
        }
        // IDN maps full-width digits and punctuation to ASCII. They must not become
        // an alternate spelling for an IP that bypasses endpoint equality checks.
        require(
            !name.all { it in '0'..'9' || it == '.' } &&
                !name.trimEnd('.').equals("localhost", true)
        ) {
            "请直接填写标准 IP"
        }
        return Target(name, null)
    }

    fun literal(raw: String): ByteArray? {
        val h = raw.removeSurrounding("[", "]")
        if (raw != h && ':' !in h) return null
        if (h.equals("localhost", true)) return byteArrayOf(127, 0, 0, 1)
        if (':' in h) {
            if (h.length !in 2..39 || h.any { it !in "0123456789abcdefABCDEF:" }) return null
            return runCatching { parse6(h) }.getOrNull()
        }
        val fields = h.split('.')
        if (fields.size != 4) return null
        return ByteArray(4) { i ->
            val field = fields[i]
            if (
                field.length !in 1..3 ||
                    field.any { it !in '0'..'9' } ||
                    (field.length > 1 && field.startsWith('0')) ||
                    field.toInt() > 255
            )
                return null
            field.toInt().toByte()
        }
    }

    private fun parse6(h: String): ByteArray {
        fun parts(s: String) =
            if (s.isEmpty()) emptyList()
            else
                s.split(':').map {
                    require(it.length in 1..4)
                    it.toInt(16)
                }
        val halves = h.split("::")
        require(halves.size <= 2)
        val start = parts(halves[0])
        val end = if (halves.size == 2) parts(halves[1]) else emptyList()
        val omitted = 8 - start.size - end.size
        require(if (halves.size == 1) omitted == 0 else omitted > 0)
        val all = start + List(omitted) { 0 } + end
        return ByteArray(16) { i -> (all[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }
    }

    fun proxy(route: Route): InetAddress {
        val address = InetAddress.getByAddress(requireNotNull(literal(route.address)))
        require(
            !address.isAnyLocalAddress &&
                !address.isMulticastAddress &&
                !(address.address.size == 16 && address.isLinkLocalAddress)
        ) {
            "不允许使用通配、多播或无作用域的链路本地 IPv6 地址"
        }
        return address
    }
}
