package dev.vpsdeck.core

import org.junit.Assert.*
import org.junit.Test

class OperationsTest {
    @Test
    fun serviceNamesAndFlags() {
        val values =
            Management.units(
                "  foo.service loaded active running X\n● bar.service loaded failed failed Service error",
                "foo.service enabled enabled\nbar.service disabled enabled\nexample@.service static -",
            )
        assertEquals(3, values.size)
        assertEquals("bar.service", values[0].id)
        assertEquals("enabled", values[1].enabled)
        assertEquals("static", values[2].enabled)
        assertTrue(
            Management.action(values.first(), Operation.RESTART)
                .endsWith("restart -- 'bar.service'")
        )
        assertTrue(Management.action(values.last(), Operation.START).contains("--no-ask-password"))
    }

    @Test
    fun rejectOptionAndShellInjection() {
        listOf(
                "-h.service",
                "a'; b.service",
                "foo.service;bar.service",
                "\$(id).service",
                "abc.timer",
                "a\nb.service",
                "../sshd.service",
            )
            .forEach {
                assertThrows(IllegalArgumentException::class.java) { Management.unit(it) }
            }
        listOf("-a", "a".repeat(60), "0".repeat(64) + ";", "g".repeat(64)).forEach {
            assertThrows(IllegalArgumentException::class.java) { Management.container(it) }
        }
    }

    @Test
    fun containerStats() {
        val id = "e".repeat(64)
        val items =
            Management.containers(
                "$id\tweb\timg:v1\trunning\tUp 2 hours",
                "$id\t0.13%\t19 MiB / 1 GiB",
            )
        assertEquals("web", items.single().name)
        assertEquals("0.13%", items.single().cpu)
        assertTrue(Management.action(items.first(), Operation.STOP).endsWith("stop '$id'"))
        assertFalse(Management.logs(items.first()).contains("sudo"))
    }
}
