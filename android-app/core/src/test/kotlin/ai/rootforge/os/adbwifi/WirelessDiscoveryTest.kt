// Victorious Framework
package ai.rootforge.os.adbwifi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WirelessDiscoveryTest {
    @Test
    fun serviceTypesAreRecognisedInTheFormsSeenInPractice() {
        assertEquals(WirelessServiceKind.PAIRING, WirelessDiscovery.kindOf("_adb-tls-pairing._tcp"))
        assertEquals(WirelessServiceKind.PAIRING, WirelessDiscovery.kindOf("._adb-tls-pairing._tcp"))
        assertEquals(WirelessServiceKind.CONNECT, WirelessDiscovery.kindOf("_adb-tls-connect._tcp."))
        assertEquals(WirelessServiceKind.CONNECT, WirelessDiscovery.kindOf("_adb-tls-connect._tcp.local."))
        assertNull(WirelessDiscovery.kindOf("_adb._tcp"))
        assertNull(WirelessDiscovery.kindOf("_http._tcp"))
    }

    @Test
    fun adbMdnsServicesOutputIsParsedAndSorted() {
        val out = """
            List of discovered mdns services
            adb-1A2B3C4D-AbCdEf	_adb-tls-connect._tcp	192.168.1.23:37155
            adb-1A2B3C4D-AbCdEf	_adb-tls-pairing._tcp	192.168.1.23:41231
            adb-9Z9Z9Z9Z-QwErTy	_adb-tls-connect._tcp.	192.168.1.40:40011
            adb-OLD	_adb._tcp	192.168.1.50:5555
            adb-V6	_adb-tls-connect._tcp	[fe80::1]:5555
        """.trimIndent()
        val found = WirelessDiscovery.parseAdbMdnsServices(out)
        assertEquals(
            listOf(
                WirelessService("adb-1A2B3C4D-AbCdEf", WirelessServiceKind.PAIRING, "192.168.1.23:41231"),
                WirelessService("adb-1A2B3C4D-AbCdEf", WirelessServiceKind.CONNECT, "192.168.1.23:37155"),
                WirelessService("adb-9Z9Z9Z9Z-QwErTy", WirelessServiceKind.CONNECT, "192.168.1.40:40011"),
            ),
            found,
        )
    }

    @Test
    fun noServicesGivesAnEmptyList() {
        assertEquals(emptyList<WirelessService>(), WirelessDiscovery.parseAdbMdnsServices("List of discovered mdns services\n"))
        assertEquals(emptyList<WirelessService>(), WirelessDiscovery.parseAdbMdnsServices(""))
    }

    @Test
    fun mergeKeepsOneEntryPerPhoneAndKindWithTheNewestAddress() {
        val a = WirelessService("adb-A", WirelessServiceKind.CONNECT, "10.0.0.5:40000")
        val b = WirelessService("adb-A", WirelessServiceKind.CONNECT, "10.0.0.5:40123")
        val p = WirelessService("adb-A", WirelessServiceKind.PAIRING, "10.0.0.5:39000")
        var list = WirelessDiscovery.merge(emptyList(), a)
        list = WirelessDiscovery.merge(list, b)
        list = WirelessDiscovery.merge(list, p)
        assertEquals(listOf(p, b), list)
        assertEquals(list, WirelessDiscovery.merge(list, WirelessService("adb-B", WirelessServiceKind.CONNECT, "not-an-address")))
    }
}
