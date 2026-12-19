package ai.rootforge.os.adbwifi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.rootforge.os.device.rosterKey
import ai.rootforge.os.usb.TargetMode

class WirelessAdbTest {
    @Test
    fun addressesAreHostAndPort() {
        assertTrue(WirelessAdb.isValidAddress("192.168.1.23:37155"))
        assertTrue(WirelessAdb.isValidAddress("pixel-7.local:5555"))
        assertFalse(WirelessAdb.isValidAddress("192.168.1.23"))
        assertFalse(WirelessAdb.isValidAddress("192.168.1.23:0"))
        assertFalse(WirelessAdb.isValidAddress("192.168.1.23:70000"))
        assertFalse(WirelessAdb.isValidAddress("999.1.1.1:5555"))
        assertFalse(WirelessAdb.isValidAddress("host;reboot:5555"))
        assertFalse(WirelessAdb.isValidAddress(":5555"))
    }

    @Test
    fun codesAreSixDigits() {
        assertTrue(WirelessAdb.isValidCode("482913"))
        assertFalse(WirelessAdb.isValidCode("48291"))
        assertFalse(WirelessAdb.isValidCode("48291a"))
    }

    @Test
    fun argsAreFixed() {
        assertEquals(listOf("pair", "10.0.0.5:41111", "123456"), WirelessAdb.pairArgs("10.0.0.5:41111", "123456"))
        assertEquals(listOf("connect", "10.0.0.5:5555"), WirelessAdb.connectArgs("10.0.0.5:5555"))
        assertEquals(listOf("disconnect", "10.0.0.5:5555"), WirelessAdb.disconnectArgs("10.0.0.5:5555"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun pairRefusesABadCode() {
        WirelessAdb.pairArgs("10.0.0.5:41111", "12")
    }

    @Test
    fun readsAdbReplies() {
        assertTrue(WirelessAdb.pairSucceeded("Successfully paired to 10.0.0.5:41111 [guid=adb-XYZ]"))
        assertFalse(WirelessAdb.pairSucceeded("Failed: Wrong password or connection was dropped."))
        assertTrue(WirelessAdb.connectSucceeded("connected to 10.0.0.5:5555"))
        assertTrue(WirelessAdb.connectSucceeded("already connected to 10.0.0.5:5555"))
        assertFalse(WirelessAdb.connectSucceeded("failed to connect to '10.0.0.5:5555': Connection refused"))
        assertFalse(WirelessAdb.connectSucceeded("cannot connect to 10.0.0.5:5555: No route to host"))
    }

    @Test
    fun theCodeNeverReachesTheLogLine() {
        assertFalse(WirelessAdb.maskedPairLine("10.0.0.5:41111").contains(Regex("\\d{6}")))
    }

    @Test
    fun wifiTargetIsKeyedByItsAddressAndNeverLooksLikeUsb() {
        val t = WirelessAdb.target("192.168.1.23:37155")
        assertEquals("192.168.1.23:37155", t.rosterKey())
        assertEquals(TargetMode.ADB, t.mode)
        assertTrue(t.hasPermission)
        assertTrue(t.isWifi)
        assertFalse(t.copy(deviceName = "/dev/bus/usb/001/004").isWifi)
        assertEquals("192.168.1.23" to 37155, WirelessAdb.hostAndPort("192.168.1.23:37155"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun wifiTargetRefusesABadAddress() {
        WirelessAdb.target("192.168.1.23")
    }
}
