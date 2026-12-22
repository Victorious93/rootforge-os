// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

/** What a phone's Wireless debugging advertises on the local network. */
enum class WirelessServiceKind(val label: String) {
    /** Shown only while "Pair device with pairing code" is open on the phone. */
    PAIRING("Pairing"),

    /** The address to connect to once paired. */
    CONNECT("Connect"),
}

/**
 * One advertised service. [name] is adbd's instance name, which carries the phone's serial;
 * it is used only to tell phones apart and is never shown or logged.
 */
data class WirelessService(val name: String, val kind: WirelessServiceKind, val address: String)

/**
 * Finding Wireless debugging phones without typing an address. Android 11+ adbd advertises
 * `_adb-tls-pairing._tcp` while its pairing dialog is open and `_adb-tls-connect._tcp` while
 * Wireless debugging is on (AOSP adb `adb_mdns.h`). The phone app looks with Android's
 * NsdManager; the desktop app reads `adb mdns services`.
 */
object WirelessDiscovery {
    const val PAIRING_TYPE = "_adb-tls-pairing._tcp"
    const val CONNECT_TYPE = "_adb-tls-connect._tcp"

    /** Accepts the forms seen in practice: with or without leading/trailing dots or a `.local` suffix. */
    fun kindOf(serviceType: String): WirelessServiceKind? {
        val t = serviceType.trim().trim('.').removeSuffix(".local").trim('.').lowercase()
        return when (t) {
            PAIRING_TYPE -> WirelessServiceKind.PAIRING
            CONNECT_TYPE -> WirelessServiceKind.CONNECT
            else -> null
        }
    }

    /**
     * Parses `adb mdns services`: a header line, then one `name<TAB>type<TAB>host:port` line
     * per service. Lines for other services, or with an address RootForge cannot use (IPv6),
     * are skipped.
     */
    fun parseAdbMdnsServices(output: String): List<WirelessService> = output.lineSequence()
        .map { it.trim() }
        .mapNotNull { line ->
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 3) return@mapNotNull null
            val kind = kindOf(parts[1]) ?: return@mapNotNull null
            val address = parts[2]
            if (!WirelessAdb.isValidAddress(address)) return@mapNotNull null
            WirelessService(parts[0], kind, address)
        }
        .toList()
        .let(::sorted)

    /** Adds or replaces [found] (the same phone and kind keeps one entry, with its newest address). */
    fun merge(current: List<WirelessService>, found: WirelessService): List<WirelessService> {
        if (!WirelessAdb.isValidAddress(found.address)) return current
        return sorted(current.filterNot { it.name == found.name && it.kind == found.kind } + found)
    }

    /** Pairing first (that dialog times out), then by address. */
    fun sorted(list: List<WirelessService>): List<WirelessService> =
        list.distinctBy { it.name to it.kind }.sortedWith(compareBy({ it.kind != WirelessServiceKind.PAIRING }, { it.address }))
}
