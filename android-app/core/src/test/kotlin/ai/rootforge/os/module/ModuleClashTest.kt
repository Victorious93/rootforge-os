// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleClashTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val listing = """
        on busybox/system/xbin/busybox
        on busybox/system/xbin/ls
        off fonts/system/fonts/Roboto.ttf
        on debloat/system/app/YouTube/.replace
        on other/system/etc/hosts
        on bad/../system/bin/x
        garbage line
        on same/system/bin/tool
    """.trimIndent()

    @Test
    fun parsesOnlyWellFormedSystemPaths() {
        val parsed = ModuleClash.parseFiles(listing)
        assertEquals(setOf("busybox", "fonts", "debloat", "other", "same"), parsed.keys)
        assertEquals(false, parsed.getValue("fonts").enabled)
        assertEquals(setOf("system/xbin/busybox", "system/xbin/ls"), parsed.getValue("busybox").paths)
    }

    @Test
    fun findsSameFilesAndReplacedDirectoriesAndSkipsTheSameModule() {
        val installed = ModuleClash.parseFiles(listing)
        val zip = listOf(
            "module.prop", "service.sh", "system/xbin/ls", "system/fonts/Roboto.ttf",
            "system/app/YouTube/YouTube.apk", "system/bin/tool", "system/etc/new.conf",
        )
        val hits = ModuleClash.find("same", zip, installed)
        assertEquals(listOf("busybox", "debloat", "fonts"), hits.map { it.moduleId })
        assertEquals(listOf("system/xbin/ls"), hits[0].examples)
        assertEquals(listOf("system/app/YouTube/YouTube.apk"), hits[1].examples)
        assertTrue(hits[2].line().contains("(disabled)"))

        val replacing = ModuleClash.find("x", listOf("system/etc/.replace"), installed)
        assertEquals("other", replacing.single().moduleId)
        assertEquals(emptyList<ModuleClashHit>(), ModuleClash.find("x", listOf("module.prop", "customize.sh"), installed))
    }

    @Test
    fun archiveReportCarriesFileNames() {
        val f = File(tmp.root, "m.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("module.prop")); z.write("id=m\nversionCode=1\n".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("system/")); z.closeEntry()
            z.putNextEntry(ZipEntry("system/bin/x")); z.write("x".toByteArray()); z.closeEntry()
        }
        assertEquals(listOf("module.prop", "system/bin/x"), ModuleArchiveCheck.inspect(f).files)
    }

    @Test
    fun approvalLinesGetTheClashResultAfterTheCommand() {
        val plan = LocalModules.plan("/data/user/0/x/files/library/m.zip", "m.zip", 10, "ab".repeat(32), ai.rootforge.os.root.RootManager.MAGISK)
        val hit = ModuleClashHit("busybox", true, 1, listOf("system/xbin/ls"))
        val lines = ModuleClash.withClashes(plan.approvalLines, listOf(hit))
        val cmd = lines.indexOfFirst { it.startsWith("Command: ") }
        assertEquals(hit.line(), lines[cmd + 1])
        assertEquals(ModuleClash.NOTE, lines[cmd + 2])
        assertEquals(plan.approvalLines.size + 2, lines.size)
        assertTrue(ModuleClash.NOT_CHECKED in ModuleClash.withClashes(plan.approvalLines, null))
        assertTrue(ModuleClash.NONE in ModuleClash.withClashes(plan.approvalLines, emptyList()))
        assertTrue(ModuleClash.DRY_RUN_NOTE in plan.dryRunLines)
    }

    @Test
    fun usbTargetLinesAndListingResult() {
        val lines = listOf("Module zip: m.zip", "SHA-256: x", "Installed through: Magisk", "Runs as root: service.sh")
        val hit = ModuleClashHit("busybox", true, 1, listOf("system/xbin/ls"))
        assertEquals(hit.line(), ModuleClash.withClashes(lines, listOf(hit))[3])
        assertEquals(ModuleClash.NONE, ModuleClash.withClashes(listOf("a"), emptyList())[1])

        val f = File(tmp.root, "z.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("module.prop")); z.write("id=busybox\nversionCode=2\n".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("system/xbin/ls")); z.write("x".toByteArray()); z.closeEntry()
        }
        val check = ModuleArchiveCheck.inspect(f)
        val out = "on busybox/system/xbin/ls\non toybox/system/xbin/ls\n"
        assertEquals(listOf("toybox"), ModuleClash.fromListing(check, out, 0)!!.map { it.moduleId })
        assertEquals(null, ModuleClash.fromListing(check, out, 1))
        assertEquals(null, ModuleClash.fromListing(check, out, null))
        assertTrue(ModuleClash.ADB_SHELL_COMMAND.startsWith("su -c '"))
    }

    @Test
    fun moduleWaitingForRebootReplacesItsOldCopyAndIsChecked() {
        val out = """
            on toybox/system/bin/old
            new toybox/system/bin/new
            new fresh/system/etc/rootforge-clash-test.txt
        """.trimIndent()
        val parsed = ModuleClash.parseFiles(out)
        assertEquals(setOf("system/bin/new"), parsed.getValue("toybox").paths)
        assertTrue(parsed.getValue("fresh").pending)
        val hit = ModuleClash.find("b", listOf("system/etc/rootforge-clash-test.txt", "system/bin/old"), parsed).single()
        assertEquals("fresh", hit.moduleId)
        assertTrue(hit.line().contains("(installed, waiting for a reboot)"))
    }
}
