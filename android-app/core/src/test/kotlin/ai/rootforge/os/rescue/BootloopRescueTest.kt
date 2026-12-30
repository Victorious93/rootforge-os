// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.rescue

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.FileDigest
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.fastboot.FlashManifest
import ai.rootforge.os.fastboot.ImageClaim
import ai.rootforge.os.fastboot.TargetIdentity
import ai.rootforge.os.root.OneTapRootBackupStore
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.usb.TargetMode
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BootloopRescueTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun fakeBootImage(tag: String = "stock", kernelSize: Int = 1024): ByteArray {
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

    private val shiba = TargetIdentity(product = "shiba", codename = "shiba", slot = "a")

    private fun identity(slot: String? = "a", codename: String = "shiba") = DeviceIdentity(
        mode = TargetMode.ADB, brand = "Google", model = "Pixel 8", codename = codename, product = codename,
        androidVersion = "14", sdk = "34", slot = slot, serial = "SERIAL1",
    )

    private fun savedBackup(lib: Library, partition: String = "boot", codename: String = "shiba"): String {
        val kernel = if (partition == "init_boot") 0 else 1024
        val src = lib.importStream("picked-$partition.img", fakeBootImage(kernelSize = kernel).inputStream())
        return OneTapRootBackupStore.createVerifiedBackup(
            library = lib, sourceImage = src, identity = identity(codename = codename).toTargetIdentity(),
            partition = partition, manager = RootManager.MAGISK, serialMasked = "SER***1",
        ).stockBackupFileName
    }

    /** Fake phone: records every command and changes mode like a real phone would. */
    private class FakePhone(
        var facts: RescueProbeFacts,
        var vars: Map<String, String> = emptyMap(),
        private val fastbootAfterReboot: Boolean = true,
    ) : BootloopRescueBridge {
        val commands = mutableListOf<String>()
        var shellOk = true
        override suspend fun probe() = facts
        override suspend fun adbShell(command: String): RescueShellResult {
            commands += "adb shell $command"
            return RescueShellResult(if (shellOk) "ok" else "su: inaccessible", shellOk)
        }
        override suspend fun adbRebootBootloader() {
            commands += "adb reboot bootloader"
            if (fastbootAfterReboot) facts = facts.copy(connectedMode = TargetMode.FASTBOOT, fastbootVars = vars)
        }
        override suspend fun waitForFastboot(timeoutMs: Long) = facts.connectedMode == TargetMode.FASTBOOT
        override suspend fun fastbootGetvarAll() = vars
        override suspend fun fastbootFlash(partition: String, image: LibraryFile) { commands += "fastboot flash $partition ${image.name}" }
        override suspend fun fastbootSetActive(slot: String) { commands += "fastboot set_active $slot" }
        override suspend fun fastbootReboot() { commands += "fastboot reboot" }
    }

    private suspend fun TestScope.answer(approvals: ApprovalCenter, typed: String, approve: Boolean = true): String? {
        testScheduler.runCurrent()
        val req = approvals.pending.value.single()
        approvals.answer(req.id, approve, typed)
        return req.phrase
    }

    // ----- mode detection ------------------------------------------------------------------------------

    @Test
    fun detectsEveryMode() {
        assertEquals(RescueMode.NOT_DETECTED, RescueModeDetector.detect(RescueProbeFacts()).mode)
        assertEquals(RescueMode.FASTBOOT, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.FASTBOOT)).mode)
        assertEquals(RescueMode.EDL, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.EDL)).mode)
        assertEquals(RescueMode.ADB_RUNNING, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, bootCompleted = "1")).mode)
        assertEquals(RescueMode.ADB_PARTIAL_BOOT, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, bootCompleted = "0")).mode)
        assertEquals(RescueMode.ADB_PARTIAL_BOOT, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, bootAnimStopped = false)).mode)
        assertEquals(RescueMode.ADB_PARTIAL_BOOT, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB)).mode)
        assertEquals(RescueMode.RECOVERY, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, adbBanner = "recovery::ro.product.name=shiba")).mode)
        assertEquals(RescueMode.RECOVERY, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, adbState = "recovery")).mode)
        assertEquals(RescueMode.RECOVERY, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, adbBanner = "sideload::")).mode)
        assertEquals(RescueMode.ADB_NOT_ALLOWED, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, adbState = "unauthorized")).mode)
        assertEquals(RescueMode.ADB_NOT_ALLOWED, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.UNKNOWN)).mode)
        assertEquals(RescueMode.ADB_RUNNING, RescueModeDetector.detect(RescueProbeFacts(connectedMode = TargetMode.ADB, adbBanner = "device::x", bootCompleted = "1")).mode)
    }

    @Test
    fun detectsAbSlotsOnlyInFastboot() {
        val ab = RescueModeDetector.detect(RescueProbeFacts(TargetMode.FASTBOOT, fastbootVars = mapOf("current-slot" to "a", "slot-count" to "2", "unlocked" to "yes")))
        assertTrue(ab.abDevice)
        assertEquals("a", ab.currentSlot)
        assertEquals(true, ab.bootloaderUnlocked)
        val single = RescueModeDetector.detect(RescueProbeFacts(TargetMode.FASTBOOT, fastbootVars = mapOf("current-slot" to "a", "slot-count" to "1")))
        assertFalse(single.abDevice)
        val noSlot = RescueModeDetector.detect(RescueProbeFacts(TargetMode.FASTBOOT, fastbootVars = emptyMap()))
        assertFalse(noSlot.abDevice)
        assertNull(noSlot.currentSlot)
    }

    @Test
    fun moduleListParsingIgnoresErrors() {
        assertEquals(listOf("shamiko", "zygisk_lsposed"), RescueModeDetector.parseModuleList("shamiko\nzygisk_lsposed\nls: /data/adb/modules: Permission denied\n"))
    }

    // ----- plan ----------------------------------------------------------------------------------------

    @Test
    fun planIsOrderedLowestRiskFirstAndHasSafeModeSteps() {
        val d = RescueModeDetector.detect(RescueProbeFacts())
        val plan = BootloopRescuePlanner.plan(d, emptyList())
        assertEquals(listOf(1, 2, 3, 4), plan.map { it.order })
        assertEquals(BootloopRescuePlanner.SAFE_MODE_TITLE, plan[0].title)
        assertTrue(plan[0].steps.any { it.detail.contains("Safe Mode") })
        assertTrue(plan[0].steps.any { it.detail.contains("Volume Down") })
        assertFalse(plan[1].availableNow)
        assertEquals("Connect the phone first.", plan[1].whyNot)
        assertFalse(plan[2].availableNow)
        assertTrue(plan[3].steps.isNotEmpty())
    }

    @Test
    fun slotPlanSwitchesToTheOtherSlotAndRefusesNonAb() {
        val a = RescueModeDetector.detect(RescueProbeFacts(TargetMode.FASTBOOT, fastbootVars = mapOf("current-slot" to "a", "slot-count" to "2")))
        val pa = SlotSwitchPlanner.plan(a)
        assertTrue(pa.allowed)
        assertEquals("b", pa.targetSlot)
        assertEquals("SLOT b", pa.phrase)
        val b = RescueModeDetector.detect(RescueProbeFacts(TargetMode.FASTBOOT, fastbootVars = mapOf("current-slot" to "b")))
        assertEquals("SLOT a", SlotSwitchPlanner.plan(b).phrase)
        val single = RescueModeDetector.detect(RescueProbeFacts(TargetMode.FASTBOOT, fastbootVars = mapOf("current-slot" to "a", "slot-count" to "1")))
        assertFalse(SlotSwitchPlanner.plan(single).allowed)
        val unknown = RescueModeDetector.detect(RescueProbeFacts(TargetMode.FASTBOOT))
        assertFalse(SlotSwitchPlanner.plan(unknown).allowed)
        val adb = RescueModeDetector.detect(RescueProbeFacts(TargetMode.ADB, bootCompleted = "1", identity = shiba))
        assertFalse(SlotSwitchPlanner.plan(adb).allowed)
    }

    // ----- backups -------------------------------------------------------------------------------------

    @Test
    fun listsOneTapRootBackupsAndChecksSha256AndPhone() {
        val lib = Library(tmp.newFolder("lib"))
        val name = savedBackup(lib)
        val ok = BootloopRescueBackups.list(lib, shiba).single()
        assertEquals(name, ok.fileName)
        assertTrue(ok.usable)
        assertTrue(ok.matchesPhone)
        assertEquals("boot", ok.partition)

        val other = BootloopRescueBackups.list(lib, TargetIdentity(product = "husky", codename = "husky")).single()
        assertFalse(other.usable)
        assertTrue(other.message.contains("not this phone"))

        val f = lib.get(name)!!.file
        val bytes = f.readBytes(); bytes[200] = (bytes[200].toInt() xor 0x55).toByte(); f.writeBytes(bytes)
        val damaged = BootloopRescueBackups.list(lib, shiba).single()
        assertFalse(damaged.usable)
        assertTrue(damaged.message.contains("SHA-256"))
    }

    @Test
    fun missingSafetyFileMakesBackupUnusableAndPlainImagesAreIgnored() {
        val lib = Library(tmp.newFolder("lib2"))
        val name = savedBackup(lib, partition = "init_boot")
        lib.fileFor("random.img").writeBytes(fakeBootImage())
        lib.refresh()
        assertEquals(1, BootloopRescueBackups.list(lib, shiba).size)
        lib.get("$name.manifest.json")!!.file.delete()
        lib.refresh()
        val b = BootloopRescueBackups.list(lib, shiba).single()
        assertFalse(b.usable)
        assertEquals("init_boot", b.partition)
    }

    @Test
    fun handPickedImageNeedsMatchingManifestSha() {
        val lib = Library(tmp.newFolder("lib3"))
        val img = lib.importStream("stock-boot-copy.img", fakeBootImage().inputStream())
        val sha = FileDigest.sha256Hex(img.file)
        lib.fileFor("stock-boot-copy.img.manifest.json").writeText(FlashManifest.encode(ImageClaim(product = "shiba", codename = "shiba", sha256 = sha)))
        lib.refresh()
        val good = BootloopRescueBackups.list(lib, shiba).single()
        assertTrue(good.usable)
        assertFalse(good.fromOneTapRoot)
        assertEquals("boot", good.partition)
        lib.fileFor("stock-boot-copy.img.manifest.json").writeText(FlashManifest.encode(ImageClaim(product = "shiba", codename = "shiba", sha256 = "00")))
        assertFalse(BootloopRescueBackups.list(lib, shiba).single().usable)
        assertEquals("init_boot", BootloopRescueBackups.partitionFromName("stock-shiba-init_boot_a-1.img"))
        assertNull(BootloopRescueBackups.partitionFromName("vendor_boot.img"))
    }

    // ----- engine: modules -----------------------------------------------------------------------------

    @Test
    fun disableModulesNeedsConfirmationAndRoot() = runTest {
        val lib = Library(tmp.newFolder("lib4"))
        val approvals = ApprovalCenter()
        val phone = FakePhone(RescueProbeFacts(TargetMode.ADB, bootCompleted = "0", rootShell = true, moduleNames = listOf("badmod")))
        val engine = BootloopRescueEngine(lib, approvals, OutputLog(), phone)

        val job = launch { runCatching { engine.fixModules(ModuleFix.DISABLE_ALL) } }
        assertEquals("DISABLE MODULES", answer(approvals, "wrong phrase"))
        answer(approvals, "", approve = false)
        job.join()
        assertTrue(job.isCancelled || phone.commands.isEmpty())
        assertTrue(phone.commands.none { it.contains("disable") })

        val job2 = launch { engine.fixModules(ModuleFix.DISABLE_ALL) }
        assertEquals("DISABLE MODULES", answer(approvals, "DISABLE MODULES"))
        job2.join()
        assertTrue(phone.commands.any { it.startsWith("adb shell su -c '") && it.contains("touch") && it.contains("/disable") })
        assertTrue(phone.commands.contains("adb shell reboot"))
    }

    @Test
    fun moduleFixRefusedWithoutRootOrAdb() = runTest {
        val lib = Library(tmp.newFolder("lib5"))
        val noRoot = FakePhone(RescueProbeFacts(TargetMode.ADB, bootCompleted = "0", rootShell = false))
        try {
            BootloopRescueEngine(lib, ApprovalCenter(), OutputLog(), noRoot).fixModules(ModuleFix.DISABLE_ALL)
            fail("expected refusal")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Safe Mode"))
        }
        val fb = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT, rootShell = true))
        try {
            BootloopRescueEngine(lib, ApprovalCenter(), OutputLog(), fb).fixModules(ModuleFix.DISABLE_ALL)
            fail("expected refusal")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("ADB is not reachable"))
        }
        assertTrue(noRoot.commands.isEmpty() && fb.commands.isEmpty())
    }

    @Test
    fun magiskRemoveOnlyWhenMagiskPresentAndUsesRootShellDirectly() = runTest {
        val lib = Library(tmp.newFolder("lib6"))
        val approvals = ApprovalCenter()
        val noMagisk = FakePhone(RescueProbeFacts(TargetMode.ADB, adbState = "recovery", shellIsRoot = true, hasMagisk = false))
        try {
            BootloopRescueEngine(lib, approvals, OutputLog(), noMagisk).fixModules(ModuleFix.MAGISK_REMOVE_ALL)
            fail("expected refusal")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Magisk"))
        }
        val phone = FakePhone(RescueProbeFacts(TargetMode.ADB, adbState = "recovery", shellIsRoot = true, hasMagisk = true))
        val job = launch { BootloopRescueEngine(lib, approvals, OutputLog(), phone).fixModules(ModuleFix.MAGISK_REMOVE_ALL) }
        assertEquals("REMOVE MODULES", answer(approvals, "REMOVE MODULES"))
        job.join()
        assertTrue(phone.commands.contains("adb shell magisk --remove-modules -n"))
    }

    // ----- engine: restore -----------------------------------------------------------------------------

    private fun fbVars(slot: String = "a", product: String = "shiba", unlocked: String = "yes") =
        mapOf("product" to product, "current-slot" to slot, "slot-count" to "2", "unlocked" to unlocked)

    @Test
    fun restoreFromAdbRebootsToFastbootAndFlashesVerifiedBackup() = runTest {
        val lib = Library(tmp.newFolder("lib7"))
        val name = savedBackup(lib)
        val approvals = ApprovalCenter()
        val phone = FakePhone(RescueProbeFacts(TargetMode.ADB, bootCompleted = "0", identity = shiba), vars = fbVars())
        val job = launch { BootloopRescueEngine(lib, approvals, OutputLog(), phone).restoreStock(name) }
        assertEquals("RESCUE boot", answer(approvals, "RESCUE boot"))
        job.join()
        assertEquals(listOf("adb reboot bootloader", "fastboot flash boot $name", "fastboot reboot"), phone.commands)
    }

    @Test
    fun restoreCancelledWritesNothing() = runTest {
        val lib = Library(tmp.newFolder("lib8"))
        val name = savedBackup(lib)
        val approvals = ApprovalCenter()
        val phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT, fastbootVars = fbVars()), vars = fbVars())
        val job = launch {
            try { BootloopRescueEngine(lib, approvals, OutputLog(), phone).restoreStock(name) } catch (e: IOException) { }
        }
        answer(approvals, "", approve = false)
        job.join()
        assertTrue(phone.commands.isEmpty())
    }

    @Test
    fun restoreRefusesDamagedBackupWrongPhoneAndLockedBootloader() = runTest {
        val lib = Library(tmp.newFolder("lib9"))
        val name = savedBackup(lib)

        // Wrong phone in fastboot.
        var approvals = ApprovalCenter()
        var phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT), vars = fbVars(product = "husky"))
        var job = launch {
            try { BootloopRescueEngine(lib, approvals, OutputLog(), phone).restoreStock(name); fail("wrong phone must be refused") } catch (e: IOException) { }
        }
        answer(approvals, "RESCUE boot")
        job.join()
        assertTrue(phone.commands.none { it.startsWith("fastboot flash") })

        // Locked bootloader.
        approvals = ApprovalCenter()
        phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT), vars = fbVars(unlocked = "no"))
        job = launch {
            try { BootloopRescueEngine(lib, approvals, OutputLog(), phone).restoreStock(name); fail("locked must be refused") } catch (e: IOException) { }
        }
        answer(approvals, "RESCUE boot")
        job.join()
        assertTrue(phone.commands.none { it.startsWith("fastboot flash") })

        // Damaged backup: refused before any confirmation.
        val f = lib.get(name)!!.file
        val bytes = f.readBytes(); bytes[300] = (bytes[300].toInt() xor 1).toByte(); f.writeBytes(bytes)
        phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT), vars = fbVars())
        try {
            BootloopRescueEngine(lib, ApprovalCenter(), OutputLog(), phone).restoreStock(name)
            fail("damaged backup must be refused")
        } catch (e: IOException) {
            assertTrue(e.message!!.startsWith("Refused"))
        }
        assertTrue(phone.commands.isEmpty())
    }

    @Test
    fun restoreRefusesImageWithoutSafetyFile() = runTest {
        val lib = Library(tmp.newFolder("lib10"))
        lib.importStream("boot.img", fakeBootImage().inputStream())
        val phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT), vars = fbVars())
        try {
            BootloopRescueEngine(lib, ApprovalCenter(), OutputLog(), phone).restoreStock("boot.img")
            fail("expected refusal")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("safety file"))
        }
        assertTrue(phone.commands.isEmpty())
    }

    // ----- engine: slot switch -------------------------------------------------------------------------

    @Test
    fun slotSwitchConfirmsAndSwitches() = runTest {
        val lib = Library(tmp.newFolder("lib11"))
        val approvals = ApprovalCenter()
        val phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT), vars = fbVars(slot = "b"))
        var result: String? = null
        val job = launch { result = BootloopRescueEngine(lib, approvals, OutputLog(), phone).switchSlot() }
        assertEquals("SLOT a", answer(approvals, "SLOT a"))
        job.join()
        assertEquals("a", result)
        assertEquals(listOf("fastboot set_active a", "fastboot reboot"), phone.commands)
    }

    @Test
    fun slotSwitchRefusedOnNonAbWrongPhraseAndOutsideFastboot() = runTest {
        val lib = Library(tmp.newFolder("lib12"))
        var phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT), vars = mapOf("current-slot" to "a", "slot-count" to "1"))
        try {
            BootloopRescueEngine(lib, ApprovalCenter(), OutputLog(), phone).switchSlot()
            fail("non-A/B must be refused")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("only one boot copy"))
        }
        assertTrue(phone.commands.isEmpty())

        phone = FakePhone(RescueProbeFacts(TargetMode.ADB, bootCompleted = "1"))
        try {
            BootloopRescueEngine(lib, ApprovalCenter(), OutputLog(), phone).switchSlot()
            fail("ADB must be refused")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("fastboot"))
        }

        val approvals = ApprovalCenter()
        phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT), vars = fbVars(slot = "a"))
        val job = launch {
            try { BootloopRescueEngine(lib, approvals, OutputLog(), phone).switchSlot() } catch (e: IOException) { }
        }
        assertEquals("SLOT b", answer(approvals, "slot b"))
        job.join()
        assertTrue(phone.commands.isEmpty())
    }

    @Test
    fun checkReportsDetectionAndBackups() = runTest {
        val lib = Library(tmp.newFolder("lib13"))
        savedBackup(lib)
        val phone = FakePhone(RescueProbeFacts(TargetMode.FASTBOOT, identity = shiba, fastbootVars = fbVars()), vars = fbVars())
        val (d, b) = BootloopRescueEngine(lib, ApprovalCenter(), OutputLog(), phone).check()
        assertEquals(RescueMode.FASTBOOT, d.mode)
        assertEquals(1, b.count { it.usable })
        assertTrue(phone.commands.isEmpty())
    }
}
