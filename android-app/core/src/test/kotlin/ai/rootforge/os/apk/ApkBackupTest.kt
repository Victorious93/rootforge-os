// Victorious Framework
package ai.rootforge.os.apk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkBackupTest {
    @Test
    fun pmPathLinesBecomeRemotePaths() {
        val out = """
            package:/data/app/~~Qm1x==/com.example.app-AbC==/base.apk
            package:/data/app/~~Qm1x==/com.example.app-AbC==/split_config.arm64_v8a.apk
            package:/data/app/~~Qm1x==/com.example.app-AbC==/split_config.en.apk
        """.trimIndent()
        assertEquals(3, ApkBackup.parsePmPath(out).size)
        assertTrue(ApkBackup.parsePmPath(out).all { it.endsWith(".apk") })
    }

    @Test
    fun oddPathsAreDropped() {
        val out = "package:/data/app/x/base.apk\npackage:relative/base.apk\npackage:/data/app/../etc/x.apk\npackage:/data/app/a b/base.apk\npackage:/data/app/x/base.apk;id\nError: no such package\n"
        assertEquals(listOf("/data/app/x/base.apk"), ApkBackup.parsePmPath(out))
        assertEquals(emptyList<String>(), ApkBackup.parsePmPath(""))
    }

    @Test
    fun libraryNamesAreThePackageAndTheSplit() {
        val parts = ApkBackup.parts("com.example.app", listOf("/d/base.apk", "/d/split_config.arm64_v8a.apk", "/d/split_config.en.apk"))
        assertEquals(listOf("com.example.app.apk", "com.example.app-split_config.arm64_v8a.apk", "com.example.app-split_config.en.apk"), parts.map { it.saveAs })
        assertEquals(listOf("com.example.app.apk"), ApkBackup.parts("com.example.app", listOf("/system/priv-app/Foo/Foo.apk")).map { it.saveAs })
    }

    @Test
    fun duplicateNamesGetANumber() {
        val parts = ApkBackup.parts("com.x", listOf("/a/split.apk", "/b/split.apk"))
        assertEquals(listOf("com.x-split.apk", "com.x-split-2.apk"), parts.map { it.saveAs })
    }

    @Test
    fun packageNamesAreChecked() {
        assertTrue(ApkBackup.isValidPackage("com.example.app"))
        assertFalse(ApkBackup.isValidPackage("com.example;rm -rf /"))
        assertEquals("pm path com.example.app", ApkBackup.pmPathCommand("com.example.app"))
        try { ApkBackup.pmPathCommand("x y"); throw AssertionError("must refuse") } catch (_: IllegalArgumentException) {}
    }
}
