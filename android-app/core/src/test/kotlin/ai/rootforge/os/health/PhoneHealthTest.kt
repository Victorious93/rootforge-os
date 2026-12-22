// Victorious Framework
package ai.rootforge.os.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneHealthTest {
    private val sample = """
        Current Battery Service state:
          AC powered: false
          USB powered: true
          Wireless powered: false
          Max charging current: 500000
          status: 2
          health: 2
          present: true
          level: 85
          scale: 100
          voltage: 4123
          temperature: 285
          technology: Li-ion
        ---RF-DF---
        Filesystem       1K-blocks     Used Available Use% Mounted on
        /dev/block/dm-50 115712512 57856256  57856256  50% /data
        /dev/fuse        115712512 57856256  57856256  50% /storage/emulated
        ---RF-CYCLES---
        312
    """.trimIndent()

    @Test
    fun dumpsysDfAndCyclesAreParsed() {
        val r = PhoneHealth.parse(sample)
        val b = r.battery
        assertEquals(85, b.levelPercent)
        assertEquals("Charging", b.status)
        assertEquals("Good", b.health)
        assertEquals(28.5, b.temperatureC!!, 0.001)
        assertEquals(4123, b.voltageMv)
        assertEquals("USB", b.power)
        assertEquals("Li-ion", b.technology)
        assertEquals(312, b.cycleCount)
        assertEquals(listOf("/data", "/storage/emulated"), r.storage.map { it.mount })
        assertEquals(50, r.storage[0].usedPercent)
        assertEquals(115712512L * 1024, r.storage[0].totalBytes)
        assertTrue(r.rows().any { it.first == "Battery temperature" && it.second == "28.5 °C" })
        assertTrue(r.warnings().isEmpty())
    }

    @Test
    fun missingPartsAreLeftOut() {
        val r = PhoneHealth.parse("level: 40\nscale: 100\nAC powered: false\nUSB powered: false\n---RF-DF---\n---RF-CYCLES---\n")
        assertEquals(40, r.battery.levelPercent)
        assertEquals("Battery", r.battery.power)
        assertNull(r.battery.cycleCount)
        assertNull(r.battery.temperatureC)
        assertTrue(r.storage.isEmpty())
    }

    @Test
    fun warningsForHotLowOrFull() {
        val hot = PhoneHealth.parse("level: 20\nscale: 100\nstatus: 3\nhealth: 3\ntemperature: 471\n---RF-DF---\nFS 100 95 5 95% /data\n---RF-CYCLES---\n")
        val w = hot.warnings()
        assertEquals(4, w.size)
        assertTrue(w.any { it.contains("Overheating") })
        assertTrue(w.any { it.contains("47.1") })
        assertTrue(w.any { it.contains("20%") })
        assertTrue(w.any { it.contains("95% full") })
    }
}
