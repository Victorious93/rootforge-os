package ai.rootforge.os.desktop

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.rescue.ModuleFix
import ai.rootforge.os.rescue.RescueMode
import ai.rootforge.os.root.OneTapRootBackupStore
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.usb.TargetMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostControllerBootloopRescueTest {
    private fun fakeBootImage(tag: String): ByteArray {
        val kernelSize = 1024
        val ramdiskSize = 512
        val page = 4096
        fun pad(n: Int) = if (n <= 0) 0 else ((n + page - 1) / page) * page
        val bytes = ByteArray(page + pad(kernelSize) + pad(ramdiskSize))
        "ANDROID!".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(8, kernelSize)
        bb.putInt(12, ramdiskSize)
        bb.putInt(40, 4)
        tag.toByteArray(Charsets.US_ASCII).copyInto(bytes, 44)
        return bytes
    }

    /** Fake adb/fastboot for a Pixel 8 stuck while starting. */
    private class FakeCli(val slotCount: String = "2") : ProcessRunner() {
        var inFastboot = false
        var adbState = "device"
        var bootCompleted = "0"
        val calls = mutableListOf<String>()
        var slot = "a"

        override fun run(exe: File, args: List<String>, timeoutMs: Long, stdinBytes: ByteArray?): CmdResult {
            val tool = exe.name
            val cmd = args.dropWhile { it == "-s" || it == "PIXEL8SERIAL" }
            calls += tool + " " + cmd.joinToString(" ")
            if (tool == "adb") {
                return when {
                    cmd == listOf("devices", "-l") ->
                        if (inFastboot) CmdResult(0, "List of devices attached\n", "")
                        else CmdResult(0, "List of devices attached\nPIXEL8SERIAL $adbState product:shiba model:Pixel_8 device:shiba\n", "")
                    cmd == listOf("shell", "getprop") -> CmdResult(
                        0,
                        """
                        [ro.product.brand]: [google]
                        [ro.product.model]: [Pixel 8]
                        [ro.product.device]: [shiba]
                        [ro.product.name]: [shiba]
                        [ro.boot.slot_suffix]: [_$slot]
                        [ro.serialno]: [PIXEL8SERIAL]
                        [sys.boot_completed]: [$bootCompleted]
                        [init.svc.bootanim]: [running]
                        """.trimIndent(),
                        "",
                    )
                    cmd == listOf("shell", "id") -> CmdResult(0, "uid=2000(shell)\n", "")
                    cmd == listOf("shell", "su", "-c", "id") -> CmdResult(0, "uid=0(root)\n", "")
                    cmd.firstOrNull() == "shell" && cmd.getOrNull(1) == "su" -> CmdResult(0, "badmod\n", "")
                    cmd == listOf("reboot", "bootloader") -> { inFastboot = true; CmdResult(0, "", "") }
                    else -> CmdResult(0, "", "")
                }
            }
            if (tool == "fastboot") {
                return when {
                    cmd == listOf("devices") -> if (inFastboot) CmdResult(0, "PIXEL8SERIAL\tfastboot\n", "") else CmdResult(0, "", "")
                    cmd == listOf("getvar", "all") -> CmdResult(
                        0, "",
                        """
                        (bootloader) product: shiba
                        (bootloader) current-slot: $slot
                        (bootloader) slot-count: $slotCount
                        (bootloader) unlocked: yes
                        (bootloader) max-download-size: 0x10000000
                        """.trimIndent(),
                    )
                    cmd.firstOrNull() == "set_active" -> { slot = cmd[1]; CmdResult(0, "", "") }
                    cmd == listOf("reboot") -> { inFastboot = false; CmdResult(0, "", "Rebooting") }
                    else -> CmdResult(0, "", "Finished.")
                }
            }
            return CmdResult(0, "", "")
        }
    }

    private class Rig(slotCount: String = "2") {
        val dir = createTempDirectory("rf-desktop-rescue").toFile()
        val adb = File(dir, "adb").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val fastboot = File(dir, "fastboot").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val lib = Library(File(dir, "library"))
        val approvals = ApprovalCenter()
        val cli = FakeCli(slotCount)
        val controller = HostController(
            HostToolset(adb, fastboot, null), cli, OutputLog(), lib, approvals,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        suspend fun connect() {
            controller.scan()
            controller.connect(controller.targets.value.first()).getOrThrow()
        }

        fun approve(phrase: String, block: suspend () -> Unit) = runBlocking {
            val job = launch(Dispatchers.Default) { block() }
            while (approvals.pending.value.isEmpty() && job.isActive) Thread.sleep(10)
            if (approvals.pending.value.isNotEmpty()) {
                val req = approvals.pending.value.single()
                assertEquals(phrase, req.phrase)
                assertTrue(approvals.answer(req.id, true, phrase))
            }
            job.join()
        }
    }

    @Test
    fun detectsPartialBootDisablesModulesAndRestoresSavedStock() = runBlocking {
        val rig = Rig()
        rig.connect()
        val (d, none) = rig.controller.rescueCheck().getOrThrow()
        assertEquals(RescueMode.ADB_PARTIAL_BOOT, d.mode)
        assertTrue(d.rootShell)
        assertEquals(listOf("badmod"), d.moduleNames)
        assertTrue(none.isEmpty())

        rig.approve("DISABLE MODULES") { rig.controller.rescueFixModules(ModuleFix.DISABLE_ALL).getOrThrow() }
        assertTrue(rig.cli.calls.any { it.contains("/disable") })

        // A One-Tap Root style saved stock boot backup for this phone.
        val stock = rig.lib.importStream("boot.img", fakeBootImage("stock").inputStream())
        val rec = OneTapRootBackupStore.createVerifiedBackup(
            rig.lib, stock,
            ai.rootforge.os.fastboot.TargetIdentity(product = "shiba", codename = "shiba", slot = "a"),
            "boot", RootManager.MAGISK, "PIX***L",
        )
        val (_, backups) = rig.controller.rescueCheck().getOrThrow()
        assertTrue(backups.single { it.fileName == rec.stockBackupFileName }.usable)

        rig.approve("RESCUE boot") { rig.controller.rescueRestore(rec.stockBackupFileName).getOrThrow() }
        assertTrue(rig.cli.calls.contains("adb reboot bootloader"))
        assertTrue(rig.cli.calls.any { it.startsWith("fastboot flash boot ") && it.endsWith(rec.stockBackupFileName) })
    }

    @Test
    fun slotSwitchInFastbootAndRefusalOnNonAb() = runBlocking {
        val rig = Rig()
        rig.cli.inFastboot = true
        rig.connect()
        val (d, _) = rig.controller.rescueCheck().getOrThrow()
        assertEquals(RescueMode.FASTBOOT, d.mode)
        assertTrue(d.abDevice)
        rig.approve("SLOT b") { rig.controller.rescueSwitchSlot().getOrThrow() }
        assertTrue(rig.cli.calls.contains("fastboot set_active b"))

        val single = Rig(slotCount = "1")
        single.cli.inFastboot = true
        single.connect()
        val res = single.controller.rescueSwitchSlot()
        assertTrue(res.isFailure)
        assertFalse(single.cli.calls.any { it.startsWith("fastboot set_active") })
    }

    @Test
    fun recoveryStateIsDetected() = runBlocking {
        val rig = Rig()
        rig.cli.adbState = "recovery"
        rig.connect()
        val (d, _) = rig.controller.rescueCheck().getOrThrow()
        assertEquals(RescueMode.RECOVERY, d.mode)
        assertEquals(TargetMode.ADB, rig.controller.currentMode)
    }
}
