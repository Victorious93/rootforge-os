// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.storage

import ai.rootforge.os.core.humanSize

/** One app's share of internal storage, in bytes, as `dumpsys diskstats` last measured it. */
data class AppStorage(val packageName: String, val appBytes: Long, val dataBytes: Long, val cacheBytes: Long) {
    val totalBytes: Long get() = appBytes + dataBytes + cacheBytes
    val label: String get() = "${humanSize(totalBytes)} (app ${humanSize(appBytes)}, data ${humanSize(dataBytes)}, cache ${humanSize(cacheBytes)})"
}

/** Free and total space on `/data`, plus the per-app list and the kind totals Android keeps. */
data class StorageReport(
    val dataFreeBytes: Long?,
    val dataTotalBytes: Long?,
    val apps: List<AppStorage>,
    /** "Photos" to bytes and so on, from the summary lines (`Photos Size: 123`). */
    val categories: List<Pair<String, Long>>,
) {
    /** The apps using the most space, biggest first. */
    fun biggest(limit: Int = StorageByApp.SHOWN): List<AppStorage> = apps.sortedByDescending { it.totalBytes }.take(limit)

    val totalCacheBytes: Long get() = apps.sumOf { it.cacheBytes }

    fun rows(): List<Pair<String, String>> = buildList {
        if (dataFreeBytes != null && dataTotalBytes != null) add("Internal storage" to "${humanSize(dataFreeBytes)} free of ${humanSize(dataTotalBytes)}")
        for ((k, v) in categories) if (v > 0) add(k to humanSize(v))
        if (apps.isNotEmpty()) add("App caches (all apps)" to humanSize(totalCacheBytes))
    }
}

/**
 * Which apps take the most room on the phone, from `dumpsys diskstats`. Android fills the per-app lists from a
 * background job that runs about once a day, so the sizes can be up to a day old, and on a freshly set-up phone the
 * lists can be missing. Read-only: nothing is deleted.
 */
object StorageByApp {
    const val COMMAND = "dumpsys diskstats"
    const val SHOWN = 25

    private val FREE = Regex("""^Data-Free:\s*(\d+)K\s*/\s*(\d+)K total""")
    private val SUMMARY = Regex("""^(Photos|Videos|Audio|Downloads|System|Other) Size:\s*(-?\d+)$""")

    fun parse(output: String): StorageReport {
        var free: Long? = null
        var total: Long? = null
        val arrays = mutableMapOf<String, List<String>>()
        val categories = mutableListOf<Pair<String, Long>>()
        for (raw in output.lines()) {
            val line = raw.trim()
            FREE.find(line)?.let { free = it.groupValues[1].toLong() * 1024; total = it.groupValues[2].toLong() * 1024 }
            SUMMARY.find(line)?.let { categories += it.groupValues[1] to it.groupValues[2].toLong() }
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(colon + 1).trim().startsWith("[")) {
                arrays[line.substring(0, colon).trim()] = splitArray(line.substring(colon + 1).trim())
            }
        }
        val names = arrays["Package Names"].orEmpty().map { it.removeSurrounding("\"") }
        fun nums(key: String) = arrays[key].orEmpty().map { it.toLongOrNull() ?: 0L }
        val app = nums("App Sizes")
        val data = nums("App Data Sizes")
        val cache = nums("Cache Sizes")
        val apps = if (names.isNotEmpty() && app.size == names.size && data.size == names.size && cache.size == names.size) {
            names.indices.map { AppStorage(names[it], app[it].coerceAtLeast(0), data[it].coerceAtLeast(0), cache[it].coerceAtLeast(0)) }
        } else {
            emptyList()
        }
        return StorageReport(free, total, apps, categories)
    }

    private fun splitArray(text: String): List<String> {
        val inner = text.removePrefix("[").substringBeforeLast("]").trim()
        return if (inner.isEmpty()) emptyList() else inner.split(',').map { it.trim() }
    }
}
