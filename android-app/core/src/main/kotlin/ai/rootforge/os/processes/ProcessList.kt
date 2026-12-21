// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.processes

import ai.rootforge.os.apk.ApkBackup

/** One running process. [rssKb] is resident memory; [cpuPercent] is null when the phone's `ps` gave none. */
data class RunningProcess(
    val pid: Int,
    val user: String,
    val rssKb: Long,
    val cpuPercent: Double?,
    val name: String,
) {
    /** The app this process belongs to (`com.example.app:service` → `com.example.app`), or null for a system daemon. */
    val packageName: String?
        get() {
            if (!user.startsWith("u") || "_a" !in user) return null
            val base = name.substringBefore(':')
            return base.takeIf { '.' in it && ApkBackup.isValidPackage(it) }
        }

    val memoryLabel: String
        get() = if (rssKb >= 1024) "${"%.0f".format(rssKb / 1024.0)} MB" else "$rssKb KB"
}

/**
 * Reads the target's process list, read-only. Toybox `ps` (Android 8 and later) takes `-o` with the fields asked
 * for; the plain `ps -A` and old `ps` layouts are read too, from their header line, so a column that is missing is
 * left out rather than misread.
 */
object ProcessList {
    const val COMMAND = "ps -A -o PID,USER,RSS,%CPU,NAME 2>/dev/null || ps -A 2>/dev/null || ps"
    const val SHOWN = 30

    fun parse(output: String): List<RunningProcess> {
        val lines = output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val headerAt = lines.indexOfFirst { l -> l.split(Regex("\\s+")).let { "PID" in it && ("NAME" in it || "CMD" in it) } }
        if (headerAt < 0) return emptyList()
        val header = lines[headerAt].split(Regex("\\s+"))
        val pidCol = header.indexOf("PID")
        val userCol = header.indexOf("USER")
        val rssCol = header.indexOf("RSS")
        val cpuCol = header.indexOf("%CPU").takeIf { it >= 0 } ?: header.indexOf("PCPU")
        val nameCol = header.indexOf("NAME").takeIf { it >= 0 } ?: header.indexOf("CMD")
        if (nameCol != header.lastIndex) return emptyList()
        return lines.drop(headerAt + 1).mapNotNull { line ->
            // Older layouts have an empty WCHAN or S column on some rows, so a row is read from both ends: the
            // leading columns by position, the name as the last field.
            val parts = line.split(Regex("\\s+"))
            if (parts.size < header.size - 1) return@mapNotNull null
            val name = parts.last()
            val pid = parts.getOrNull(pidCol)?.toIntOrNull() ?: return@mapNotNull null
            if (name.startsWith("[") || name == "ps" || name == "sh") return@mapNotNull null
            RunningProcess(
                pid = pid,
                user = parts.getOrNull(userCol).orEmpty(),
                rssKb = rssCol.takeIf { it >= 0 && it < parts.size - 1 }?.let { parts[it].toLongOrNull() } ?: 0L,
                cpuPercent = cpuCol.takeIf { it >= 0 && it < parts.size - 1 }?.let { parts[it].toDoubleOrNull() },
                name = name,
            )
        }
    }

    /** Busiest first: by memory, then CPU. Kernel threads (`[kworker]`) have no memory and are already left out. */
    fun busiest(processes: List<RunningProcess>, limit: Int = SHOWN): List<RunningProcess> =
        processes.sortedWith(compareByDescending<RunningProcess> { it.rssKb }.thenByDescending { it.cpuPercent ?: 0.0 }).take(limit)
}
