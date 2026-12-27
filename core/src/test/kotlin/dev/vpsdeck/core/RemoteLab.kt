package dev.vpsdeck.core

import java.io.ByteArrayOutputStream
import java.security.SecureRandom

internal fun remoteChecks(link: Link) {
    val before = link.metrics()
    Thread.sleep(300)
    val after = link.metrics(before)
    check(after.cpu != null && after.cpu in 0.0..100.0)
    check(after.model.isNotBlank() && after.ram > 0 && after.disk > 0 && after.uptime > 0)
    check(after.load.isNotBlank() && after.account == "deck" && after.tcp != null)
    check(after.down != null && after.up != null && after.system.isNotBlank())
    check(runCatching { link.services() }.exceptionOrNull() is RemoteProblem)
    check(runCatching { link.containers() }.exceptionOrNull() is RemoteProblem)
    check(
        runCatching {
                link.control(UnitInfo("demo.service", "active", "", "", ""), Operation.START, false)
            }
            .exceptionOrNull() is IllegalArgumentException
    )
    println("PASS systemd and Docker unavailable, unconfirmed operations rejected over SSH")
    println("PASS agentless Linux /proc, disk, network deltas, users, system metrics")
    link.files {
        val dir = Paths.child(home, "lab sub")
        mkdir(dir)
        val name = Paths.child(dir, "配置.txt")
        val sample = "Hello 中文\n"
        upload(name, sample.byteInputStream(), sample.toByteArray().size.toLong())
        check(list(dir).single().name == "配置.txt")
        check(readText(name) == sample)
        check(runCatching { search(home, "配置") }.isFailure)
        check(search(home, "配置", confirmed = true).matches.single().path == name)
        check(runCatching { search(home, "配置", confirmed = true) { true } }.isFailure)
        println("PASS bounded SFTP recursive search, confirmation and cancellation")
        check(runCatching { upload(name, sample.byteInputStream(), 5) }.isFailure)
        chmod(name, "640")
        check(lookup(name)!!.mode == 416)
        val backup = saveText(name, sample, "updated", true)!!
        check(readText(backup) == sample && readText(name) == "updated")
        check(runCatching { saveText(name, sample, "lost", false) }.isFailure)
        val moved = Paths.child(dir, "moved")
        move(name, moved)
        check(lookup(name) == null && readText(moved) == "updated")
        println(
            "PASS SFTP listing, create, no-clobber, chmod, UTF-8 editing, backup, stale-write rejection, move"
        )
        val payload = ByteArray(1024 * 1024).also { SecureRandom().nextBytes(it) }
        var max = 0L
        val transfer = Transfer { done, _ -> max = maxOf(max, done) }
        val binary = Paths.child(dir, "random.bin")
        upload(binary, payload.inputStream(), payload.size.toLong(), transfer = transfer)
        check(max == payload.size.toLong())
        val output = ByteArrayOutputStream()
        download(binary, output)
        check(output.toByteArray().contentEquals(payload))
        lateinit var cancel: Transfer
        cancel = Transfer { n, _ -> if (n > 16384) cancel.cancel() }
        check(
            runCatching {
                    upload(moved, payload.inputStream(), payload.size.toLong(), true, cancel)
                }
                .isFailure
        )
        check(readText(moved) == "updated")
        check(list(dir).none { it.name.startsWith(".vpsdeck-") })
        remove(binary)
        check(runCatching { remove(dir) }.isFailure)
        remove(dir, true)
        check(lookup(dir) == null)
        println(
            "PASS SFTP 1 MiB binary roundtrip, progress, cancellation, original preserved and disposable tree removed"
        )
    }
}

internal fun interactiveChecks(link: Link) {
    fun tool(command: String, needle: String, keys: String) {
        link.shell().use { pty ->
            pty.send((command + "; printf 'result=%s\\n' \"\$?\"\r").toByteArray())
            pty.expect(needle)
            Thread.sleep(220)
            pty.send(keys.toByteArray())
            pty.expect("result=0")
            println("PASS interactive PTY " + command.substringBefore(" "))
        }
    }
    tool("vim -Nu NONE -n /etc/os-release", "PRETTY_NAME", "\u001b:q!\r")
    tool("nano -I /etc/os-release", "GNU nano", "\u0018")
    tool("less /etc/os-release", "PRETTY_NAME", "q")
    tool("top -d 1", "Tasks:", "q")
    tool("htop", "F1", "q")
    link.shell().use { pty ->
        pty.send("tail -f /etc/os-release\r".toByteArray())
        pty.expect("VERSION_ID=")
        pty.send("\u0003".toByteArray())
        Thread.sleep(200)
        pty.send("printf 'interrupt=%s\\n' ok\r".toByteArray())
        pty.expect("interrupt=ok")
        println("PASS streaming tail and Ctrl+C")
    }
}
