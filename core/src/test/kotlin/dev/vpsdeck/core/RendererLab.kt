package dev.vpsdeck.core

import java.io.File
import java.util.Base64

/** Private stdin/stdout pipes between the local test browser and the isolated PTY. */
object RendererLab {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args.single())
        fun field(key: String) = File(dir, key).readText()
        val route =
            Route(
                name = "lab",
                port = field("port").toInt(),
                user = "deck",
                password = field("auth"),
            )
        val server =
            Server(
                name = "lab",
                host = "deck.invalid",
                port = 2222,
                user = "deck",
                routeId = route.id,
                secret = field("pw"),
                fingerprint = field("pin"),
            )
        val gate = ProxyGate { 1L }
        Ssh.connect(gate.begin(), server, route).use { link ->
            link.shell().use { pty ->
                val stream = System.`in`.bufferedReader()
                while (true) {
                    val operation = stream.readLine()?.split(' ') ?: break
                    when (operation.first()) {
                        "size" -> pty.resize(operation[1].toInt(), operation[2].toInt())
                        "input" -> pty.send(Base64.getDecoder().decode(operation[1]))
                        "read" -> Unit
                        else -> error("Unexpected test command")
                    }
                    val data = ByteArray(pty.input.available().coerceAtMost(32768))
                    if (data.isNotEmpty()) java.io.DataInputStream(pty.input).readFully(data)
                    println(Base64.getEncoder().encodeToString(data))
                }
            }
        }
        check(gate.count() == 0)
    }
}
