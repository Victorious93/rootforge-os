// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.network

/** One address on one of the phone's network interfaces. */
data class InterfaceAddress(val name: String, val family: String, val address: String)

/** The phone's current Wi-Fi connection as `dumpsys wifi` reports it. BSSID and MAC are left out on purpose. */
data class WifiLink(
    val ssid: String?,
    val rssiDbm: Int?,
    val linkMbps: Int?,
    val frequencyMhz: Int?,
    val standard: String?,
    val state: String?,
) {
    val band: String?
        get() = frequencyMhz?.let {
            when (it) {
                in 2400..2500 -> "2.4 GHz"
                in 4900..5900 -> "5 GHz"
                in 5925..7125 -> "6 GHz"
                else -> null
            }
        }

    val signal: String?
        get() = rssiDbm?.let {
            when {
                it >= -55 -> "excellent"
                it >= -67 -> "good"
                it >= -75 -> "fair"
                else -> "weak"
            }
        }
}

/** A ping run: how many replies came back and the average round trip. */
data class PingResult(val sent: Int, val received: Int, val avgMs: Double?) {
    val ok: Boolean get() = received > 0
}

data class NetworkReport(
    val addresses: List<InterfaceAddress>,
    val wifi: WifiLink?,
    val internet: PingResult?,
    val nameLookup: Boolean?,
) {
    fun rows(): List<Pair<String, String>> = buildList {
        val shown = addresses.filterNot { it.address.startsWith("fe80:") }
        if (shown.isEmpty()) add("Addresses" to "none (no network connected)")
        for (a in shown) add("${a.name} (${a.family})" to a.address)
        wifi?.let { w ->
            w.ssid?.let { add("Wi-Fi network" to it) }
            w.rssiDbm?.let { add("Signal" to "$it dBm (${w.signal})") }
            w.linkMbps?.let { add("Link speed" to "$it Mbps") }
            listOfNotNull(w.band, w.frequencyMhz?.let { "$it MHz" }, w.standard).takeIf { it.isNotEmpty() }
                ?.let { add("Band" to it.joinToString(" · ")) }
        }
        internet?.let {
            add("Internet (ping 1.1.1.1)" to if (it.ok) "reachable, ${it.received}/${it.sent} replies" + (it.avgMs?.let { ms -> ", ${"%.0f".format(ms)} ms average" } ?: "") else "no reply")
        }
        nameLookup?.let { add("Name lookup (dns.google)" to if (it) "works" else "failed") }
    }

    fun warnings(): List<String> = buildList {
        if (internet != null && !internet.ok) add("The phone got no reply from the internet. Check Wi-Fi or mobile data before downloading anything on it.")
        if (internet?.ok == true && nameLookup == false) add("The internet answers but names do not resolve: a DNS problem, often a Private DNS setting or a network that blocks it.")
        if (wifi?.rssiDbm != null && wifi.rssiDbm < -75) add("Wi-Fi signal is weak. Wireless debugging may drop; move closer or use USB.")
    }
}

/**
 * One read-only command for the ADB screen's network check-up: addresses, the Wi-Fi line of `dumpsys wifi`, three
 * pings to 1.1.1.1 (no name lookup needed) and one to dns.google (needs one). Parsed from marker lines.
 */
object NetworkCheckup {
    const val COMMAND = "echo '##IP'; ip -o addr show 2>&1; " +
        "echo '##WIFI'; dumpsys wifi 2>/dev/null | grep -m1 'mWifiInfo'; " +
        "echo '##PING'; ping -c 3 -W 2 1.1.1.1 2>&1 | tail -3; " +
        "echo '##DNS'; ping -c 1 -W 2 dns.google 2>&1 | head -3"

    private val ADDR = Regex("""^\d+:\s+(\S+)\s+(inet6?)\s+([0-9a-fA-F.:]+)(?:/\d+)?""")
    private val RECEIVED = Regex("""(\d+) packets transmitted, (\d+) (?:packets )?received""")
    private val RTT = Regex("""=\s*[\d.]+/([\d.]+)/""")

    fun parse(output: String): NetworkReport {
        val sections = mutableMapOf<String, MutableList<String>>()
        var current: String? = null
        for (line in output.lines()) {
            val t = line.trim()
            if (t.startsWith("##") && t.length in 3..8) { current = t.removePrefix("##"); sections[current] = mutableListOf(); continue }
            current?.let { sections.getValue(it) += t }
        }
        val addresses = sections["IP"].orEmpty().mapNotNull { l ->
            ADDR.find(l)?.let { m ->
                val name = m.groupValues[1].substringBefore('@')
                if (name == "lo") null
                else InterfaceAddress(name, if (m.groupValues[2] == "inet") "IPv4" else "IPv6", m.groupValues[3])
            }
        }
        val wifi = sections["WIFI"].orEmpty().firstOrNull { "mWifiInfo" in it }?.let(::parseWifi)
        val ping = sections["PING"]?.let(::parsePing)
        val dns = sections["DNS"]?.let { lines ->
            val text = lines.joinToString("\n")
            when {
                text.isBlank() -> null
                "unknown host" in text.lowercase() || "bad address" in text.lowercase() -> false
                Regex("""^PING \S+ \(""").containsMatchIn(text) -> true
                else -> false
            }
        }
        return NetworkReport(addresses, wifi, ping, dns)
    }

    private fun parsePing(lines: List<String>): PingResult? {
        val text = lines.joinToString("\n")
        val m = RECEIVED.find(text) ?: return if (text.isBlank()) null else PingResult(0, 0, null)
        return PingResult(m.groupValues[1].toInt(), m.groupValues[2].toInt(), RTT.find(text)?.groupValues?.get(1)?.toDoubleOrNull())
    }

    internal fun parseWifi(line: String): WifiLink? {
        fun field(name: String): String? = Regex("""\b${Regex.escape(name)}:\s*([^,]*)""").find(line)?.groupValues?.get(1)?.trim()
        val state = field("Supplicant state")
        val ssid = field("SSID")?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
        val link = WifiLink(
            ssid = ssid,
            rssiDbm = field("RSSI")?.toIntOrNull()?.takeIf { it in -126..0 && it != -127 },
            linkMbps = field("Link speed")?.removeSuffix("Mbps")?.trim()?.toIntOrNull()?.takeIf { it > 0 },
            frequencyMhz = field("Frequency")?.removeSuffix("MHz")?.trim()?.toIntOrNull()?.takeIf { it > 0 },
            standard = field("Wi-Fi standard")?.takeIf { it.isNotEmpty() && it != "0" },
            state = state,
        )
        return link.takeIf { state?.uppercase() == "COMPLETED" || ssid != null }
    }
}
