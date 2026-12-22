// Victorious Framework
package ai.rootforge.os.forward

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortForwardTest {
    @Test
    fun endpointsAreChecked() {
        assertTrue(PortForward.isValidEndpoint("tcp:8080", phoneSide = false))
        assertFalse(PortForward.isValidEndpoint("tcp:0", phoneSide = false))
        assertFalse(PortForward.isValidEndpoint("tcp:70000", phoneSide = true))
        assertTrue(PortForward.isValidEndpoint("localabstract:chrome_devtools_remote", phoneSide = true))
        assertFalse(PortForward.isValidEndpoint("localabstract:chrome_devtools_remote", phoneSide = false))
        assertFalse(PortForward.isValidEndpoint("tcp:80;rm", phoneSide = true))
        assertEquals("tcp:5000", PortForward.endpoint(" 5000 "))
        assertEquals("localabstract:x", PortForward.endpoint("localabstract:x"))
    }

    @Test
    fun forwardAndReverseArgs() {
        assertEquals(listOf("forward", "tcp:9222", "localabstract:chrome_devtools_remote"), PortForward.addArgs(false, "tcp:9222", "localabstract:chrome_devtools_remote"))
        assertEquals(listOf("reverse", "tcp:8081", "tcp:8081"), PortForward.addArgs(true, "tcp:8081", "tcp:8081"))
        try { PortForward.addArgs(false, "localabstract:x", "tcp:1"); throw AssertionError("computer side must be tcp") } catch (_: IllegalArgumentException) {}
        assertEquals(listOf("forward", "--remove", "tcp:9222"), PortForward.removeArgs(ForwardRule(false, "tcp:9222", "tcp:9222")))
    }

    @Test
    fun listsAreParsedAndForwardIsFilteredBySerial() {
        val fwd = "ABC123 tcp:9222 localabstract:chrome_devtools_remote\nOTHER tcp:5000 tcp:5000\n"
        assertEquals(listOf(ForwardRule(false, "tcp:9222", "localabstract:chrome_devtools_remote")), PortForward.parseList(fwd, false, "ABC123"))
        val rev = "UsbFfs tcp:8081 tcp:8081\n"
        assertEquals(listOf(ForwardRule(true, "tcp:8081", "tcp:8081")), PortForward.parseList(rev, true, "ABC123"))
        assertEquals(emptyList<ForwardRule>(), PortForward.parseList("", false, "ABC123"))
    }
}
