// Victorious Framework
package ai.rootforge.os.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteFilesTest {
    private val listing = """
        total 64
        drwxrwx--x  6 root sdcard_rw 3452 2026-12-19 10:00 .
        drwx--x--x  4 root sdcard_rw 3452 2026-12-01 09:12 ..
        drwxrwx--x  2 u0_a1 sdcard_rw 3452 2026-12-18 22:41 Download
        -rw-rw----  1 u0_a1 sdcard_rw 1048576 2026-12-19 09:58 my photo.jpg
        lrwxrwxrwx  1 root root 21 2026-01-01 00:00 sdcard -> /storage/self/primary
        crw-rw-rw-  1 root root 1, 3 2026-12-19 08:00 null
        -rw-rw---- 1 u0_a1 sdcard_rw 12 2026-12-19 09:00 a.txt
        ls: /sdcard/secret: Permission denied
    """.trimIndent()

    @Test
    fun lsLaIsParsedAndSortedDirectoriesFirst() {
        val e = RemoteFiles.parse(listing)
        assertEquals(listOf("Download", "a.txt", "my photo.jpg", "null", "sdcard"), e.map { it.name })
        val photo = e.first { it.name == "my photo.jpg" }
        assertEquals(1048576L, photo.size)
        assertTrue(photo.isFile)
        assertEquals("2026-12-19 09:58", photo.modified)
        assertTrue(e.first { it.name == "Download" }.isDirectory)
        val link = e.first { it.name == "sdcard" }
        assertTrue(link.isLink)
        assertFalse(link.isFile)
        assertNull(e.first { it.name == "null" }.size)
    }

    @Test
    fun pathsAreQuotedForTheShell() {
        assertEquals("ls -la '/sdcard/it'\\''s here'", RemoteFiles.listCommand("/sdcard/it's here"))
        assertFalse(RemoteFiles.isValidPath("sdcard"))
        assertFalse(RemoteFiles.isValidPath("/sdcard/a\nb"))
        try { RemoteFiles.listCommand("relative"); throw AssertionError("must refuse") } catch (_: IllegalArgumentException) {}
    }

    @Test
    fun parentAndChildPaths() {
        assertEquals("/sdcard/Download", RemoteFiles.child("/sdcard", "Download"))
        assertEquals("/sdcard/Download", RemoteFiles.child("/sdcard/", "Download"))
        assertEquals("/sdcard", RemoteFiles.parent("/sdcard/Download/"))
        assertEquals("/", RemoteFiles.parent("/sdcard"))
        assertNull(RemoteFiles.parent("/"))
    }

    @Test
    fun saveNamesAreLibrarySafe() {
        assertEquals("my_photo.jpg", RemoteFiles.saveName("my photo.jpg"))
        assertEquals("bashrc", RemoteFiles.saveName(".bashrc"))
        assertEquals("file", RemoteFiles.saveName("..."))
    }
}
