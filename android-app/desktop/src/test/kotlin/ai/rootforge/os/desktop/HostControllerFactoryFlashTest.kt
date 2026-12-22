package ai.rootforge.os.desktop

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.factory.FactoryDataMode
import ai.rootforge.os.factory.FactoryFlashOutcome
import ai.rootforge.os.factory.FactoryPrepareResult
import ai.rootforge.os.factory.PreparedFactoryImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

class HostControllerFactoryFlashTest {
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((n, d) in entries) { z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() }
        }
        return out.toByteArray()
    }

    private fun factoryZip(codename: String = "husky"): ByteArray {
        val build = "ap2a.240805.005"
        val inner = zip(
            mapOf(
                "boot.img" to ByteArray(2048),
                "system.img" to ByteArray(2048),
                "android-info.txt" to "require board=$codename\n".toByteArray(),
            ),
        )
        val p = "$codename-$build/"
        return zip(
            linkedMapOf(
                "${p}bootloader-$codename-1.img" to ByteArray(512) { 1 },
                "${p}radio-$codename-1.img" to ByteArray(512) { 2 },
                "${p}image-$codename-$build.zip" to inner,
                "${p}flash-all.sh" to "#!/bin/sh\n".toByteArray(),
            ),
        )
    }

    private class FakeCli(var product: String = "husky", var unlocked: String = "yes") : ProcessRunner() {
        val calls = mutableListOf<String>()
        override fun run(exe: File, args: List<String>, timeoutMs: Long, stdinBytes: ByteArray?): CmdResult {
            val cmd = args.dropWhile { it == "-s" || it == "PIXELSERIAL" }
            if (exe.name == "adb") {
                return if (cmd == listOf("devices", "-l")) CmdResult(0, "List of devices attached\n", "") else CmdResult(0, "", "")
            }
            if (exe.name == "fastboot") {
                if (cmd != listOf("devices")) calls += cmd.joinToString(" ")
                return when {
                    cmd == listOf("devices") -> CmdResult(0, "PIXELSERIAL\tfastboot\n", "")
                    cmd == listOf("getvar", "all") -> CmdResult(
                        0, "",
                        "(bootloader) product: $product\n(bootloader) unlocked: $unlocked\n(bootloader) current-slot: a\n(bootloader) serialno: PIXELSERIAL\n",
                    )
                    else -> CmdResult(0, "", "Finished.")
                }
            }
            return CmdResult(0, "", "")
        }
    }

    private class Rig(product: String = "husky", unlocked: String = "yes") {
        val dir = createTempDirectory("rf-desktop-factory").toFile()
        val adb = File(dir, "adb").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val fastboot = File(dir, "fastboot").apply { writeText("#!/bin/true\n"); setExecutable(true) }
        val lib = Library(File(dir, "library"))
        val approvals = ApprovalCenter()
        val cli = FakeCli(product, unlocked)
        val controller = HostController(
            HostToolset(adb, fastboot, null), cli, OutputLog(), lib, approvals,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        suspend fun connect() {
            controller.scan()
            controller.connect(controller.targets.value.first()).getOrThrow()
        }

        fun runFlash(typed: String?, block: suspend () -> FactoryFlashOutcome): Pair<FactoryFlashOutcome, String?> = runBlocking {
            var outcome: FactoryFlashOutcome? = null
            var phrase: String? = null
            val job = launch(Dispatchers.Default) { outcome = block() }
            while (job.isActive && approvals.pending.value.isEmpty()) Thread.sleep(10)
            approvals.pending.value.firstOrNull()?.let { req ->
                phrase = req.phrase
                // A wrong phrase is not accepted; the dialog stays open until it times out, so close it as declined.
                if (typed == null || !approvals.answer(req.id, true, typed)) approvals.answer(req.id, false)
            }
            job.join()
            outcome!! to phrase
        }
    }

    private suspend fun Rig.prepare(bytes: ByteArray, sha: String = sha256(bytes), expect: String? = null): FactoryPrepareResult {
        val f = lib.importStream("husky-factory.zip", bytes.inputStream())
        return controller.factoryPrepare(f, sha, expect).getOrThrow()
    }

    private fun writes(rig: Rig) = rig.cli.calls.filter { it.startsWith("flash") || it.contains("update") || it.startsWith("reboot") || it.startsWith("-w") }

    @Test
    fun verifyPlanPreviewAndKeepDataFlash() = runBlocking {
        val rig = Rig()
        rig.connect()
        val phone = rig.controller.factoryCheckPhone().getOrThrow()
        assertTrue(phone.blockers.toString(), phone.ready)
        assertEquals("husky", phone.product)

        val ok = rig.prepare(factoryZip(), expect = phone.product) as FactoryPrepareResult.Ok
        val img: PreparedFactoryImage = ok.image
        val plan = rig.controller.factoryPlan(img, phone, FactoryDataMode.KEEP_DATA)
        assertTrue(plan.blockers.toString(), plan.allowed)
        assertEquals("FLASH FACTORY husky", plan.confirmationPhrase)
        assertTrue(writes(rig).isEmpty()) // preview writes nothing

        val (out, phrase) = rig.runFlash("FLASH FACTORY husky") { rig.controller.factoryFlash(img, FactoryDataMode.KEEP_DATA).getOrThrow() }
        assertEquals("FLASH FACTORY husky", phrase)
        assertTrue(out.toString(), out is FactoryFlashOutcome.Done)
        val w = writes(rig)
        assertTrue(w[0].startsWith("flash bootloader "))
        assertEquals("reboot-bootloader", w[1])
        assertTrue(w[2].startsWith("flash radio "))
        assertEquals("reboot-bootloader", w[3])
        assertTrue(w[4], w[4].startsWith("update ") && w[4].endsWith("factory-husky-ap2a.240805.005-image.zip"))
        assertFalse(w.any { it.startsWith("-w") })
    }

    @Test
    fun wipeDataUsesWipeUpdateAfterWipePhrase() = runBlocking {
        val rig = Rig()
        rig.connect()
        val img = (rig.prepare(factoryZip()) as FactoryPrepareResult.Ok).image
        val plan = rig.controller.factoryPlan(img, rig.controller.factoryCheckPhone().getOrThrow(), FactoryDataMode.WIPE_DATA)
        assertEquals("WIPE FACTORY husky", plan.confirmationPhrase)
        val (out, phrase) = rig.runFlash("WIPE FACTORY husky") { rig.controller.factoryFlash(img, FactoryDataMode.WIPE_DATA).getOrThrow() }
        assertEquals("WIPE FACTORY husky", phrase)
        assertTrue(out.toString(), out is FactoryFlashOutcome.Done)
        assertTrue(writes(rig).last().startsWith("-w update "))
    }

    @Test
    fun wrongConfirmationAndBadZipAreRefused() = runBlocking {
        val rig = Rig()
        rig.connect()
        val bytes = factoryZip()
        assertTrue(rig.prepare(bytes, sha = "0".repeat(64)) is FactoryPrepareResult.Failed)
        val img = (rig.prepare(bytes) as FactoryPrepareResult.Ok).image
        for (typed in listOf("WIPE FACTORY husky", "flash factory husky", null)) {
            val (out, _) = rig.runFlash(typed) { rig.controller.factoryFlash(img, FactoryDataMode.KEEP_DATA).getOrThrow() }
            assertTrue("$typed -> $out", out is FactoryFlashOutcome.Refused)
        }
        assertTrue(writes(rig).isEmpty())
    }

    @Test
    fun wrongPhoneAndLockedBootloaderAreRefused() = runBlocking {
        val other = Rig(product = "shiba")
        other.connect()
        val img = (other.prepare(factoryZip()) as FactoryPrepareResult.Ok).image
        val (o1, p1) = other.runFlash("FLASH FACTORY husky") { other.controller.factoryFlash(img, FactoryDataMode.KEEP_DATA).getOrThrow() }
        assertTrue(o1 is FactoryFlashOutcome.Refused)
        assertEquals(null, p1)
        assertTrue(writes(other).isEmpty())

        val locked = Rig(unlocked = "no")
        locked.connect()
        val img2 = (locked.prepare(factoryZip()) as FactoryPrepareResult.Ok).image
        val (o2, _) = locked.runFlash("FLASH FACTORY husky") { locked.controller.factoryFlash(img2, FactoryDataMode.KEEP_DATA).getOrThrow() }
        assertTrue(o2 is FactoryFlashOutcome.Refused)
        assertTrue(writes(locked).isEmpty())
    }
}
