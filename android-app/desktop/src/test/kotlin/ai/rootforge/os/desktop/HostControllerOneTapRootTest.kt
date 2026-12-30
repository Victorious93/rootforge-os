package ai.rootforge.os.desktop

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.device.BootloaderLock
import ai.rootforge.os.root.OneTapRootBackupStore
import ai.rootforge.os.root.RootManager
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

class HostControllerOneTapRootTest {
    private fun fakeBootImage(tag: String, kernelSize: Int = 0): ByteArray {
        val ramdiskSize = 512
        val page = 4096
        fun pad(n: Int) = if (n <= 0) 0 else ((n + page - 1) / page) * page
        val bytes = ByteArray(page + pad(kernelSize) + pad(ramdiskSize))
        "ANDROID!".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(8, kernelSize) // this desktop test roots a Pixel 8 on init_boot
        bb.putInt(12, ramdiskSize)
        bb.putInt(40, 4)
        tag.toByteArray(Charsets.US_ASCII).copyInto(bytes, 44)
        return bytes
    }

    private class FakeRootCliRunner(
        private val patchedBytes: ByteArray,
    ) : ProcessRunner() {
        var inFastboot = false
        var rooted = false
        val flashedPartitions = mutableListOf<String>()

        override fun run(exe: File, args: List<String>, timeoutMs: Long, stdinBytes: ByteArray?): CmdResult {
            val tool = exe.name
            val cmd = args.dropWhile { it == "-s" || it == "PIXEL8SERIAL" }
            if (tool == "adb") {
                return when {
                    cmd == listOf("devices", "-l") -> if (inFastboot) {
                        CmdResult(0, "List of devices attached\n", "")
                    } else {
                        CmdResult(0, "List of devices attached\nPIXEL8SERIAL device product:shiba model:Pixel_8 device:shiba\n", "")
                    }
                    cmd == listOf("shell", "getprop") -> CmdResult(
                        0,
                        """
                        [ro.product.brand]: [google]
                        [ro.product.model]: [Pixel 8]
                        [ro.product.device]: [shiba]
                        [ro.product.name]: [shiba]
                        [ro.product.cpu.abi]: [arm64-v8a]
                        [ro.build.version.release]: [14]
                        [ro.build.version.sdk]: [34]
                        [ro.board.first_api_level]: [34]
                        [ro.boot.slot_suffix]: [_a]
                        [ro.boot.flash.locked]: [0]
                        [ro.serialno]: [PIXEL8SERIAL]
                        """.trimIndent(),
                        "",
                    )
                    cmd == listOf("shell", "pm", "list", "packages") -> CmdResult(0, "package:me.weishu.kernelsu\n", "")
                    cmd == listOf("shell", "uname", "-r") -> CmdResult(0, "5.15.148-android14-11-g12345\n", "")
                    cmd == listOf("shell", "ls", "/dev/block/by-name") -> CmdResult(0, "boot_a\nboot_b\ninit_boot_a\ninit_boot_b\n", "")
                    cmd == listOf("shell", "dumpsys", "battery") -> CmdResult(0, "  AC powered: true\n  level: 82\n  scale: 100\n", "")
                    cmd == listOf("shell", "su", "-c", "id") -> if (rooted) CmdResult(0, "uid=0(root) gid=0(root)\n", "") else CmdResult(1, "", "su: not found")
                    cmd.firstOrNull() == "push" -> CmdResult(0, "1 file pushed.", "")
                    cmd.firstOrNull() == "shell" && cmd.getOrNull(1) == "monkey" -> CmdResult(0, "Events injected: 1", "")
                    cmd == listOf("shell", "ls", "-t", "/sdcard/Download") -> CmdResult(0, "kernelsu_patched_abc.img\n", "")
                    cmd.firstOrNull() == "pull" -> {
                        File(cmd[2]).writeBytes(patchedBytes)
                        CmdResult(0, "1 file pulled.", "")
                    }
                    cmd == listOf("reboot", "bootloader") -> {
                        inFastboot = true
                        CmdResult(0, "", "")
                    }
                    else -> CmdResult(0, "", "")
                }
            }
            if (tool == "fastboot") {
                return when {
                    cmd == listOf("devices") -> if (inFastboot) CmdResult(0, "PIXEL8SERIAL\tfastboot\n", "") else CmdResult(0, "", "")
                    cmd == listOf("getvar", "all") -> CmdResult(
                        0,
                        "",
                        """
                        (bootloader) product: shiba
                        (bootloader) device: shiba
                        (bootloader) current-slot: a
                        (bootloader) unlocked: yes
                        (bootloader) max-download-size: 0x10000000
                        """.trimIndent(),
                    )
                    cmd.firstOrNull() == "flash" -> {
                        val part = cmd[1]
                        val imgPath = cmd[2]
                        flashedPartitions += part
                        rooted = imgPath.contains("kernelsu_patched")
                        CmdResult(0, "", "Finished.")
                    }
                    cmd == listOf("reboot") -> {
                        inFastboot = false
                        CmdResult(0, "", "Rebooting")
                    }
                    else -> CmdResult(0, "", "")
                }
            }
            return CmdResult(0, "", "")
        }
    }

