package ai.rootforge.os.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteInputTest {
    @Test
    fun keysUseAndroidKeycodes() {
        assertEquals("input keyevent KEYCODE_HOME", RemoteKey.HOME.command)
        assertEquals("input keyevent KEYCODE_APP_SWITCH", RemoteKey.RECENTS.command)
        assertEquals(RemoteKey.entries.size, RemoteKey.entries.map { it.keycode }.toSet().size)
    }

    @Test
    fun textIsQuotedWithSpacesAsPercentS() {
        assertEquals("input text 'hello%sworld'", RemoteText.command("hello world"))
        // Shell characters stay literal inside single quotes.
        assertEquals("input text 'a;b&c\$(id)|d`e`'", RemoteText.command("a;b&c\$(id)|d`e`"))
    }

    @Test
    fun textThatCannotBeTypedSendsNothing() {
        for (bad in listOf("", "it's", "100%", "café", "line\nbreak", "tab\t", "x".repeat(RemoteText.MAX_CHARS + 1))) {
            assertNotNull(bad, RemoteText.problem(bad))
            assertNull(bad, RemoteText.command(bad))
        }
        assertNull(RemoteText.problem("x".repeat(RemoteText.MAX_CHARS)))
    }
}
