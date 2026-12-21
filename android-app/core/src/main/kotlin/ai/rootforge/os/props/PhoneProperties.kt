// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.props

import ai.rootforge.os.device.SerialMask
import ai.rootforge.os.recovery.RecoveryIdentity

/** One system property of the phone, with the plain-words group it is shown under. */
data class PhoneProperty(val key: String, val value: String, val group: PropertyGroup)

enum class PropertyGroup(val label: String) {
    BUILD("Build and model"),
    BOOT("Boot and bootloader"),
    SECURITY("Security"),
    RADIO("Radio and network"),
    OTHER("Other"),
}

/**
 * The phone's system properties from `getprop`, read-only, searchable by key or value. Values that identify one
 * phone (serial numbers, IMEI, MEID, ICCID) are masked to their last four characters, as everywhere else in
 * RootForge, so a screenshot or a pasted list does not carry them.
 */
object PhoneProperties {
    const val COMMAND = "getprop"
    const val SHOWN = 200
    private val IDENTIFYING = listOf("serial", "imei", "meid", "iccid", "esn")

    fun parse(dump: String): List<PhoneProperty> =
        RecoveryIdentity.parseGetprop(dump).map { (k, v) ->
            PhoneProperty(k, if (identifying(k)) masked(v) else v, groupOf(k))
        }.sortedWith(compareBy<PhoneProperty> { it.group.ordinal }.thenBy { it.key })

    fun identifying(key: String): Boolean = key.lowercase().let { k -> IDENTIFYING.any { it in k } }

    private fun masked(value: String): String = if (value.isBlank()) value else SerialMask.mask(value)

    fun groupOf(key: String): PropertyGroup = when {
        key.startsWith("ro.boot.") || key.startsWith("ro.bootloader") || key.startsWith("ro.bootmode") ||
            key.startsWith("sys.boot") || key.startsWith("ro.oem_unlock") || key == "sys.oem_unlock_allowed" -> PropertyGroup.BOOT
        key.startsWith("ro.build.") || key.startsWith("ro.product.") || key.startsWith("ro.system.build") ||
            key.startsWith("ro.vendor.build") || key.startsWith("ro.hardware") || key.startsWith("ro.soc.") ||
            key == "ro.board.platform" -> PropertyGroup.BUILD
        key.startsWith("ro.secure") || key.startsWith("ro.debuggable") || key.startsWith("ro.adb.secure") ||
            key.contains("selinux") || key.startsWith("ro.crypto.") || key.contains("verifiedboot") ||
            key.startsWith("ro.security.") -> PropertyGroup.SECURITY
        key.startsWith("gsm.") || key.startsWith("ril.") || key.startsWith("persist.radio") ||
            key.startsWith("net.") || key.startsWith("wifi.") || key.startsWith("ro.telephony") -> PropertyGroup.RADIO
        else -> PropertyGroup.OTHER
    }

    /** Properties whose key or value contains every word of [query], case ignored. A blank query keeps all. */
    fun search(props: List<PhoneProperty>, query: String): List<PhoneProperty> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return props
        return props.filter { p ->
            val hay = "${p.key} ${p.value}".lowercase()
            words.all { it in hay }
        }
    }
}
