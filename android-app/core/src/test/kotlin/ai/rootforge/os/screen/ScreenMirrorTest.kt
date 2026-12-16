package ai.rootforge.os.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMirrorTest {
    @Test
    fun argsPinTheSerial() {
        assertEquals(
            listOf("--serial", "ABC123", "--max-size", "1280", "--window-title", "RootForge mirror"),
            ScreenMirror.args("ABC123"),
        )
        assertEquals("192.168.1.5:5555", ScreenMirror.args("192.168.1.5:5555")[1])
    }

    @Test
    fun serialsWithShellTextAreRefused() {
        assertFalse(ScreenMirror.isValidSerial("abc; rm -rf /"))
        assertFalse(ScreenMirror.isValidSerial(""))
        assertTrue(ScreenMirror.isValidSerial("emulator-5554"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun badSerialThrows() {
        ScreenMirror.args("a b")
    }

    @Test
    fun hintsNameTheOfficialReleases() {
        listOf(true to false, false to true, false to false).forEach { (w, m) ->
            assertTrue(ScreenMirror.installHint(w, m).contains(ScreenMirror.RELEASES_PAGE))
        }
    }
}