    @Test
    fun desktopHostControllerRunsFullOneTapRootAndUndoOverFakeCli() = runBlocking {
        val dir = createTempDirectory("rf-desktop-otr").toFile()
        val adb = File(dir, "adb").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val fastboot = File(dir, "fastboot").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val lib = Library(File(dir, "library"))
        val approvals = ApprovalCenter()
        val runner = FakeRootCliRunner(fakeBootImage("patched-init"))
        val controller = HostController(
            HostToolset(adb, fastboot, null),
            runner,
            OutputLog(),
            lib,
            approvals,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        controller.scan()
        controller.connect(controller.targets.value.single()).getOrThrow()

        val (probe, rec, existing) = controller.oneTapRootProbe().getOrThrow()
        assertEquals(null, existing)
        assertEquals(BootloaderLock.UNLOCKED, probe.identity.bootloader)
        assertEquals(RootManager.KERNELSU, rec.recommended)
        assertEquals("init_boot", rec.partition)
        assertEquals(82, probe.batteryPercent)

        val stock = lib.importStream("init_boot.img", fakeBootImage("stock-init").inputStream())
        val backup = controller.oneTapRootBackupAndStage(probe, stock, RootManager.KERNELSU, "init_boot").getOrThrow()
        assertTrue(OneTapRootBackupStore.verifyBackup(lib, backup).ok)

        val (patched, updatedBackup) = controller.oneTapRootPullPatched(probe, RootManager.KERNELSU, backup).getOrThrow()

        // Approve One-Tap Root flash
        val flashJob = launch(Dispatchers.Default) {
            controller.oneTapRootFlash(probe, updatedBackup, patched, "init_boot", RootManager.KERNELSU).getOrThrow()
        }
        while (approvals.pending.value.isEmpty()) Thread.sleep(10)
        val req = approvals.pending.value.single()
        assertEquals("ROOT init_boot", req.phrase)
        assertTrue(approvals.answer(req.id, true, "ROOT init_boot"))
        flashJob.join()

        assertEquals(listOf("init_boot"), runner.flashedPartitions)
        assertTrue(controller.oneTapRootVerify(RootManager.KERNELSU).getOrThrow().rooted)

        // Approve One-Tap Undo
        val undoJob = launch(Dispatchers.Default) {
            controller.oneTapRootUndo(probe, updatedBackup).getOrThrow()
        }
        while (approvals.pending.value.isEmpty()) Thread.sleep(10)
        val undoReq = approvals.pending.value.single()
        assertEquals("UNDO init_boot", undoReq.phrase)
        assertTrue(approvals.answer(undoReq.id, true, "UNDO init_boot"))
        undoJob.join()

        assertEquals(listOf("init_boot", "init_boot"), runner.flashedPartitions)
        assertFalse(controller.oneTapRootVerify(RootManager.KERNELSU).getOrThrow().rooted)
    }
}
