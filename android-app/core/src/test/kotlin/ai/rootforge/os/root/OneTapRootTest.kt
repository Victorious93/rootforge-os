// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.root

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.device.BootloaderLock
import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.fastboot.FlashSafety
import ai.rootforge.os.usb.TargetMode
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OneTapRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun fakeBootImage(tag: String = "stock", headerVersion: Int = 4, kernelSize: Int = 1024): ByteArray {
        val ramdiskSize = 512
        val page = 4096
        fun pad(n: Int) = if (n <= 0) 0 else ((n + page - 1) / page) * page
        val bytes = ByteArray(page + pad(kernelSize) + pad(ramdiskSize))
        "ANDROID!".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(8, kernelSize) // kernelSize; init_boot images use 0
        bb.putInt(12, ramdiskSize)
        bb.putInt(40, headerVersion)
        tag.toByteArray(Charsets.US_ASCII).copyInto(bytes, 44)
        return bytes
    }

    private fun fakeInitBootImage(tag: String = "stock-init"): ByteArray =
        fakeBootImage(tag, kernelSize = 0)

    private fun fakeVendorBoot(): ByteArray {
        val bytes = ByteArray(4096)
        "VNDRBOOT".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
        return bytes
    }

    private fun pixel8Probe(
        bootloader: BootloaderLock = BootloaderLock.UNLOCKED,
        batteryPercent: Int? = 75,
        batteryCharging: Boolean? = false,
        currentRootActive: Boolean = false,
        hasInitBoot: Boolean? = true,
        kernelRaw: String = "5.15.148-android14-11-g123456",
        rootManagers: List<RootManager> = emptyList(),
    ) = RootDeviceProbe(
        identity = DeviceIdentity(
            mode = TargetMode.ADB,
            brand = "Google",
            model = "Pixel 8",
            codename = "shiba",
            product = "shiba",
            androidVersion = "14",
            sdk = "34",
            bootloader = bootloader,
            rootManagers = rootManagers,
            slot = "a",
            serial = "38121FDH2000AB",
        ),
        kernelRaw = kernelRaw,
        cpuAbi = "arm64-v8a",
        firstApiLevel = 34,
        hasInitBoot = hasInitBoot,
        currentRootActive = currentRootActive,
        batteryPercent = batteryPercent,
        batteryCharging = batteryCharging,
    )

    @Test
    fun kernelReleaseParserDistinguishesGki2AndNonGki() {
        val gki = KernelReleaseParser.parse("5.15.148-android14-11-g8a1b2c3")
        assertNotNull(gki)
        assertEquals(5, gki!!.major)
        assertEquals(15, gki.minor)
        assertEquals(148, gki.patch)
        assertEquals(14, gki.androidRelease)
        assertEquals(11, gki.kmiGeneration)
        assertEquals("5.15-android14-11", gki.kmi)
        assertTrue(gki.isGki2)
        assertTrue(gki.supportsApatchKernelRange)

        val nonGki = KernelReleaseParser.parse("4.19.157-perf-g9999")
        assertNotNull(nonGki)
        assertFalse(nonGki!!.isGki2)
        assertTrue(nonGki.supportsApatchKernelRange)

        val tooOld = KernelReleaseParser.parse("3.10.84-legacy")
        assertNotNull(tooOld)
        assertFalse(tooOld!!.isGki2)
        assertFalse(tooOld.supportsApatchKernelRange)

        assertNull(KernelReleaseParser.parse(""))
        assertNull(KernelReleaseParser.parse("not-a-kernel"))
    }

    @Test
    fun advisorRecommendsKernelSuOnGki2AndMagiskOnNonGki() {
        val gkiRec = OneTapRootAdvisor.recommend(pixel8Probe())
        assertEquals(RootManager.KERNELSU, gkiRec.recommended)
        assertEquals("init_boot", gkiRec.partition)
        assertFalse(gkiRec.canBootOnce)
        assertTrue(gkiRec.options.none { it.manager == RootManager.KITSUNE })

        val apatchOpt = gkiRec.options.first { it.manager == RootManager.APATCH }
        assertTrue(apatchOpt.supported)
        assertEquals("boot", apatchOpt.partition)
        assertTrue(apatchOpt.canBootOnce)

        val olderNonGki = RootDeviceProbe(
            identity = DeviceIdentity(
                mode = TargetMode.ADB,
                brand = "OnePlus",
                model = "OnePlus 7T",
                codename = "hotdogb",
                product = "hotdogb",
                bootloader = BootloaderLock.UNLOCKED,
                slot = "b",
            ),
            kernelRaw = "4.14.190-perf+",
            cpuAbi = "arm64-v8a",
            firstApiLevel = 29,
            hasInitBoot = false,
            batteryPercent = 80,
        )
        val nonGkiRec = OneTapRootAdvisor.recommend(olderNonGki)
        assertEquals(RootManager.MAGISK, nonGkiRec.recommended)
        assertEquals("boot", nonGkiRec.partition)
        assertTrue(nonGkiRec.canBootOnce)
        assertFalse(nonGkiRec.options.first { it.manager == RootManager.KERNELSU }.supported)
        assertTrue(nonGkiRec.options.first { it.manager == RootManager.APATCH }.supported)
    }

    @Test
    fun advisorRespectsExistingManagerAndArm64RequirementForApatch() {
        val withMagisk = OneTapRootAdvisor.recommend(
            pixel8Probe(rootManagers = listOf(RootManager.MAGISK), currentRootActive = true),
        )
        assertEquals(RootManager.MAGISK, withMagisk.recommended)
        assertNotNull(withMagisk.existingRootNote)

        val x86Probe = pixel8Probe(kernelRaw = "5.15.100-custom").copy(cpuAbi = "x86_64")
        val x86Rec = OneTapRootAdvisor.recommend(x86Probe)
        assertFalse(x86Rec.options.first { it.manager == RootManager.APATCH }.supported)
    }

    @Test
    fun backupStoreCreatesVerifiedBackupWithSidecarAndDetectsTampering() {
        val lib = Library(tmp.newFolder("lib"))
        val stockFile = lib.importStream("init_boot.img", fakeInitBootImage("stock-init").inputStream())
        val probe = pixel8Probe()

        val record = OneTapRootBackupStore.createVerifiedBackup(
            library = lib,
            sourceImage = stockFile,
            identity = probe.identity.toTargetIdentity(),
            partition = "init_boot",
            manager = RootManager.KERNELSU,
            serialMasked = probe.identity.maskedSerial,
            now = Instant.parse("2026-12-19T19:00:00Z"),
        )
        assertTrue(OneTapRootBackupStore.verifyBackup(lib, record).ok)

        val backupLibFile = lib.get(record.stockBackupFileName)!!
        val safety = FlashSafety.evaluateLibrary(lib, backupLibFile, probe.identity.toTargetIdentity())
        assertTrue("auto-generated sidecar must satisfy FlashSafety", safety.allowed)

        // Tamper with a single byte and verify detection
        val bytes = backupLibFile.file.readBytes()
        bytes[100] = (bytes[100].toInt() xor 0xFF).toByte()
        backupLibFile.file.writeBytes(bytes)
        assertFalse(OneTapRootBackupStore.verifyBackup(lib, record).ok)
    }

    @Test
    fun backupStoreRejectsVendorBoot() {
        val lib = Library(tmp.newFolder("lib-vnd"))
        val vendor = lib.importStream("vendor_boot.img", fakeVendorBoot().inputStream())
        val probe = pixel8Probe()
        try {
            OneTapRootBackupStore.createVerifiedBackup(
                lib, vendor, probe.identity.toTargetIdentity(), "boot", RootManager.MAGISK, probe.identity.maskedSerial,
            )
            fail("Expected vendor_boot to be rejected")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("vendor_boot", ignoreCase = true))
        }
    }

    @Test
    fun preflightBlocksLockedBootloaderAndLowBattery() {
        val lib = Library(tmp.newFolder("lib-pre"))
        val stock = lib.importStream("boot.img", fakeBootImage("stock").inputStream())
        val probe = pixel8Probe(hasInitBoot = false)
        val record = OneTapRootBackupStore.createVerifiedBackup(
            lib, stock, probe.identity.toTargetIdentity(), "boot", RootManager.MAGISK, probe.identity.maskedSerial,
        )
        val patched = lib.importStream("magisk_patched.img", fakeBootImage("patched").inputStream())
        OneTapRootManifest.writeSidecar(lib, patched.name, probe.identity.toTargetIdentity(), ai.rootforge.os.core.FileDigest.sha256Hex(patched.file))
        val safety = FlashSafety.evaluateLibrary(lib, patched, probe.identity.toTargetIdentity())
        val backupCheck = OneTapRootBackupStore.verifyBackup(lib, record)

        val locked = OneTapRootPreflight.check(
            probe.copy(identity = probe.identity.copy(bootloader = BootloaderLock.LOCKED)),
            record, backupCheck, patched, safety, "boot",
        )
        assertFalse(locked.ok)
        assertTrue(locked.blockers.any { it.contains("locked", ignoreCase = true) })

        val lowBat = OneTapRootPreflight.check(
            probe.copy(batteryPercent = 12, batteryCharging = false),
            record, backupCheck, patched, safety, "boot",
        )
        assertFalse(lowBat.ok)
        assertTrue(lowBat.blockers.any { it.contains("Battery", ignoreCase = true) })

        val lowBatCharging = OneTapRootPreflight.check(
            probe.copy(batteryPercent = 12, batteryCharging = true),
            record, backupCheck, patched, safety, "boot",
        )
        assertTrue("low battery while charging should be allowed", lowBatCharging.ok)
    }

    private class FakeOneTapRootBridge(
        private val library: Library,
        var probe: RootDeviceProbe,
        var mode: TargetMode = TargetMode.ADB,
        var fastbootVars: Map<String, String> = mapOf(
            "product" to "shiba",
            "device" to "shiba",
            "current-slot" to "a",
            "unlocked" to "yes",
            "max-download-size" to "0x10000000",
        ),
        val stockBytes: ByteArray,
        val patchedBytes: ByteArray,
    ) : OneTapRootBridge {
        val events = mutableListOf<String>()
        val flashed = mutableListOf<Pair<String, String>>()
        val booted = mutableListOf<String>()
        var rooted = false

        override suspend fun currentMode(): TargetMode? = mode
        override suspend fun readProbe(): RootDeviceProbe {
            events += "probe"
            return probe
        }

        override suspend fun readStockPartitionViaSu(partition: String, slotSuffix: String, saveAsName: String): LibraryFile {
            events += "readStock:$partition$slotSuffix"
            return library.importStream(saveAsName, stockBytes.inputStream())
        }

        override suspend fun stageBootImage(image: LibraryFile) {
            events += "stage:${image.name}"
        }

        override suspend fun launchManager(manager: RootManager) {
            events += "launch:${manager.name}"
        }

        override suspend fun findAndPullPatched(manager: RootManager): LibraryFile {
            val name = "${manager.patchedPrefix}_test.img"
            events += "pullPatched:$name"
            return library.importStream(name, patchedBytes.inputStream())
        }

        override suspend fun rebootToBootloader() {
            events += "rebootBootloader"
            mode = TargetMode.FASTBOOT
        }

        override suspend fun waitForFastboot(timeoutMs: Long): Boolean {
            events += "waitFastboot"
            return mode == TargetMode.FASTBOOT
        }

        override suspend fun fastbootGetvarAll(): Map<String, String> {
            events += "getvarAll"
            return fastbootVars
        }

        override suspend fun fastbootFlash(partition: String, image: LibraryFile) {
            events += "flash:$partition:${image.name}"
            flashed += partition to image.name
            rooted = image.name.contains("patched")
        }

        override suspend fun fastbootBoot(image: LibraryFile) {
            events += "bootOnce:${image.name}"
            booted += image.name
        }

        override suspend fun fastbootRebootSystem() {
            events += "rebootSystem"
            mode = TargetMode.ADB
        }

        override suspend fun verifyRootStatus(manager: RootManager): RootVerifyResult {
            events += "verify:${manager.name}"
            return if (rooted) {
                RootVerifyResult(true, "uid=0(root) gid=0(root)", true, "Root is active with ${manager.label} (uid=0).")
            } else {
                RootVerifyResult(false, "su: not found", true, "Root is not active yet.")
            }
        }
    }

    @Test
    fun fullDryRunEndToEndRootBootOnceVerifyAndUndo() = runTest {
        val lib = Library(tmp.newFolder("lib-e2e"))
        val log = OutputLog()
        val approvals = ApprovalCenter()
        val probe = pixel8Probe(hasInitBoot = false, currentRootActive = true)
        val bridge = FakeOneTapRootBridge(
            library = lib,
            probe = probe,
            stockBytes = fakeBootImage("stock-boot"),
            patchedBytes = fakeBootImage("patched-boot"),
        )
        val engine = OneTapRootEngine(lib, approvals, log, bridge, clock = { Instant.parse("2026-12-19T19:15:00Z") })

        // 1. Probe & recommend
        val (p, rec, existing) = engine.probe()
        assertNull(existing)
        assertEquals(RootManager.KERNELSU, rec.recommended)
        assertEquals("boot", rec.partition)
        assertTrue(rec.canBootOnce)

        // 2. Read stock image from phone (allowed because currentRootActive = true)
        val stock = engine.readStockFromPhone(p, "boot")

        // 3. Back up stock + stage + launch manager
        val backup = engine.backupAndStage(p, stock, RootManager.KERNELSU, "boot")
        assertTrue(OneTapRootBackupStore.verifyBackup(lib, backup).ok)

        // 4. Pull patched image + auto-generate FlashManifest sidecar
        val (patched, updatedBackup) = engine.pullAndVerifyPatched(p, RootManager.KERNELSU, backup)
        assertEquals(patched.name, updatedBackup.patchedFileName)

        // 5. Boot once to test (allowed on boot)
        engine.bootOnceToTest(p, patched, "boot")
        assertEquals(listOf(patched.name), bridge.booted)
        bridge.mode = TargetMode.ADB

        // 6. One-Tap Flash with plain-words approval
        val flashJob = launch {
            engine.flashOneTap(p, updatedBackup, patched, "boot", RootManager.KERNELSU)
        }
        testScheduler.runCurrent()
        val req = approvals.pending.value.single()
        assertEquals("ROOT boot", req.phrase)
        assertTrue(approvals.answer(req.id, true, "ROOT boot"))
        flashJob.join()

        assertEquals(listOf("boot" to patched.name), bridge.flashed)

        // 7. Verify root
        val verified = engine.verifyRoot(RootManager.KERNELSU)
        assertTrue(verified.rooted)

        // 8. One-Tap Undo restores verified stock backup
        val undoJob = launch {
            engine.undoOneTap(p, updatedBackup)
        }
        testScheduler.runCurrent()
        val undoReq = approvals.pending.value.single()
        assertEquals("UNDO boot", undoReq.phrase)
        assertTrue(approvals.answer(undoReq.id, true, "UNDO boot"))
        undoJob.join()

        assertEquals(2, bridge.flashed.size)
        assertEquals("boot" to updatedBackup.stockBackupFileName, bridge.flashed[1])
        assertFalse(engine.verifyRoot(RootManager.KERNELSU).rooted)
    }

    @Test
    fun flashAndUndoRefuseUnsafeConditionsWithZeroWrites() = runTest {
        val lib = Library(tmp.newFolder("lib-unsafe"))
        val log = OutputLog()
        val approvals = ApprovalCenter()
        val probe = pixel8Probe(bootloader = BootloaderLock.LOCKED, hasInitBoot = true)
        val bridge = FakeOneTapRootBridge(
            library = lib,
            probe = probe,
            stockBytes = fakeInitBootImage("stock-init"),
            patchedBytes = fakeInitBootImage("patched-init"),
        )
        val engine = OneTapRootEngine(lib, approvals, log, bridge)

        val stock = lib.importStream("init_boot.img", bridge.stockBytes.inputStream())
        val backup = engine.backupAndStage(probe, stock, RootManager.KERNELSU, "init_boot")
        val (patched, updated) = engine.pullAndVerifyPatched(probe, RootManager.KERNELSU, backup)

        // Boot once refused on init_boot
        try {
            engine.bootOnceToTest(probe, patched, "init_boot")
            fail("Expected boot once to fail on init_boot")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("init_boot"))
        }

        // Flash refused on locked bootloader
        try {
            engine.flashOneTap(probe, updated, patched, "init_boot", RootManager.KERNELSU)
            fail("Expected flash to fail on locked bootloader")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("locked", ignoreCase = true))
        }
        assertTrue(bridge.flashed.isEmpty())

        // Undo refused if backup file is corrupted on disk
        val backupFile = lib.get(updated.stockBackupFileName)!!.file
        val bytes = backupFile.readBytes()
        bytes[200] = (bytes[200].toInt() xor 0xAA).toByte()
        backupFile.writeBytes(bytes)
        try {
            engine.undoOneTap(probe, updated)
            fail("Expected undo to fail on corrupted backup")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("SHA-256"))
        }
        assertTrue(bridge.flashed.isEmpty())
    }

    @Test
    fun flashRefusesWhenSavedBackupIsForADifferentPartition() = runTest {
        val lib = Library(tmp.newFolder("lib-part-mismatch"))
        val log = OutputLog()
        val approvals = ApprovalCenter()
        val probe = pixel8Probe(hasInitBoot = true)
        val bridge = FakeOneTapRootBridge(
            library = lib,
            probe = probe,
            stockBytes = fakeInitBootImage("stock-init"),
            patchedBytes = fakeBootImage("patched-boot"),
        )
        val engine = OneTapRootEngine(lib, approvals, log, bridge)

        val stock = lib.importStream("init_boot.img", bridge.stockBytes.inputStream())
        val backup = engine.backupAndStage(probe, stock, RootManager.KERNELSU, "init_boot")
        val patched = lib.importStream("boot_patched.img", bridge.patchedBytes.inputStream())
        OneTapRootManifest.writeSidecar(lib, patched.name, probe.identity.toTargetIdentity(), ai.rootforge.os.core.FileDigest.sha256Hex(patched.file))

        val flashJob = launch {
            try {
                engine.flashOneTap(probe, backup, patched, "boot", RootManager.APATCH)
                fail("flashing boot with an init_boot backup must be refused")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("init_boot"))
                assertTrue(e.message!!.contains("boot"))
            }
        }
        testScheduler.runCurrent()
        approvals.pending.value.singleOrNull()?.let { req ->
            approvals.answer(req.id, true, req.phrase ?: "ROOT boot")
        }
        flashJob.join()
        assertTrue("mismatched partition flash must write nothing", bridge.flashed.isEmpty())
    }

    @Test
    fun stockDumpNeedsExitZeroAndTheFullPartitionSize() {
        assertTrue(stockDumpFinished(0))
        assertFalse(stockDumpFinished(1))
        assertFalse("a missing exit status is not a finished dump", stockDumpFinished(null))
        assertEquals(4096L, parsePartitionBytes("4096\n"))
        assertNull(parsePartitionBytes("not a number"))
        assertNull(parsePartitionBytes("0"))
        assertNull(stockBackupSizeMismatch(4096, 4096))
        assertTrue(stockBackupSizeMismatch(2048, 4096)!!.contains("2048"))
        assertTrue(stockBackupSizeMismatch(4096, null)!!.contains("partition size"))
        val truncated = tmp.newFile("short-boot.img")
        truncated.writeBytes(fakeBootImage("stock-boot").copyOf(2048))
        assertTrue(inspectBootImageFile(truncated) is BootImageParser.Result.Invalid)
    }

    @Test
    fun backupRefusesBootImageSavedAsInitBoot() {
        val lib = Library(tmp.newFolder("lib-wrong-image"))
        val probe = pixel8Probe()
        val boot = lib.importStream("boot.img", fakeBootImage("stock-boot").inputStream())
        try {
            OneTapRootBackupStore.createVerifiedBackup(
                lib, boot, probe.identity.toTargetIdentity(), "init_boot", RootManager.KERNELSU, probe.identity.maskedSerial,
            )
            fail("a boot image must not be saved as the init_boot backup")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("init_boot"))
        }
        val initBoot = lib.importStream("init_boot.img", fakeInitBootImage().inputStream())
        try {
            OneTapRootBackupStore.createVerifiedBackup(
                lib, initBoot, probe.identity.toTargetIdentity(), "boot", RootManager.APATCH, probe.identity.maskedSerial,
            )
            fail("an init_boot image must not be saved as the boot backup")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("boot"))
        }
    }
}
