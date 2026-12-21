package ai.rootforge.os.processes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessListTest {
    @Test
    fun readsToyboxColumnsAskedFor() {
        val out = """
              PID USER            RSS %CPU NAME
                1 root          10944  0.0 init
              612 system       245120  3.2 system_server
             3011 u0_a123      180400 12.5 com.example.notes
             3044 u0_a123       52000  0.0 com.example.notes:sync
             4001 shell          3100  0.0 sh
             4002 shell          2900  0.0 ps
                2 root              0  0.0 [kthreadd]
        """.trimIndent()
        val ps = ProcessList.parse(out)
        assertEquals(listOf("init", "system_server", "com.example.notes", "com.example.notes:sync"), ps.map { it.name })
        val notes = ps.first { it.pid == 3011 }
        assertEquals(180400L, notes.rssKb)
        assertEquals(12.5, notes.cpuPercent!!, 0.001)
        assertEquals("com.example.notes", notes.packageName)
        assertEquals("com.example.notes", ps.first { it.pid == 3044 }.packageName)
        assertNull(ps.first { it.name == "system_server" }.packageName)
        assertEquals("176 MB", notes.memoryLabel)
        assertEquals(listOf(612, 3011, 3044, 1), ProcessList.busiest(ps).map { it.pid })
    }

    @Test
    fun readsPlainAndOldLayoutsFromTheirHeader() {
        val toybox = """
            USER           PID  PPID     VSZ    RSS WCHAN            ADDR S NAME
            root             1     0 1234567  10944 0                   0 S init
            u0_a77        5000   800 9876543 120000 0                   0 S com.android.chrome
        """.trimIndent()
        val a = ProcessList.parse(toybox)
        assertEquals(2, a.size)
        assertNull(a[1].cpuPercent)
        assertEquals("com.android.chrome", a[1].packageName)
        // Android 7 and older: no ADDR, and a state letter the header does not name.
        val old = """
            USER     PID   PPID  VSZ    RSS   WCHAN    PC         NAME
            root      1     0     9500   1200  SyS_epoll_ 0000000000 S /init
            u0_a12    900   300   1500000 64000 SyS_epoll_ 0000000000 S com.whatsapp
        """.trimIndent()
        val b = ProcessList.parse(old)
        assertEquals(listOf(1, 900), b.map { it.pid })
        assertEquals(64000L, b[1].rssKb)
        assertEquals("com.whatsapp", b[1].packageName)
    }

    @Test
    fun noHeaderOrAnErrorGivesNothing() {
        assertTrue(ProcessList.parse("/system/bin/sh: ps: not found").isEmpty())
        assertTrue(ProcessList.parse("").isEmpty())
    }
}
