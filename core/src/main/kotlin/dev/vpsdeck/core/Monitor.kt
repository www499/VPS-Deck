package dev.vpsdeck.core

/** All counters come from the same SSH channel. No agent, sudo or remote script files. */
internal val probe =
    """
    export LC_ALL=C
    printf 'version\t'
    awk -F= '/^PRETTY_NAME=/{sub(/^PRETTY_NAME=/,"");gsub(/"/,"");print;exit}' /etc/os-release 2>/dev/null
    printf '\nkernel\t'; uname -r
    printf 'arch\t'; uname -m
    printf 'model\t'; awk -F': ' '/^model name|^Hardware|^Processor/{print $2;exit}' /proc/cpuinfo
    printf '\n'
    awk '/^cpu /{print "cpu\t"$2" "$3" "$4" "$5" "$6" "$7" "$8" "$9;exit}' /proc/stat
    awk '/^(MemTotal|MemAvailable|SwapTotal|SwapFree):/{gsub(":","",$1);print $1"\t"$2}' /proc/meminfo
    awk '{print "load\t"$1" "$2" "$3}' /proc/loadavg
    awk '{print "up\t"$1}' /proc/uptime
    awk -F'[: ]+' 'NR>2 {sub(/^ +/,"");if ($1!="lo"){rx+=$2;tx+=$10}}END{printf "net\t%.0f %.0f\n",rx,tx}' /proc/net/dev
    df -Pk / 2>/dev/null | awk 'NR==2{print "disk\t"$2" "$3" "$4}'
    awk '$1 ~ /^[0-9]+:$/ {n++} END{print "tcp\t"n+0}' /proc/net/tcp /proc/net/tcp6 2>/dev/null
    printf 'account\t'; id -un
    printf 'users\t'; who 2>/dev/null | awk '!seen[$1]++{printf "%s ",$1}'
    printf '\n'
    """
        .trimIndent()

data class Metrics(
    val at: Long,
    val model: String,
    val system: String,
    val kernel: String,
    val busy: Long,
    val total: Long,
    val cpu: Double?,
    val ram: Long,
    val usedRam: Long,
    val swap: Long,
    val usedSwap: Long,
    val disk: Long,
    val usedDisk: Long,
    val availableDisk: Long,
    val uptime: Long,
    val received: Long,
    val sent: Long,
    val down: Double?,
    val up: Double?,
    val load: String,
    val tcp: Int?,
    val account: String,
    val users: String,
) {
    fun memoryPercent() = percent(usedRam, ram)

    companion object {
        fun percent(used: Long, total: Long): Double? =
            if (total <= 0 || used < 0) null else (100.0 * used / total).coerceIn(0.0, 100.0)

        fun parse(text: String, at: Long, previous: Metrics?): Metrics {
            val map =
                text
                    .lineSequence()
                    .filter { '\t' in it }
                    .associate {
                        it.substringBefore('\t') to it.substringAfter('\t').trim()
                    }
            fun string(k: String) = map[k].orEmpty()
            fun num(k: String) = string(k).toLongOrNull() ?: -1L
            fun fields(k: String) = string(k).split(' ').mapNotNull { it.toLongOrNull() }
            val times = fields("cpu")
            require(times.size >= 5 && num("MemTotal") > 0)
            val total = times.sum()
            val busy = total - times[3] - times[4]
            val net = fields("net")
            val received = net.getOrNull(0) ?: -1
            val sent = net.getOrNull(1) ?: -1
            val disk = fields("disk")
            val uptime = string("up").toDoubleOrNull()?.toLong() ?: -1
            val old = previous?.takeIf { it.at < at && it.uptime <= uptime }
            fun rate(value: Long, before: Long?): Double? =
                if (old == null || before == null || before < 0 || value < before) null
                else (value - before) * 1000.0 / (at - old.at)
            fun used(full: String, free: String) =
                if (num(full) >= 0 && num(free) >= 0) num(full) - num(free) else -1
            return Metrics(
                at,
                string("model").ifEmpty { string("arch") },
                string("version"),
                string("kernel"),
                busy,
                total,
                old?.let { percent(busy - it.busy, total - it.total) },
                num("MemTotal"),
                used("MemTotal", "MemAvailable"),
                num("SwapTotal"),
                used("SwapTotal", "SwapFree"),
                disk.getOrNull(0) ?: -1,
                disk.getOrNull(1) ?: -1,
                disk.getOrNull(2) ?: -1,
                uptime,
                received,
                sent,
                rate(received, old?.received),
                rate(sent, old?.sent),
                string("load"),
                string("tcp").toIntOrNull(),
                string("account"),
                string("users"),
            )
        }
    }
}

fun Link.metrics(previous: Metrics? = null): Metrics {
    val sample = execute(probe, timeoutMs = 9000, limit = 32768)
    require(sample.code == 0 && !sample.truncated)
    return Metrics.parse(sample.text, System.nanoTime() / 1_000_000, previous)
}
