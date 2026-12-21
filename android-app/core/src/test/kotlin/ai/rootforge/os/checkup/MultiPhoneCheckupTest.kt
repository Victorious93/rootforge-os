// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.checkup

import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.device.DeviceIdentityParser
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPhoneCheckupTest {
    private val today = LocalDate.of(2026, 12, 20)

    private fun target(serial: String, mode: TargetMode = TargetMode.ADB, permission: Boolean = true, product: String? = null) =
        AttachedTarget(serial, 0, 0, mode, null, permission, serial, product, null)

    private val health = """
        Current Battery Service state:
          AC powered: false
          USB powered: true
          status: 2
          health: 2
          level: 85
          scale: 100
          temperature: 285
        ---RF-DF---
        Filesystem       1K-blocks     Used Available Use% Mounted on
        /dev/block/dm-50 115712512 57856256  57856256  50% /data
        ---RF-CYCLES---
    """.trimIndent()

    private fun integrity(packages: List<String>, unlocked: Boolean = false): String = buildString {
        val props = mapOf(
            "ro.boot.verifiedbootstate" to if (unlocked) "orange" else "green",
            "ro.boot.flash.locked" to if (unlocked) "0" else "1",
            "ro.build.tags" to "release-keys",
            "ro.build.version.release" to "16",
            "ro.build.version.security_patch" to "2026-12-01",
        )
        props.forEach { (k, v) -> appendLine("[$k]: [$v]") }
        appendLine("---RF-SELINUX---")
        appendLine("Enforcing")
        appendLine("---RF-PKGS---")
        packages.forEach { appendLine("package:$it") }
    }

    private fun pixel(serial: String, rooted: Boolean) = DeviceIdentity(
        mode = TargetMode.ADB, brand = "google", model = "Pixel 8", codename = "shiba", product = "shiba",
        androidVersion = "16", serial = serial, fingerprint = "google/shiba/shiba:16/x:user/release-keys",
        rootManagers = if (rooted) listOf(RootManager.MAGISK) else emptyList(),
    )

    private fun mixed(): List<CheckupProbe> = listOf(
        CheckupProbe(target("PIXEL8SERIAL01"), CheckupMode.ANDROID, pixel("PIXEL8SERIAL01", rooted = false), health, integrity(listOf("com.google.android.gms"))),
        CheckupProbe(target("ROOTEDSERIAL02"), CheckupMode.ANDROID, pixel("ROOTEDSERIAL02", rooted = true).copy(model = "Pixel 7"), health, integrity(listOf("com.topjohnwu.magisk"), unlocked = true)),
        CheckupProbe(target("FASTBOOTSER03", TargetMode.FASTBOOT), CheckupMode.FASTBOOT, DeviceIdentity(TargetMode.FASTBOOT, brand = "google", model = "husky", codename = "husky", serial = "FASTBOOTSER03")),
        CheckupProbe(target("UNAUTHSER04", permission = false), CheckupMode.UNAUTHORIZED, DeviceIdentityParser.stub(target("UNAUTHSER04", permission = false), "unauthorized or offline")),
        CheckupProbe(target("OFFLINESER05", permission = false), CheckupMode.OFFLINE),
    )

    @Test
    fun mixedModesAreReported() {
        val r = MultiPhoneCheckup.build(mixed(), "2026-12-20 21:05", today)
        assertEquals(5, r.phones.size)
        assertEquals(listOf(CheckupMode.ANDROID, CheckupMode.ANDROID, CheckupMode.FASTBOOT, CheckupMode.UNAUTHORIZED, CheckupMode.OFFLINE), r.phones.map { it.mode })
        val p1 = r.phones[0]
        assertEquals(85, p1.batteryPercent)
        assertEquals("Good", p1.batteryHealth)
        assertEquals(RootState.NOT_ROOTED, p1.root)
        assertTrue(p1.storageFree!!.contains("free of"))
        assertTrue(p1.unlock != null)
        assertTrue(p1.integrity != null)
        assertEquals(RootState.ROOTED, r.phones[1].root)
        assertEquals("Rooted (Magisk)", r.phones[1].rootLine)
        assertEquals(RootState.UNKNOWN, r.phones[2].root)
        assertEquals(RootState.UNKNOWN, r.phones[3].root)
        assertTrue(r.phones[3].needsAttention)
        assertTrue(r.phones[4].needsAttention)
        // Serials are masked.
        r.phones.forEach { assertFalse(it.maskedSerial.contains("SERIAL")) }
        assertEquals("••••AL01", r.phones[0].maskedSerial)
    }

    @Test
    fun summaryCounts() {
        val s = MultiPhoneCheckup.build(mixed(), "now", today).summary
        assertEquals(5, s.total)
        assertEquals(2, s.android)
        assertEquals(1, s.fastboot)
        assertEquals(0, s.recovery)
        assertEquals(2, s.notReachable)
        assertEquals(1, s.rooted)
        assertTrue(s.unlockable >= 1)
        assertEquals(2, s.needsAttention)
        assertEquals(2, s.ready)
    }

    @Test
    fun emptyListGivesEmptyReport() {
        val r = MultiPhoneCheckup.build(emptyList(), "2026-12-20 21:05", today)
        assertEquals(0, r.summary.total)
        assertEquals(0, r.summary.needsAttention)
        val md = MultiPhoneCheckup.toMarkdown(r)
        assertTrue(md.contains("Phones checked: 0"))
        assertTrue(md.contains("No phones were found"))
        val csv = MultiPhoneCheckup.toCsv(r)
        assertTrue(csv.contains("Phones checked: 0"))
        assertTrue(csv.lines().any { it.startsWith("phone,name,serial") })
    }

    @Test
    fun oneFailedProbeDoesNotBreakTheBatch() {
        val probes = listOf(
            CheckupProbe(target("GOODSERIAL001"), CheckupMode.ANDROID, pixel("GOODSERIAL001", false), health, integrity(listOf("com.google.android.gms"))),
            // Health read failed outright (empty output), integrity fine.
            CheckupProbe(target("BADHEALTH0002"), CheckupMode.ANDROID, pixel("BADHEALTH0002", false), "", integrity(listOf("com.google.android.gms"))),
            // Integrity could not be read, and the host noted it.
            CheckupProbe(target("BADINTEGR0003"), CheckupMode.ANDROID, pixel("BADINTEGR0003", false), health, "error: device offline", listOf("Play Integrity signs could not be read: device offline")),
            // Nothing read at all.
            CheckupProbe(target("NOTHING000004"), CheckupMode.ANDROID, null, null, null, listOf("The phone did not answer.")),
        )
        val r = MultiPhoneCheckup.build(probes, "now", today)
        assertEquals(4, r.phones.size)
        assertTrue(r.phones[0].problems.isEmpty())
        assertTrue(r.phones[1].problems.any { it.contains("Battery") })
        assertEquals(85, r.phones[2].batteryPercent)
        assertEquals("Not checked", r.phones[2].integrityLine(ai.rootforge.os.integrity.IntegrityLevel.DEVICE))
        assertTrue(r.phones[2].needsAttention)
        assertTrue(r.phones[3].problems.isNotEmpty())
        assertEquals(RootState.UNKNOWN, r.phones[3].root)
        assertEquals(3, r.summary.needsAttention)
        // Exports still work.
        assertTrue(MultiPhoneCheckup.toMarkdown(r).contains("Phone 4"))
        assertTrue(MultiPhoneCheckup.toCsv(r).contains("The phone did not answer."))
    }

    @Test
    fun markdownFormat() {
        val md = MultiPhoneCheckup.toMarkdown(MultiPhoneCheckup.build(mixed(), "2026-12-20 21:05", today), listOf("PIXEL8SERIAL01"))
        assertTrue(md.startsWith("# RootForge multi-phone check-up"))
        assertTrue(md.contains("- Date and time: 2026-12-20 21:05"))
        assertTrue(md.contains("- Phones checked: 5"))
        assertTrue(md.contains("- Rooted: 1"))
        assertTrue(md.contains("## Phone 1: google Pixel 8"))
        assertTrue(md.contains("| Connected as | Android (USB debugging) |"))
        assertTrue(md.contains("| Root | Rooted (Magisk) |"))
        assertTrue(md.contains("(estimate)"))
        assertTrue(md.contains("estimates from signs read on each phone, not a live answer from Google"))
        assertTrue(md.contains("only reads"))
        assertFalse(md.contains("PIXEL8SERIAL01"))
    }

    @Test
    fun csvFormatAndEscaping() {
        val csv = MultiPhoneCheckup.toCsv(MultiPhoneCheckup.build(mixed(), "2026-12-20 21:05", today), listOf("ROOTEDSERIAL02"))
        val lines = csv.split("\r\n")
        assertTrue(lines.any { it == MultiPhoneCheckup.CSV_HEADER.joinToString(",") })
        val rows = lines.dropWhile { !it.startsWith("phone,") }.drop(1).filter { it.isNotBlank() }
        assertEquals(5, rows.size)
        assertTrue(rows[1].contains("Rooted"))
        assertFalse(csv.contains("ROOTEDSERIAL02"))
        assertEquals("plain", MultiPhoneCheckup.csvCell("plain"))
        assertEquals("\"a,b\"", MultiPhoneCheckup.csvCell("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", MultiPhoneCheckup.csvCell("say \"hi\""))
        assertEquals("a b", MultiPhoneCheckup.csvCell("a\nb"))
        assertEquals("", MultiPhoneCheckup.csvCell(null))
    }

    @Test
    fun csvFormulaInjectionIsBlocked() {
        for (bad in listOf("=SUM(A1:A2)", "+1+1", "-2+3", "@cmd", "\tx", "  =1+1")) {
            val cell = MultiPhoneCheckup.csvCell(bad)
            val inner = cell.removePrefix("\"").removeSuffix("\"")
            assertTrue("$bad -> $cell", inner.startsWith("'"))
        }
        // Plain negative numbers are left alone.
        assertEquals("-3.5", MultiPhoneCheckup.csvCell("-3.5"))
        val evil = pixel("EVILSERIAL006", false).copy(model = "=HYPERLINK(\"http://x\")")
        val csv = MultiPhoneCheckup.toCsv(MultiPhoneCheckup.build(listOf(CheckupProbe(target("EVILSERIAL006"), CheckupMode.ANDROID, evil, health, integrity(emptyList()))), "now", today))
        assertFalse(csv.contains(",=HYPERLINK"))
        assertTrue(csv.contains("'=HYPERLINK"))
    }

    @Test
    fun secretsAndSerialsAreRedacted() {
        val id = pixel("SECRETPHONE07", false).copy(model = "Pixel token=abc123")
        val md = MultiPhoneCheckup.toMarkdown(
            MultiPhoneCheckup.build(listOf(CheckupProbe(target("SECRETPHONE07"), CheckupMode.ANDROID, id, health, null)), "now", today),
            listOf("SECRETPHONE07"),
        )
        assertFalse(md.contains("SECRETPHONE07"))
        assertFalse(md.contains("abc123"))
        assertTrue(md.contains("[hidden]"))
    }

    @Test
    fun hostAdbStatesMapToModes() {
        val states = MultiPhoneCheckup.adbStates(
            "List of devices attached\nAAA device product:x\nBBB unauthorized\nCCC offline\nDDD recovery\nEEE sideload\nFFF no permissions; see\n192.168.1.5:5555 device\n",
        )
        assertEquals("unauthorized", states["BBB"])
        assertEquals("no permissions", states["FFF"])
        fun m(s: String, st: String?, mode: TargetMode = TargetMode.ADB) = MultiPhoneCheckup.modeFromHostAdbState(st, target(s, mode))
        assertEquals(CheckupMode.ANDROID, m("AAA", "device"))
        assertEquals(CheckupMode.WIRELESS, m("192.168.1.5:5555", "device"))
        assertEquals(CheckupMode.UNAUTHORIZED, m("BBB", "unauthorized"))
        assertEquals(CheckupMode.OFFLINE, m("CCC", "offline"))
        assertEquals(CheckupMode.RECOVERY, m("DDD", "recovery"))
        assertEquals(CheckupMode.SIDELOAD, m("EEE", "sideload"))
        assertEquals(CheckupMode.NO_PERMISSION, m("FFF", "no permissions"))
        assertEquals(CheckupMode.FASTBOOT, m("GGG", null, TargetMode.FASTBOOT))
        assertEquals(CheckupMode.EDL, m("HHH", null, TargetMode.EDL))
    }

    @Test
    fun androidModesFromBanner() {
        val t = target("/dev/bus/usb/001/002")
        assertEquals(CheckupMode.ANDROID, MultiPhoneCheckup.modeFromAndroid(t, "device::ro.product.name=x", wifi = false))
        assertEquals(CheckupMode.RECOVERY, MultiPhoneCheckup.modeFromAndroid(t, "recovery::", wifi = false))
        assertEquals(CheckupMode.SIDELOAD, MultiPhoneCheckup.modeFromAndroid(t, "sideload::", wifi = false))
        assertEquals(CheckupMode.WIRELESS, MultiPhoneCheckup.modeFromAndroid(t, "device::", wifi = true))
        assertEquals(CheckupMode.UNAUTHORIZED, MultiPhoneCheckup.modeFromAndroid(t, null, false, "Timed out waiting for you to allow USB debugging on the target."))
        assertEquals(CheckupMode.OFFLINE, MultiPhoneCheckup.modeFromAndroid(t, null, false, "USB read failed"))
        assertEquals(CheckupMode.NO_PERMISSION, MultiPhoneCheckup.modeFromAndroid(t.copy(hasPermission = false), null, wifi = false))
        assertEquals(CheckupMode.FASTBOOT, MultiPhoneCheckup.modeFromAndroid(t.copy(mode = TargetMode.FASTBOOT), null, false))
    }

    @Test
    fun fileNamesAreSafe() {
        assertEquals("multi-phone-checkup-20261220210500.md", MultiPhoneCheckup.fileName("2026-12-20 21:05:00", "md"))
        assertEquals("multi-phone-checkup-report.csv", MultiPhoneCheckup.fileName("../", "csv"))
    }
}
