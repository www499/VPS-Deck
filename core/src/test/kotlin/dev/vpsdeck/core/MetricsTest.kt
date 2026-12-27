package dev.vpsdeck.core

import org.junit.Assert.*
import org.junit.Test

class MetricsTest {
    private fun sample(cpu: String = "10 0 0 90 0", net: String = "100 100") =
        "cpu\t$cpu\nnet\t$net\nup\t10\nMemTotal\t1024\nMemAvailable\t256\nSwapTotal\t0\nSwapFree\t0\n"

    @Test
    fun counters() {
        val a = Metrics.parse(sample(), 1000, null)
        assertNull(a.cpu)
        assertNull(a.up)
        assertEquals(75.0, a.memoryPercent()!!, 0.001)
        val b = Metrics.parse(sample("70 0 0 130 0", "500 1100"), 3000, a)
        assertEquals(60.0, b.cpu!!, 0.001)
        assertEquals(500.0, b.up!!, 0.001)
        assertEquals(200.0, b.down!!, 0.001)
    }

    @Test
    fun counterReset() {
        val a = Metrics.parse(sample(), 2000, null)
        val b = Metrics.parse(sample("2 0 0 4 0", "0 1"), 3000, a)
        assertNull(b.cpu)
        assertNull(b.up)
        assertNull(b.down)
    }

    @Test
    fun pathValidation() {
        assertEquals("/etc/test", Paths.child("/etc", "test"))
        assertEquals("/", Paths.parent("/etc"))
        listOf("..", ".", "file*", "file?", "a/b", "file\\", "a\nb", "/").forEach { name ->
            assertThrows(FileProblem::class.java) { Paths.child("/home", name) }
        }
        listOf("/abc/..", "/a/../b", "a//b", "../a", "/a//b", "/.", "").forEach {
            assertThrows(FileProblem::class.java) { Paths.absolute(it) }
        }
    }
}
