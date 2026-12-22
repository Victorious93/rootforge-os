package ai.rootforge.os.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkCheckupTest {
    private val online = """
        ##IP
        1: lo    inet 127.0.0.1/8 scope host lo\       valid_lft forever preferred_lft forever
        1: lo    inet6 ::1/128 scope host \       valid_lft forever preferred_lft forever
        30: wlan0    inet 192.168.1.23/24 brd 192.168.1.255 scope global wlan0\       valid_lft forever preferred_lft forever
        30: wlan0    inet6 fe80::1c2d:3eff:fe4f:5a6b/64 scope link \       valid_lft forever preferred_lft forever
        30: wlan0    inet6 2001:db8::23/64 scope global dynamic \       valid_lft 86000sec preferred_lft 14000sec
        12: rmnet_data0@rmnet_ipa0    inet 10.44.1.9/30 scope global rmnet_data0\       valid_lft forever preferred_lft forever
        ##WIFI
            mWifiInfo SSID: "Home Net 5G", BSSID: aa:bb:cc:dd:ee:ff, MAC: 02:00:00:00:00:00, IP: /192.168.1.23, Security type: 2, Supplicant state: COMPLETED, Wi-Fi standard: 11ax, RSSI: -52, Link speed: 866Mbps, Tx Link speed: 866Mbps, Max Supported Tx Link speed: 1201Mbps, Rx Link speed: 780Mbps, Frequency: 5180MHz, Net ID: 3
        ##PING
        --- 1.1.1.1 ping statistics ---
        3 packets transmitted, 3 received, 0% packet loss, time 2003ms
        rtt min/avg/max/mdev = 11.204/14.551/19.830/3.700 ms
        ##DNS
        PING dns.google (8.8.8.8) 56(84) bytes of data.
        64 bytes from dns.google (8.8.8.8): icmp_seq=1 ttl=117 time=15.2 ms
    """.trimIndent()

    @Test
    fun readsAddressesWifiPingAndLookup() {
        val r = NetworkCheckup.parse(online)
        assertEquals(
            listOf("wlan0 IPv4 192.168.1.23", "wlan0 IPv6 fe80::1c2d:3eff:fe4f:5a6b", "wlan0 IPv6 2001:db8::23", "rmnet_data0 IPv4 10.44.1.9"),
            r.addresses.map { "${it.name} ${it.family} ${it.address}" },
        )
        val w = r.wifi!!
        assertEquals("Home Net 5G", w.ssid)
        assertEquals(-52, w.rssiDbm)
        assertEquals("excellent", w.signal)
        assertEquals(866, w.linkMbps)
        assertEquals("5 GHz", w.band)
        assertEquals("11ax", w.standard)
        assertEquals(PingResult(3, 3, 14.551), r.internet)
        assertEquals(true, r.nameLookup)
        assertTrue(r.warnings().isEmpty())
        val rows = r.rows()
        // The link-local address and the router's hardware address are not shown.
        assertFalse(rows.any { "fe80:" in it.second || "aa:bb:cc" in it.second })
        assertTrue(rows.contains("Internet (ping 1.1.1.1)" to "reachable, 3/3 replies, 15 ms average"))
    }

    @Test
    fun offlinePhoneWarns() {
        val out = """
            ##IP
            1: lo    inet 127.0.0.1/8 scope host lo
            ##WIFI
                mWifiInfo SSID: <unknown ssid>, BSSID: <none>, MAC: 02:00:00:00:00:00, Supplicant state: DISCONNECTED, RSSI: -127, Link speed: -1Mbps, Frequency: -1MHz
            ##PING
            connect: Network is unreachable
            ##DNS
            ping: unknown host dns.google
        """.trimIndent()
        val r = NetworkCheckup.parse(out)
        assertTrue(r.addresses.isEmpty())
        assertNull(r.wifi)
        assertEquals(false, r.internet!!.ok)
        assertEquals(false, r.nameLookup)
        assertTrue(r.rows().contains("Addresses" to "none (no network connected)"))
        assertEquals(1, r.warnings().size)
    }

    @Test
    fun dnsProblemAndWeakSignalAreNamed() {
        val out = online.replace("RSSI: -52", "RSSI: -81").substringBefore("##DNS") + "##DNS\nping: unknown host dns.google\n"
        val r = NetworkCheckup.parse(out)
        assertEquals("weak", r.wifi!!.signal)
        assertEquals(2, r.warnings().size)
        assertTrue(r.warnings().any { "DNS" in it })
    }
}
