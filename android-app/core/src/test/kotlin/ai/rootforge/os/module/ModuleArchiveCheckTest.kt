// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleArchiveCheckTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val prop = "id=example\nname=Example\nversion=v1\nversionCode=1\nauthor=Someone\ndescription=Test module\n"

    private fun zipBytes(files: Map<String, ByteArray>, method: Int = ZipEntry.DEFLATED): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in files) {
                val e = ZipEntry(name)
                if (method == ZipEntry.STORED) {
                    e.method = ZipEntry.STORED
                    e.size = data.size.toLong()
                    e.compressedSize = data.size.toLong()
                    e.crc = CRC32().also { it.update(data) }.value
                }
                zip.putNextEntry(e)
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun write(bytes: ByteArray, name: String = "m.zip"): File = tmp.newFile(name).also { it.writeBytes(bytes) }

    private fun module(vararg extra: Pair<String, String>): Map<String, ByteArray> =
        (listOf("module.prop" to prop) + extra).associate { it.first to it.second.toByteArray() }

    /** Offset of the central directory header for [name]. */
    private fun central(raw: ByteArray, name: String): Int {
        var i = 0
        while (i < raw.size - 46) {
            if (raw[i] == 0x50.toByte() && raw[i + 1] == 0x4b.toByte() && raw[i + 2] == 1.toByte() && raw[i + 3] == 2.toByte()) {
                val len = (raw[i + 28].toInt() and 0xFF) or ((raw[i + 29].toInt() and 0xFF) shl 8)
                if (String(raw, i + 46, len) == name) return i
            }
            i++
        }
        error("no central entry for $name")
    }

    private fun setUnixMode(raw: ByteArray, name: String, mode: Int) {
        val c = central(raw, name)
        raw[c + 5] = 3 // version made by: Unix
        val attr = mode.toLong() shl 16
        for (k in 0 until 4) raw[c + 38 + k] = ((attr ushr (8 * k)) and 0xFF).toByte()
    }

    private fun blockedBy(report: ModuleArchiveReport, needle: String) =
        assertTrue("expected a blocker containing '$needle', got ${report.blockers}", report.blockers.any { needle in it })

    @Test
    fun cleanModuleListsScriptsFeaturesAndDigest() {
        val bytes = zipBytes(module(
            "customize.sh" to "#!/system/bin/sh\n",
            "service.sh" to "echo hi\n",
            "system/bin/tool" to "x",
            "sepolicy.rule" to "allow a b c\n",
            "META-INF/com/google/android/update-binary" to "#!/sbin/sh\n",
        ))
        val report = ModuleArchiveCheck.inspect(write(bytes))
        assertEquals(emptyList<String>(), report.blockers)
        assertTrue(report.ok)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(sha, report.sha256)
        assertEquals("example", report.moduleProp["id"])
        assertEquals(listOf("META-INF/com/google/android/update-binary", "customize.sh", "service.sh"), report.runsAsRoot)
        assertTrue(report.features.contains("adds SELinux policy rules"))
        assertTrue(report.features.contains("overlays /system"))
        assertTrue(report.summaryLines().any { it.startsWith("Runs as root: META-INF") })
    }

    @Test
    fun unsafeNamesBlock() {
        for (name in listOf("../evil.sh", "a/../../x", "/etc/passwd", "C:/x", "a\\b", "a//b", "./module.prop", "bad\u0001name")) {
            val report = ModuleArchiveCheck.inspect(write(zipBytes(module(name to "x")), "n${name.hashCode()}.zip"))
            assertTrue("$name: ${report.blockers}", report.blockers.any { it.startsWith("'$name'") })
        }
    }

    @Test
    fun symlinksAndSpecialFilesBlock() {
        for ((label, mode) in listOf("link" to 0xA1FF, "fifo" to 0x11A4, "char" to 0x21A4)) {
            val raw = zipBytes(module("link" to "/system"))
            setUnixMode(raw, "link", mode)
            val report = ModuleArchiveCheck.inspect(write(raw, "$label.zip"))
            blockedBy(report, "'link'")
        }
        val raw = zipBytes(module("bin/su" to "x"))
        setUnixMode(raw, "bin/su", 0x8000 or 0x800 or 0x1ED)
        val report = ModuleArchiveCheck.inspect(write(raw, "suid.zip"))
        assertTrue(report.ok)
        assertTrue(report.warnings.any { "set-user-ID" in it })
    }

    @Test
    fun duplicateNamesBlockAndCaseCollisionsWarn() {
        val raw = zipBytes(module("service.sh" to "one", "servicf.sh" to "two"))
        // Rename the second entry in both headers to a duplicate of the first.
        val text = String(raw, Charsets.ISO_8859_1).replace("servicf.sh", "service.sh")
        blockedBy(ModuleArchiveCheck.inspect(write(text.toByteArray(Charsets.ISO_8859_1), "dup.zip")), "more than one entry")
        val report = ModuleArchiveCheck.inspect(write(zipBytes(module("Service.sh" to "a", "service.sh" to "b")), "case.zip"))
        assertTrue(report.ok)
        assertTrue(report.warnings.any { "letter case" in it })
    }

    @Test
    fun modulePropMustBeAtRootAndWellFormed() {
        blockedBy(ModuleArchiveCheck.inspect(write(zipBytes(mapOf("folder/module.prop" to prop.toByteArray())), "nested.zip")), "not at the archive root")
        blockedBy(ModuleArchiveCheck.inspect(write(zipBytes(mapOf("x.txt" to "x".toByteArray())), "none.zip")), "no module.prop")
        val cases = listOf(
            "name=x\n" to "no id",
            "id=../x\nversionCode=1\n" to "not a valid module id",
            "id=a\nversionCode=1.5\n" to "whole number",
            "id=a\nid=b\nversionCode=1\n" to "more than once",
            "id=a\nversionCode=1\nname=\u001b[2J\n" to "control character",
            "id=a\nversionCode=1\n" + "#".repeat(ModuleArchiveCheck.MAX_PROP_BYTES) to "64 KiB",
        )
        cases.forEachIndexed { i, (text, needle) ->
            blockedBy(ModuleArchiveCheck.inspect(write(zipBytes(mapOf("module.prop" to text.toByteArray())), "p$i.zip")), needle)
        }
        val notUtf8 = zipBytes(mapOf("module.prop" to byteArrayOf(0xFF.toByte(), 0xFE.toByte())))
        blockedBy(ModuleArchiveCheck.inspect(write(notUtf8, "bad8.zip")), "not UTF-8")
    }

    @Test
    fun warningsForCrlfMissingFieldsAndHttpUpdate() {
        val files = mapOf(
            "module.prop" to "id=a\r\nversionCode=1\r\nupdateJson=http://example.invalid/u.json\r\n".toByteArray(),
            "service.sh" to "echo\r\n".toByteArray(),
        )
        val report = ModuleArchiveCheck.inspect(write(zipBytes(files)))
        assertTrue(report.blockers.toString(), report.ok)
        val text = report.warnings.joinToString(" ")
        for (needle in listOf("CR (Windows) line endings", "no author", "updateJson", "'service.sh'")) {
            assertTrue("missing '$needle' in $text", needle in text)
        }
    }

    @Test
    fun encryptedAndUnsupportedCompressionBlock() {
        val raw = zipBytes(module("x" to "data"), ZipEntry.STORED)
        raw[central(raw, "x") + 8] = (raw[central(raw, "x") + 8].toInt() or 1).toByte()
        val report = ModuleArchiveCheck.inspect(write(raw, "enc.zip"))
        blockedBy(report, "'x': encrypted entry")
        val bz = zipBytes(module(), ZipEntry.STORED)
        val c = central(bz, "module.prop")
        bz[c + 10] = 12
        blockedBy(ModuleArchiveCheck.inspect(write(bz, "bz.zip")), "compression method 12")
    }

    @Test
    fun corruptOrNonZipFilesFail() {
        val raw = zipBytes(module("payload" to "A".repeat(4096)))
        val c = central(raw, "payload")
        val local = (raw[c + 42].toInt() and 0xFF) or ((raw[c + 43].toInt() and 0xFF) shl 8)
        raw[local + 30 + "payload".length + 5] = (raw[local + 30 + "payload".length + 5].toInt() xor 0xFF).toByte()
        expectFailure(write(raw, "crc.zip"))
        expectFailure(write("<html>not a zip</html>".toByteArray(), "page.zip"))
        expectFailure(tmp.newFolder("dir"))
    }

    @Test
    fun centralDirectoryAndLocalHeadersMustAgree() {
        val raw = zipBytes(module("aaaa.sh" to "x"))
        val c = central(raw, "aaaa.sh")
        "bbbb.sh".toByteArray().copyInto(raw, c + 46)
        expectFailure(write(raw, "mismatch.zip"))
    }

    @Test
    fun aModuleRootForgeBuildsPassesTheCheck() {
        val built = ModuleBuilder.build(ModuleSpec(id = "my_mod", name = "My Module", author = "Tester", description = "A test module"))
        val report = ModuleArchiveCheck.inspect(write(built.zip, built.fileName))
        assertEquals(emptyList<String>(), report.blockers)
        assertEquals(built.sha256, report.sha256)
        assertTrue(report.runsAsRoot.contains("customize.sh"))
    }

    @Test
    fun installPlanCarriesTheCheckSummary() {
        val report = ModuleArchiveCheck.inspect(write(zipBytes(module("service.sh" to "echo\n")), "plan.zip"))
        val plan = LocalModules.plan("/sdcard/plan.zip", "plan.zip", 10, report.sha256, ai.rootforge.os.root.RootManager.MAGISK, report)
        assertTrue(plan.approvalLines.any { it == "Runs as root: service.sh" })
        assertTrue(plan.dryRunLines.any { it.startsWith("Zip check passed") })
        assertFalse(plan.approvalLines.any { "cannot check" in it })
        val unchecked = LocalModules.plan("/sdcard/plan.zip", "plan.zip", 10, report.sha256, ai.rootforge.os.root.RootManager.MAGISK)
        assertTrue(unchecked.approvalLines.contains(LocalModules.ZIP_CHECK_PENDING))
        val blocked = ModuleArchiveCheck.inspect(write(zipBytes(module("../x" to "x")), "blocked.zip"))
        assertTrue(blocked.refusal("blocked.zip").startsWith("blocked.zip failed the module zip check: '../x'"))
    }

    private fun expectFailure(file: File) {
        try {
            ModuleArchiveCheck.inspect(file)
            fail("expected ModuleArchiveException for ${file.name}")
        } catch (e: ModuleArchiveException) {
            assertFalse(e.message.isNullOrBlank())
        }
    }
}
