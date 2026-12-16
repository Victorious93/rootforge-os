package ai.rootforge.os.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenRecordTest {
    @Test
    fun parsesOnlyWholeSecondsInRange() {
        assertEquals(30, ScreenRecord.parseSeconds(" 30 "))
        assertEquals(1, ScreenRecord.parseSeconds("1"))
        assertEquals(180, ScreenRecord.parseSeconds("180"))
        assertNull(ScreenRecord.parseSeconds("0"))
        assertNull(ScreenRecord.parseSeconds("181"))
        assertNull(ScreenRecord.parseSeconds("10; reboot"))
        assertNull(ScreenRecord.parseSeconds(""))
    }

    @Test
    fun commandIsFixedApartFromTheNumber() {
        assertEquals("screenrecord --time-limit 30 /sdcard/Download/rf-screenrecord.mp4", ScreenRecord.command(30))
    }

    @Test(expected = IllegalArgumentException::class)
    fun commandRefusesOutOfRange() {
        ScreenRecord.command(500)
    }

    @Test
    fun timeoutCoversTheRecording() {
        assertEquals(60_000L, ScreenRecord.timeoutMs(30))
        assertEquals("rf-screenrecord-42.mp4", ScreenRecord.libraryName(42))
    }
}
