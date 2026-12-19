// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode

/**
 * Android 11+ Wireless debugging from the desktop client, through the host's own
 * `adb pair` and `adb connect`. The six-digit pairing code is shown on the phone
 * (Developer options > Wireless debugging > Pair device with pairing code) and is
 * masked in RootForge's log.
 */
object WirelessAdb {
    private val IPV4 = Regex("^(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)$")
    private val HOSTNAME = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$")
    private val CODE = Regex("^\\d{6}$")

    /** `host:port`, IPv4 or a host name, port 1..65535. */
    fun isValidAddress(address: String): Boolean {
        val i = address.lastIndexOf(':')
        if (i <= 0 || i == address.lastIndex) return false
        val host = address.substring(0, i)
        val port = address.substring(i + 1).toIntOrNull() ?: return false
        if (port !in 1..65535) return false
        // All digits and dots must be a real IPv4 address; anything else must look like a host name.
        return if (host.all { it.isDigit() || it == '.' }) IPV4.matches(host) else HOSTNAME.matches(host)
    }

    fun isValidCode(code: String): Boolean = CODE.matches(code)

    fun pairArgs(address: String, code: String): List<String> {
        require(isValidAddress(address)) { "Not host:port" }
        require(isValidCode(code)) { "The pairing code is six digits" }
        return listOf("pair", address, code)
    }

    fun connectArgs(address: String): List<String> {
        require(isValidAddress(address)) { "Not host:port" }
        return listOf("connect", address)
    }

    fun disconnectArgs(address: String): List<String> {
        require(isValidAddress(address)) { "Not host:port" }
        return listOf("disconnect", address)
    }

    /** `adb pair` prints "Successfully paired to ..." on success. */
    fun pairSucceeded(output: String): Boolean = output.contains("Successfully paired", ignoreCase = true)

    /** `adb connect` prints "connected to ..." or "already connected to ..."; "failed" or "cannot" otherwise. */
    fun connectSucceeded(output: String): Boolean {
        val o = output.lowercase()
        return (o.contains("connected to") && !o.contains("failed") && !o.contains("cannot") && !o.contains("unable"))
    }

    /** Device names of phones connected over Wi-Fi start with this, so they are never treated as USB devices. */
    const val WIFI_DEVICE_PREFIX = "wifi:"

    /**
     * The roster entry for a phone connected over Wi-Fi from the phone app. Its key is the
     * address, the serial adb itself gives a Wireless debugging connection.
     */
    fun target(address: String): AttachedTarget {
        require(isValidAddress(address)) { "Not host:port" }
        return AttachedTarget(
            deviceName = WIFI_DEVICE_PREFIX + address,
            vendorId = 0,
            productId = 0,
            mode = TargetMode.ADB,
            interfaceId = null,
            hasPermission = true,
            serial = address,
            product = "Wi-Fi $address",
            manufacturer = null,
        )
    }

    /** Splits a checked `host:port` into its parts. */
    fun hostAndPort(address: String): Pair<String, Int> {
        require(isValidAddress(address)) { "Not host:port" }
        val i = address.lastIndexOf(':')
        return address.substring(0, i) to address.substring(i + 1).toInt()
    }

    /** The log line for a pair command, with the code hidden. */
    fun maskedPairLine(address: String): String = "adb pair $address ******"
}

/** True for a phone connected over Wi-Fi rather than a USB device. */
val AttachedTarget.isWifi: Boolean get() = deviceName.startsWith(WirelessAdb.WIFI_DEVICE_PREFIX)
