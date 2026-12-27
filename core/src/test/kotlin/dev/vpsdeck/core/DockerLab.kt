package dev.vpsdeck.core

import java.util.concurrent.TimeUnit

/**
 * Exercise the production Docker command strings on a single random disposable container. This is a
 * CLI test. It deliberately does not expose a host Docker socket to the SSH lab.
 */
object DockerLab {
    @JvmStatic
    fun main(args: Array<String>) {
        val (id, name) = args
        val target = Management.container(id)
        require(name.matches(Regex("vpsdeck-qa-[0-9a-f]{20}")))
        fun run(command: String, input: String = ""): String {
            val proc = ProcessBuilder("bash", "-c", command).redirectErrorStream(true).start()
            proc.outputStream.use { it.write(input.toByteArray()) }
            try {
                check(proc.waitFor(30, TimeUnit.SECONDS))
                check(proc.exitValue() == 0) { "Docker operation failed in disposable lab" }
                return proc.inputStream.bufferedReader().use { it.readText() }
            } finally {
                if (proc.isAlive) proc.destroyForcibly()
            }
        }
        val cli = Management.LOCAL_DOCKER
        check(
            run(cli + "inspect --format '{{.Name}} {{.HostConfig.NetworkMode}}' " + target)
                .trim() == "/$name none"
        )
        fun current(stats: Boolean = false): ContainerInfo {
            val ps = run(cli + Management.PS + " --filter id=" + target)
            val sample = if (stats) run(cli + Management.STATS + " " + target) else ""
            return Management.containers(ps, sample).single().also {
                check(it.id == id && it.name == name)
            }
        }
        val row = current(true)
        check(row.state == "running")
        check(row.cpu.endsWith('%') && row.memory.isNotEmpty()) { "Docker stats format mismatch" }
        check(run(Management.logs(row)).contains("deck-lab-start"))
        println("PASS Docker list, full ID, actual CPU/memory stats and logs")
        for (action in listOf(Operation.STOP, Operation.START, Operation.RESTART)) {
            run(Management.action(row, action))
            check(current().state == if (action == Operation.STOP) "exited" else "running")
            println("PASS Docker " + action.verb + " on isolated QA container")
        }
        val tty =
            run(
                "script -qec " + shellQuote(Management.shell(row.id)) + " /dev/null",
                "printf 'interactive-%s\\n' shell\nexit\n",
            )
        check("interactive-shell" in tty)
        println("PASS Docker interactive /bin/sh in local pseudo-terminal")
    }
}
