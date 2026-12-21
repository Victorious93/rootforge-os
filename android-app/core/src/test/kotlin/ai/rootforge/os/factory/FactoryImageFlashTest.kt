// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.factory

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.fastboot.FlashSafety
import ai.rootforge.os.fastboot.TargetIdentity
import ai.rootforge.os.usb.TargetMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FactoryImageFlashTest {
    private fun tempDir(): File = Files.createTempDirectory("factory-flash-test").toFile()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private val fastbootInfo = """
        # generated
        version 1
        flash boot
        flash init_boot
        flash dtbo
        flash vbmeta
        reboot fastboot
        update-super
        flash system
        flash vendor
        if-wipe erase misc
    """.trimIndent()

    private fun innerZip(codename: String = "husky", info: String? = fastbootInfo, board: String = codename): ByteArray {
        val m = linkedMapOf<String, ByteArray>()
        for (n in listOf("boot", "init_boot", "dtbo", "vbmeta", "system", "vendor")) m["$n.img"] = ByteArray(4096) { (it + n.length).toByte() }
        m["super_empty.img"] = ByteArray(512)
        m["android-info.txt"] = "require board=$board\n".toByteArray()
        if (info != null) m["fastboot-info.txt"] = info.toByteArray()
        return zip(m)
    }

    private fun factoryZip(
        codename: String = "husky",
        build: String = "ap2a.240805.005",
        radio: Boolean = true,
        extra: Map<String, ByteArray> = emptyMap(),
        inner: ByteArray = innerZip(codename),
    ): ByteArray {
        val p = "$codename-$build/"
        val m = linkedMapOf(
            "${p}flash-all.sh" to "#!/bin/sh\n".toByteArray(),
            "${p}bootloader-$codename-ripcurrent-1.img" to ByteArray(2048) { 1 },
            "${p}image-$codename-$build.zip" to inner,
        )
        if (radio) m["${p}radio-$codename-1.0.img"] = ByteArray(1024) { 2 }
        m.putAll(extra)
        return zip(m)
    }

    private fun write(dir: File, name: String, bytes: ByteArray) = File(dir, name).apply { writeBytes(bytes) }

    private fun prepared(dir: File, bytes: ByteArray = factoryZip(), codename: String? = null): PreparedFactoryImage {
        val f = write(dir, "husky-factory.zip", bytes)
        val r = FactoryImageFlash.prepare(f, sha256(bytes), File(dir, "library"), codename)
        assertTrue(r.toString(), r is FactoryPrepareResult.Ok)
        return (r as FactoryPrepareResult.Ok).image
    }

    private fun fbVars(product: String = "husky", unlocked: String? = "yes", extra: Map<String, String> = emptyMap()): Map<String, String> {
        val m = linkedMapOf("product" to product, "current-slot" to "a", "serialno" to "SER1", "max-download-size" to "0x10000000")
        if (unlocked != null) m["unlocked"] = unlocked
        m.putAll(extra)
        return m
    }

    // ---- prepare ----

    @Test
    fun validFactoryZipIsVerifiedUnpackedAndGetsSafetyManifests() {
        val dir = tempDir()
        val img = prepared(dir)
        assertEquals("husky", img.codename)
        assertEquals("ap2a.240805.005", img.buildId)
        assertEquals("Pixel 8 Pro", img.modelName)
        assertNotNull(img.bootloader)
        assertNotNull(img.radio)
        assertEquals("image-husky-ap2a.240805.005.zip", img.imageZip.originalName)
        assertTrue(img.folder.path.contains("factory-flash/husky-ap2a.240805.005"))
        val lib = Library(File(dir, "library"))
        for (c in img.components) {
            assertEquals(c.sha256, MessageDigest.getInstance("SHA-256").digest(c.file.readBytes()).joinToString("") { "%02x".format(it) })
            val side = lib.get(c.manifestName)
            assertNotNull("manifest for ${c.libraryName}", side)
            // The normal flash safety check accepts it for this phone...
            val ok = FlashSafety.evaluateLibrary(lib, lib.get(c.libraryName)!!, TargetIdentity(product = "husky"))
            assertTrue(ok.blockers.toString(), ok.allowed)
            // ...and still refuses it for another phone.
            val bad = FlashSafety.evaluateLibrary(lib, lib.get(c.libraryName)!!, TargetIdentity(product = "shiba"))
            assertFalse(bad.allowed)
        }
        assertTrue(img.updateSteps.any { it is UpdateStep.UpdateSuper })
        assertTrue(img.updateSteps.any { it is UpdateStep.Erase && it.onlyWhenWiping })
    }

    @Test
    fun manualImagesWithoutManifestStayRefused() {
        val dir = tempDir()
        prepared(dir)
        val lib = Library(File(dir, "library"))
        val manual = lib.importStream("bootloader-manual.img", ByteArray(100).inputStream())
        assertFalse(FlashSafety.evaluateLibrary(lib, manual, TargetIdentity(product = "husky")).allowed)
    }

    @Test
    fun sha256MismatchIsRejectedAndNothingIsUnpacked() {
        val dir = tempDir()
        val bytes = factoryZip()
        val f = write(dir, "f.zip", bytes)
        val r = FactoryImageFlash.prepare(f, "0".repeat(64), File(dir, "library"))
        assertTrue(r is FactoryPrepareResult.Failed)
        assertTrue((r as FactoryPrepareResult.Failed).reason.contains("does NOT match"))
        assertFalse(File(dir, "library/factory-flash").exists())
        val bad = FactoryImageFlash.prepare(f, "not a hash", File(dir, "library"))
        assertTrue(bad is FactoryPrepareResult.Failed)
    }

    @Test
    fun otaZipIsRejected() {
        val dir = tempDir()
        val ota = zip(mapOf("payload.bin" to ByteArray(100), "payload_properties.txt" to "x".toByteArray(), "META-INF/com/android/metadata" to "y".toByteArray()))
        val r = FactoryImageFlash.prepare(write(dir, "ota.zip", ota), sha256(ota), File(dir, "library"))
        assertTrue(r is FactoryPrepareResult.Failed)
        assertTrue((r as FactoryPrepareResult.Failed).reason.contains("OTA"))
    }

    @Test
    fun zipSlipIsRejected() {
        val dir = tempDir()
        val evil = factoryZip(extra = mapOf("husky-ap2a.240805.005/../../evil.img" to ByteArray(10)))
        val r = FactoryImageFlash.prepare(write(dir, "evil.zip", evil), sha256(evil), File(dir, "library"))
        assertTrue(r is FactoryPrepareResult.Failed)
        assertTrue((r as FactoryPrepareResult.Failed).reason.contains("unsafe"))
        assertFalse(File(dir, "evil.img").exists())
    }

    @Test
    fun missingImageZipMixedCodenameAndWrongPhoneAreRejected() {
        val dir = tempDir()
        val noImage = zip(mapOf("husky-x/bootloader-husky-1.img" to ByteArray(10), "husky-x/flash-all.sh" to ByteArray(2)))
        assertTrue(FactoryImageFlash.prepare(write(dir, "a.zip", noImage), sha256(noImage), File(dir, "library")) is FactoryPrepareResult.Failed)
        val mixed = factoryZip(extra = mapOf("husky-ap2a.240805.005/radio-shiba-1.img" to ByteArray(10)), radio = false)
        val rm = FactoryImageFlash.prepare(write(dir, "b.zip", mixed), sha256(mixed), File(dir, "library"))
        assertTrue((rm as FactoryPrepareResult.Failed).reason.contains("mixed up"))
        val good = factoryZip()
        val wrongPhone = FactoryImageFlash.prepare(write(dir, "c.zip", good), sha256(good), File(dir, "library"), expectedCodename = "shiba")
        assertTrue((wrongPhone as FactoryPrepareResult.Failed).reason.contains("shiba"))
    }

    @Test
    fun radioIsOptional() {
        val img = prepared(tempDir(), factoryZip(radio = false))
        assertNull(img.radio)
        assertNotNull(img.bootloader)
    }

    // ---- phone checks and plan ----

    @Test
    fun phoneChecksRefuseWrongModeCodenameMismatchLockedAndUnknownLock() {
        val img = prepared(tempDir())
        val adb = FactoryImageFlash.phoneCheck(TargetMode.ADB, emptyMap())
        assertFalse(FactoryImageFlash.plan(img, adb, FactoryDataMode.KEEP_DATA, true).allowed)
        val none = FactoryImageFlash.phoneCheck(null, emptyMap())
        assertFalse(FactoryImageFlash.plan(img, none, FactoryDataMode.KEEP_DATA, true).allowed)

        val other = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars(product = "shiba"))
        val p1 = FactoryImageFlash.plan(img, other, FactoryDataMode.KEEP_DATA, true)
        assertFalse(p1.allowed)
        assertTrue(p1.blockers.any { it.contains("'shiba'") })

        val locked = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars(unlocked = "no"))
        assertTrue(FactoryImageFlash.plan(img, locked, FactoryDataMode.KEEP_DATA, true).blockers.any { it.contains("locked") })
        val unknown = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars(unlocked = null))
        assertFalse(FactoryImageFlash.plan(img, unknown, FactoryDataMode.KEEP_DATA, true).allowed)
        val noProduct = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars(product = ""))
        assertFalse(FactoryImageFlash.plan(img, noProduct, FactoryDataMode.KEEP_DATA, true).allowed)

        val low = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars(extra = mapOf("battery-soc-ok" to "no")))
        assertTrue(low.ready) // not a number, treated as unreadable
        val lowBat = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars(extra = mapOf("battery-level" to "10")))
        assertTrue(lowBat.blockers.any { it.contains("too low") })

        val ok = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars())
        assertTrue(ok.blockers.toString(), ok.ready)
        assertTrue(FactoryImageFlash.plan(img, ok, FactoryDataMode.KEEP_DATA, true).allowed)
        assertFalse(FactoryImageFlash.plan(img, null, FactoryDataMode.KEEP_DATA, true).allowed)
        assertEquals("https://developers.google.com/android/images#husky", ok.factoryImagesUrl)
    }

    @Test
    fun keepDataAndWipePlansDifferOnlyByWipeFlagAndEraseSteps() {
        val img = prepared(tempDir())
        val ok = FactoryImageFlash.phoneCheck(TargetMode.FASTBOOT, fbVars())
        val keep = FactoryImageFlash.plan(img, ok, FactoryDataMode.KEEP_DATA, true)
        val wipe = FactoryImageFlash.plan(img, ok, FactoryDataMode.WIPE_DATA, true)
        assertEquals(listOf("Write the bootloader", "Write the radio", "Write the system (Keep my data (update))"), keep.steps.map { it.title })
        assertEquals("fastboot flash bootloader bootloader-husky-ripcurrent-1.img", keep.steps[0].commands[0])
        assertEquals("fastboot reboot-bootloader", keep.steps[0].commands[1])
        assertEquals("fastboot update image-husky-ap2a.240805.005.zip", keep.steps[2].commands[0])
        assertEquals("fastboot -w update image-husky-ap2a.240805.005.zip", wipe.steps[2].commands[0])
        assertFalse(keep.lines.any { it.contains("-w") })
        assertFalse(keep.steps[2].commands.any { it.contains("erase") })
        assertTrue(wipe.steps[2].commands.any { it.contains("erase userdata") })
        assertTrue(wipe.steps[2].commands.any { it.contains("erase misc") })
        assertTrue(wipe.lines.any { it.contains("WARNING") && it.contains("erased") })
        assertEquals("FLASH FACTORY husky", keep.confirmationPhrase)
        assertEquals("WIPE FACTORY husky", wipe.confirmationPhrase)
    }

    @Test
    fun typedConfirmationMustMatchExactly() {
        assertTrue(FactoryImageFlash.confirmationMatches(FactoryDataMode.KEEP_DATA, "husky", "FLASH FACTORY husky"))
        assertFalse(FactoryImageFlash.confirmationMatches(FactoryDataMode.KEEP_DATA, "husky", "WIPE FACTORY husky"))
        assertFalse(FactoryImageFlash.confirmationMatches(FactoryDataMode.KEEP_DATA, "husky", "flash factory husky"))
        assertFalse(FactoryImageFlash.confirmationMatches(FactoryDataMode.KEEP_DATA, "husky", "FLASH FACTORY husky "))
        assertFalse(FactoryImageFlash.confirmationMatches(FactoryDataMode.KEEP_DATA, "husky", "FLASH FACTORY shiba"))
        assertTrue(FactoryImageFlash.confirmationMatches(FactoryDataMode.WIPE_DATA, "husky", "WIPE FACTORY husky"))
        assertFalse(FactoryImageFlash.confirmationMatches(FactoryDataMode.WIPE_DATA, "husky", "FLASH FACTORY husky"))
    }

    @Test
    fun boardRequirementIsChecked() {
        assertNull(FactoryImageFlash.checkBoardRequirement("require board=husky|shiba\n", "husky"))
        assertNotNull(FactoryImageFlash.checkBoardRequirement("require board=shiba\n", "husky"))
        assertNotNull(FactoryImageFlash.checkBoardRequirement("require board=husky\n", null))
    }

    // ---- engine ----

    private class FakeBridge(
        override val hasHostFastbootUpdate: Boolean,
        var product: String = "husky",
        var unlocked: String = "yes",
        var failOn: String? = null,
    ) : FactoryFlashBridge {
        val calls = mutableListOf<String>()
        var mode: TargetMode? = TargetMode.FASTBOOT
        var userspace = false
        override val singleDownloadLimit: Long? = if (hasHostFastbootUpdate) null else 0xFFFFFFFFL
        override suspend fun connectedMode(): TargetMode? = mode
        override suspend fun fastbootGetvarAll(): Map<String, String> =
            mapOf("product" to product, "unlocked" to unlocked, "current-slot" to "a", "serialno" to "SER1", "is-userspace" to if (userspace) "yes" else "no")
        private fun maybeFail(what: String) { if (failOn == what) throw java.io.IOException("boom at $what") }
        override suspend fun flashPartition(partition: String, image: File) { calls += "flash $partition"; maybeFail("flash $partition") }
        override suspend fun erasePartition(partition: String) { calls += "erase $partition" }
        override suspend fun downloadAndCommand(image: File, command: String) { calls += command }
        override suspend fun rebootBootloader() { calls += "reboot-bootloader"; userspace = false }
        override suspend fun rebootFastbootd() { calls += "reboot fastboot"; userspace = true }
        override suspend fun rebootSystem() { calls += "reboot"; mode = null }
        override suspend fun waitForFastboot(timeoutMs: Long): Boolean { mode = TargetMode.FASTBOOT; return true }
        override suspend fun hostFastbootUpdate(imageZip: File, wipe: Boolean, onLine: (String) -> Unit) {
            calls += (if (wipe) "-w " else "") + "update ${imageZip.name}"
            maybeFail("update")
            mode = null
        }
    }

    private inner class Rig(host: Boolean, bridge: FakeBridge = FakeBridge(host)) {
        val dir = tempDir()
        val lib = Library(File(dir, "library"))
        val approvals = ApprovalCenter()
        val log = OutputLog()
        val bridge = bridge
        val engine = FactoryFlashEngine(lib, approvals, log, bridge)
        val image: PreparedFactoryImage = run {
            val bytes = factoryZip()
            val r = engine.prepare(write(dir, "f.zip", bytes), sha256(bytes), null)
            (r as FactoryPrepareResult.Ok).image
        }

        /** Runs [block]; answers the approval with [typed] if one appears. Returns the typed phrase expected. */
        fun run(typed: String?, approve: Boolean = true, block: suspend () -> FactoryFlashOutcome): Pair<FactoryFlashOutcome, String?> = runBlocking {
            var outcome: FactoryFlashOutcome? = null
            var phrase: String? = null
            val job = CoroutineScope(Dispatchers.Default).launch { outcome = block() }
            while (job.isActive && approvals.pending.value.isEmpty()) Thread.sleep(10)
            approvals.pending.value.firstOrNull()?.let { req ->
                phrase = req.phrase
                // A wrong phrase is not accepted; the dialog stays open until it times out, so close it as declined.
                if (typed == null || !approvals.answer(req.id, approve, typed)) approvals.answer(req.id, false)
            }
            job.join()
            outcome!! to phrase
        }
    }

    @Test
    fun desktopKeepDataRunsOrderedStepsWithoutWipe() {
        val rig = Rig(host = true)
        val (out, phrase) = rig.run("FLASH FACTORY husky") { rig.engine.flash(rig.image, FactoryDataMode.KEEP_DATA) }
        assertEquals("FLASH FACTORY husky", phrase)
        assertTrue(out.toString(), out is FactoryFlashOutcome.Done)
        assertEquals(
            listOf("flash bootloader", "reboot-bootloader", "flash radio", "reboot-bootloader", "update factory-husky-ap2a.240805.005-image.zip"),
            rig.bridge.calls,
        )
    }

    @Test
    fun desktopWipeUsesWipeUpdate() {
        val rig = Rig(host = true)
        val (out, phrase) = rig.run("WIPE FACTORY husky") { rig.engine.flash(rig.image, FactoryDataMode.WIPE_DATA) }
        assertEquals("WIPE FACTORY husky", phrase)
        assertTrue(out is FactoryFlashOutcome.Done)
        assertTrue(rig.bridge.calls.last().startsWith("-w update"))
    }

    @Test
    fun wrongConfirmationWritesNothing() {
        for ((mode, typed) in listOf(
            FactoryDataMode.KEEP_DATA to "WIPE FACTORY husky",
            FactoryDataMode.KEEP_DATA to "flash factory husky",
            FactoryDataMode.WIPE_DATA to "FLASH FACTORY husky",
            FactoryDataMode.KEEP_DATA to null,
        )) {
            val rig = Rig(host = true)
            val (out, _) = rig.run(typed) { rig.engine.flash(rig.image, mode) }
            assertTrue("$mode $typed -> $out", out is FactoryFlashOutcome.Refused)
            assertTrue(rig.bridge.calls.isEmpty())
        }
    }

    @Test
    fun engineRefusesMismatchLockedAndChangedFilesBeforeAsking() {
        val mismatch = Rig(host = true, bridge = FakeBridge(true, product = "shiba"))
        val (o1, p1) = mismatch.run("FLASH FACTORY husky") { mismatch.engine.flash(mismatch.image, FactoryDataMode.KEEP_DATA) }
        assertTrue(o1 is FactoryFlashOutcome.Refused)
        assertNull(p1)
        val locked = Rig(host = true, bridge = FakeBridge(true, unlocked = "no"))
        val (o2, _) = locked.run("FLASH FACTORY husky") { locked.engine.flash(locked.image, FactoryDataMode.KEEP_DATA) }
        assertTrue(o2 is FactoryFlashOutcome.Refused)

        val changed = Rig(host = true)
        changed.image.bootloader!!.file.appendBytes(byteArrayOf(9))
        val (o3, p3) = changed.run("FLASH FACTORY husky") { changed.engine.flash(changed.image, FactoryDataMode.KEEP_DATA) }
        assertTrue(o3 is FactoryFlashOutcome.Refused)
        assertNull(p3)
        assertTrue(changed.bridge.calls.isEmpty())
    }

    @Test
    fun failureStopsImmediatelyAndReportsStepAndState() {
        val rig = Rig(host = true, bridge = FakeBridge(true, failOn = "flash radio"))
        val (out, _) = rig.run("FLASH FACTORY husky") { rig.engine.flash(rig.image, FactoryDataMode.KEEP_DATA) }
        assertTrue(out.toString(), out is FactoryFlashOutcome.Stopped)
        out as FactoryFlashOutcome.Stopped
        assertEquals(2, out.stepNumber)
        assertEquals("Write the radio", out.stepTitle)
        assertTrue(out.state.contains("fastboot"))
        assertFalse(rig.bridge.calls.any { it.contains("update") })

        val rig2 = Rig(host = true, bridge = FakeBridge(true, failOn = "update"))
        val (out2, _) = rig2.run("FLASH FACTORY husky") { rig2.engine.flash(rig2.image, FactoryDataMode.KEEP_DATA) }
        assertEquals(3, (out2 as FactoryFlashOutcome.Stopped).stepNumber)
    }

    @Test
    fun phoneAppRunsTheUpdateStepsItself() {
        val rig = Rig(host = false)
        val (out, _) = rig.run("FLASH FACTORY husky") { rig.engine.flash(rig.image, FactoryDataMode.KEEP_DATA) }
        assertTrue(out.toString(), out is FactoryFlashOutcome.Done)
        assertEquals(
            listOf(
                "flash bootloader", "reboot-bootloader", "flash radio", "reboot-bootloader",
                "flash boot", "flash init_boot", "flash dtbo", "flash vbmeta", "reboot fastboot",
                "update-super:super", "flash system", "flash vendor", "reboot",
            ),
            rig.bridge.calls,
        )
        val wipe = Rig(host = false)
        val (out2, _) = wipe.run("WIPE FACTORY husky") { wipe.engine.flash(wipe.image, FactoryDataMode.WIPE_DATA) }
        assertTrue(out2 is FactoryFlashOutcome.Done)
        assertTrue(wipe.bridge.calls.containsAll(listOf("erase userdata", "erase cache", "erase metadata", "erase misc", "update-super:super:wipe")))
        assertTrue(wipe.bridge.calls.indexOf("erase userdata") < wipe.bridge.calls.indexOf("flash boot"))
    }

    @Test
    fun phoneAppStopsWhenAnInnerStepFails() {
        val rig = Rig(host = false, bridge = FakeBridge(false, failOn = "flash system"))
        val (out, _) = rig.run("FLASH FACTORY husky") { rig.engine.flash(rig.image, FactoryDataMode.KEEP_DATA) }
        assertTrue(out is FactoryFlashOutcome.Stopped)
        assertEquals("Write the system (Keep my data (update))", (out as FactoryFlashOutcome.Stopped).stepTitle)
        assertFalse(rig.bridge.calls.contains("flash vendor"))
        assertFalse(rig.bridge.calls.contains("reboot"))
    }
}
