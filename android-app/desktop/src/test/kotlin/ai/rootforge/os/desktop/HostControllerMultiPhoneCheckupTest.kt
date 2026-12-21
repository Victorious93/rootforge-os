package ai.rootforge.os.desktop

import ai.rootforge.os.checkup.CheckupMode
import ai.rootforge.os.checkup.RootState
import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.OutputLog
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostControllerMultiPhoneCheckupTest {
    /** Four phones: a stock Pixel (USB), a rooted phone on Wi-Fi, one not allowed yet, and one in fastboot. */
    private class FakeCli : ProcessRunner() {
        val calls = mutableListOf<Pair<String?, String>>()

        override fun run(exe: File, args: List<String>, timeoutMs: Long, stdinBytes: ByteArray?): CmdResult {
            val tool = exe.name
            val serial = if (args.firstOrNull() == "-s") args[1] else null
            val cmd = if (serial != null) args.drop(2) else args
            calls += serial to (tool + " " + cmd.joinToString(" "))
            if (tool == "adb" && cmd == listOf("devices", "-l")) {
                return CmdResult(
                    0,
                    "List of devices attached\n" +
                        "PIXSTOCK001 device product:shiba model:Pixel_8 device:shiba\n" +
                        "192.168.1.20:5555 device product:oriole model:Pixel_6 device:oriole\n" +
                        "NOTALLOWED3 unauthorized\n",
                    "",
                )
            }
            if (tool == "fastboot" && cmd == listOf("devices")) return CmdResult(0, "FASTBOOT004\tfastboot\n", "")
            if (tool == "fastboot" && cmd == listOf("getvar", "all")) {
                return CmdResult(0, "", "(bootloader) product: panther\n(bootloader) unlocked: yes\n")
            }
            if (tool == "adb" && cmd.firstOrNull() == "shell") {
                val shell = cmd.drop(1).joinToString(" ")
                val rooted = serial == "192.168.1.20:5555"
                return when {
                    shell == "getprop" -> CmdResult(0, props(rooted), "")
                    shell == "pm list packages" -> CmdResult(0, if (rooted) "package:com.topjohnwu.magisk\n" else "package:com.android.chrome\n", "")
                    shell.contains("dumpsys battery") -> CmdResult(
                        0,
                        "  USB powered: true\n  status: 2\n  health: 2\n  level: 77\n  scale: 100\n  temperature: 300\n" +
                            "---RF-DF---\n/dev/block/dm-1 100000000 50000000 50000000 50% /data\n---RF-CYCLES---\n",
                        "",
                    )
                    shell.contains("---RF-SELINUX---") -> CmdResult(0, props(rooted) + "---RF-SELINUX---\nEnforcing\n---RF-PKGS---\npackage:com.google.android.gms\n", "")
                    else -> CmdResult(0, "", "")
                }
            }
            return CmdResult(0, "", "")
        }

        private fun props(rooted: Boolean): String {
            val model = if (rooted) "Pixel 6" else "Pixel 8"
            val device = if (rooted) "oriole" else "shiba"
            val locked = if (rooted) "0" else "1"
            val vb = if (rooted) "orange" else "green"
            return "[ro.product.brand]: [google]\n[ro.product.model]: [" + model + "]\n[ro.product.device]: [" + device + "]\n" +
                "[ro.build.version.release]: [16]\n[ro.build.version.security_patch]: [2026-12-01]\n" +
                "[ro.boot.flash.locked]: [" + locked + "]\n[ro.boot.verifiedbootstate]: [" + vb + "]\n[ro.build.tags]: [release-keys]\n"
        }
    }

    private class Rig {
        val dir = createTempDirectory("rf-desktop-checkup").toFile()
        val adb = File(dir, "adb").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val fastboot = File(dir, "fastboot").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val lib = Library(File(dir, "library"))
        val cli = FakeCli()
        val controller = HostController(
            HostToolset(adb, fastboot, null), cli, OutputLog(), lib, ApprovalCenter(),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
    }

    @Test
    fun checksEveryPhoneReadOnlyAndKeepsConnection() = runBlocking {
        val rig = Rig()
        rig.controller.scan()
        rig.controller.connect(rig.controller.targets.value.first { it.serial == "PIXSTOCK001" }).getOrThrow()
        val before = rig.controller.link.value
        val r = rig.controller.multiPhoneCheckup().getOrThrow()
        assertEquals(4, r.phones.size)
        val byMode = r.phones.groupBy { it.mode }
        assertEquals(1, byMode[CheckupMode.ANDROID]?.size)
        assertEquals(1, byMode[CheckupMode.WIRELESS]?.size)
        assertEquals(1, byMode[CheckupMode.UNAUTHORIZED]?.size)
        assertEquals(1, byMode[CheckupMode.FASTBOOT]?.size)
        assertEquals(77, byMode[CheckupMode.ANDROID]!!.single().batteryPercent)
        assertEquals(RootState.ROOTED, byMode[CheckupMode.WIRELESS]!!.single().root)
        assertEquals(RootState.NOT_ROOTED, byMode[CheckupMode.ANDROID]!!.single().root)
        assertEquals(1, r.summary.rooted)
        assertEquals(1, r.summary.fastboot)
        assertEquals(2, r.summary.android)
        // Connected phone is still connected, and nothing was written or restarted.
        assertEquals(before, rig.controller.link.value)
        val writes = listOf("reboot", "flash", "install", "push", "root", "remount", "pm disable", "pm uninstall", "shell su")
        assertFalse(rig.cli.calls.any { (_, c) -> writes.any { w -> c.contains(w) } })
        // Each phone was read with its own serial.
        assertTrue(rig.cli.calls.any { (s, c) -> s == "192.168.1.20:5555" && c.contains("dumpsys battery") })
        assertFalse(rig.cli.calls.any { (s, c) -> s == "NOTALLOWED3" && c.startsWith("adb shell") })
    }

    @Test
    fun exportsMarkdownAndCsvToLibrary() = runBlocking {
        val rig = Rig()
        val r = rig.controller.multiPhoneCheckup().getOrThrow()
        val md = rig.controller.saveCheckupReport(r, csv = false).getOrThrow()
        val csv = rig.controller.saveCheckupReport(r, csv = true).getOrThrow()
        assertTrue(md.name.startsWith("multi-phone-checkup-") && md.name.endsWith(".md"))
        assertTrue(csv.name.endsWith(".csv"))
        val mdText = md.file.readText()
        assertTrue(mdText.startsWith("# RootForge multi-phone check-up"))
        assertTrue(mdText.contains("Phones checked: 4"))
        assertFalse(mdText.contains("PIXSTOCK001"))
        val csvText = csv.file.readText()
        assertTrue(csvText.contains("phone,name,serial"))
        assertFalse(csvText.contains("PIXSTOCK001"))
        assertTrue(rig.lib.list().map { it.name }.containsAll(listOf(md.name, csv.name)))
    }

    @Test
    fun noPhonesGivesEmptyReport() = runBlocking {
        val dir = createTempDirectory("rf-desktop-checkup-empty").toFile()
        val controller = HostController(
            HostToolset(null, null, null), FakeCli(), OutputLog(), Library(File(dir, "library")), ApprovalCenter(),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        val r = controller.multiPhoneCheckup().getOrThrow()
        assertEquals(0, r.summary.total)
    }
}
