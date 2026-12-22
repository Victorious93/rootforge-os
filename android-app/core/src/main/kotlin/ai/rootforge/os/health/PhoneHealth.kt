// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.health

import ai.rootforge.os.core.humanSize

data class BatteryInfo(
    val levelPercent: Int?,
    val status: String?,
    val health: String?,
    val temperatureC: Double?,
    val voltageMv: Int?,
    val power: String?,
    val technology: String?,
    /** Charge cycles, where the kernel exposes them without root; null otherwise. */
    val cycleCount: Int?,
)

data class StorageInfo(val mount: String, val totalBytes: Long, val usedBytes: Long, val freeBytes: Long) {
    val usedPercent: Int get() = if (totalBytes <= 0) 0 else ((usedBytes * 100) / totalBytes).toInt()
}

data class HealthReport(val battery: BatteryInfo, val storage: List<StorageInfo>) {
    /** Label and value pairs for the screen and the log. */
    fun rows(): List<Pair<String, String>> = buildList {
        val b = battery
        b.levelPercent?.let { add("Battery" to "$it%") }
        b.status?.let { add("Charging" to it) }
        b.power?.let { add("Power source" to it) }
        b.health?.let { add("Battery health" to it) }
        b.temperatureC?.let { add("Battery temperature" to "%.1f °C".format(java.util.Locale.ROOT, it)) }
        b.voltageMv?.let { add("Battery voltage" to "%.2f V".format(java.util.Locale.ROOT, it / 1000.0)) }
        b.cycleCount?.let { add("Charge cycles" to "$it") }
        b.technology?.let { add("Battery type" to it) }
        for (s in storage) add("Storage ${s.mount}" to "${humanSize(s.freeBytes)} free of ${humanSize(s.totalBytes)} (${s.usedPercent}% used)")
    }

    /** Plain warnings worth a look, from Android's own health codes and common limits. */
    fun warnings(): List<String> = buildList {
        battery.health?.takeIf { it != "Good" && it != "Unknown" }?.let { add("Android reports the battery as: $it.") }
        battery.temperatureC?.takeIf { it >= 45.0 }?.let { add("The battery is hot (%.1f °C). Let it cool before flashing or long transfers.".format(java.util.Locale.ROOT, it)) }
        battery.levelPercent?.takeIf { it < 30 && battery.status != "Charging" && battery.status != "Full" }
            ?.let { add("The battery is at $it%. Charge it to at least 50% before flashing.") }
        storage.filter { it.mount == "/data" && it.usedPercent >= 90 }.forEach { add("Internal storage is ${it.usedPercent}% full.") }
    }
}

/**
 * A read-only look at the connected phone's battery and storage, from one shell command:
 * `dumpsys battery`, `df -k` for `/data` and `/sdcard`, and the kernel's charge-cycle count
 * where it can be read without root.
 */
object PhoneHealth {
    private const val DF_MARK = "---RF-DF---"
    private const val CYCLES_MARK = "---RF-CYCLES---"
    const val COMMAND = "dumpsys battery; echo $DF_MARK; df -k /data /sdcard 2>/dev/null; echo $CYCLES_MARK; " +
        "cat /sys/class/power_supply/battery/cycle_count 2>/dev/null"

    private val STATUS = mapOf(1 to "Unknown", 2 to "Charging", 3 to "Discharging", 4 to "Not charging", 5 to "Full")
    private val HEALTH = mapOf(1 to "Unknown", 2 to "Good", 3 to "Overheating", 4 to "Dead", 5 to "Over voltage", 6 to "Failure", 7 to "Cold")

    fun parse(output: String): HealthReport {
        val battery = output.substringBefore(DF_MARK)
        val df = output.substringAfter(DF_MARK, "").substringBefore(CYCLES_MARK)
        val cycles = output.substringAfter(CYCLES_MARK, "").trim().lineSequence().firstOrNull()?.trim()?.toIntOrNull()
        return HealthReport(parseBattery(battery, cycles), parseDf(df))
    }

    fun parseBattery(text: String, cycleCount: Int? = null): BatteryInfo {
        val f = text.lineSequence().mapNotNull { line ->
            val i = line.indexOf(':')
            if (i <= 0) null else line.substring(0, i).trim().lowercase() to line.substring(i + 1).trim()
        }.toMap()
        val level = f["level"]?.toIntOrNull()
        val scale = f["scale"]?.toIntOrNull()?.takeIf { it > 0 } ?: 100
        val sources = listOf("ac powered" to "Charger", "usb powered" to "USB", "wireless powered" to "Wireless", "dock powered" to "Dock")
            .filter { (k, _) -> f[k] == "true" }.map { it.second }
        val power = when {
            sources.isNotEmpty() -> sources.joinToString(", ")
            f.containsKey("ac powered") -> "Battery"
            else -> null
        }
        return BatteryInfo(
            levelPercent = level?.let { (it * 100) / scale },
            status = f["status"]?.toIntOrNull()?.let { STATUS[it] },
            health = f["health"]?.toIntOrNull()?.let { HEALTH[it] },
            temperatureC = f["temperature"]?.toIntOrNull()?.let { it / 10.0 },
            voltageMv = f["voltage"]?.toIntOrNull()?.takeIf { it > 0 },
            power = power,
            technology = f["technology"]?.takeIf { it.isNotBlank() },
            cycleCount = cycleCount?.takeIf { it >= 0 },
        )
    }

    /** `df -k`: `Filesystem 1K-blocks Used Available Use% Mounted on`, one row per mount; the same mount once. */
    fun parseDf(text: String): List<StorageInfo> = text.lineSequence()
        .map { it.trim().split(Regex("\\s+")) }
        .filter { it.size >= 6 && it[1].all(Char::isDigit) && it[2].all(Char::isDigit) && it[3].all(Char::isDigit) }
        .map { StorageInfo(it.drop(5).joinToString(" "), it[1].toLong() * 1024, it[2].toLong() * 1024, it[3].toLong() * 1024) }
        .distinctBy { it.mount }
        .toList()
}
