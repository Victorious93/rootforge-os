// Victorious Framework
package ai.rootforge.os.apk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SplitInstallTest {
    private val library = listOf(
        "com.example.app.apk",
        "com.example.app-split_config.en.apk",
        "com.example.app-split_config.arm64_v8a.apk",
        "com.example.app-old.apk",
        "com.example.application.apk",
        "com.example.application-split_config.en.apk",
        "notes.txt",
    )

    @Test
    fun splitsAreFoundByTheBackupNames() {
        assertEquals(
            listOf("com.example.app-split_config.arm64_v8a.apk", "com.example.app-split_config.en.apk"),
            SplitInstall.splitsFor("com.example.app.apk", library),
        )
        assertEquals(listOf("com.example.application-split_config.en.apk"), SplitInstall.splitsFor("com.example.application.apk", library))
        assertEquals(emptyList<String>(), SplitInstall.splitsFor("other.apk", library))
        assertEquals(emptyList<String>(), SplitInstall.splitsFor("com.example.app-split_config.en.apk", library))
    }

    @Test
    fun aDotInTheNameIsNotAWildcard() {
        assertEquals(emptyList<String>(), SplitInstall.splitsFor("a.b.apk", listOf("aXb-split_config.en.apk")))
    }

    @Test
    fun sessionIdIsReadFromPmOutput() {
        assertEquals(1234, SplitInstall.parseSession("Success: created install session [1234]\n"))
        assertNull(SplitInstall.parseSession("Error: something [12]"))
        assertNull(SplitInstall.parseSession(""))
    }

    @Test
    fun commandsAreBuiltAndCheckThePath() {
        assertEquals("pm install-create -r -S 300", SplitInstall.createCommand(300))
        assertEquals("pm install-write -S 100 7 0_part.apk '/data/local/tmp/rf-1-0.apk'", SplitInstall.writeCommand(7, 0, 100, "/data/local/tmp/rf-1-0.apk"))
        assertEquals("pm install-commit 7", SplitInstall.commitCommand(7))
        try { SplitInstall.writeCommand(7, 0, 100, "/sdcard/x.apk; rm -rf /"); throw AssertionError("must refuse") } catch (_: IllegalArgumentException) {}
    }
}
