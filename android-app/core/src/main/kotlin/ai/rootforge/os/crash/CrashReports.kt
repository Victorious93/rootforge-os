// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.crash

/** One app crash found in Android's crash log buffer. */
data class AppCrash(
    /** `MM-dd HH:mm:ss` as logcat prints it (the phone's own clock and time zone). */
    val time: String,
    /** The crashed process, usually the app's package name; null when the log did not name it. */
    val process: String?,
    val kind: Kind,
    /** The exception line for a Java crash, or the signal line for a native one. */
    val summary: String,
    /** The first few stack lines, as logged. */
    val frames: List<String>,
) {
    enum class Kind(val label: String) { JAVA("App crash"), NATIVE("Native crash") }
}

/** Crashes of one process, newest first. */
data class CrashGroup(val process: String, val crashes: List<AppCrash>) {
    val count: Int get() = crashes.size
    val latest: AppCrash get() = crashes.first()
}

/**
 * Reads `logcat -b crash`, the buffer Android keeps for app crashes, and turns it into one entry per crash:
 * Java `FATAL EXCEPTION` blocks from `AndroidRuntime` and native `Fatal signal` lines from `libc`. Read-only.
 * The buffer is small and is cleared on reboot, so an empty result means no crash since the last restart that the
 * buffer still holds, not that nothing ever crashed.
 */
object CrashReports {
    /** Last 3,000 lines of the crash buffer, dumped and returned (no streaming). */
    const val COMMAND = "logcat -d -b crash -v threadtime -t 3000 2>&1"

    /** Stack lines kept per crash. */
    const val FRAMES = 5

    /** `12-24 10:15:32.123  1234  1240 E AndroidRuntime: message`. */
    private val LINE = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d)\.\d+\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.+?)\s*:\s?(.*)$""")
    private val PROCESS = Regex("""^Process:\s*([^,\s]+)""")
    private val SIGNAL = Regex("""^Fatal signal (\d+) \((\w+)\).*?pid \d+ \(([^)]+)\)""")

    fun parse(output: String): List<AppCrash> {
        data class Line(val time: String, val pid: String, val tag: String, val msg: String)

        val lines = output.lineSequence().mapNotNull { l ->
            LINE.find(l.trimEnd())?.let { m -> Line(m.groupValues[1], m.groupValues[2], m.groupValues[5].trim(), m.groupValues[6]) }
        }.toList()
        val out = mutableListOf<AppCrash>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            if (l.tag == "AndroidRuntime" && l.msg.startsWith("FATAL EXCEPTION")) {
                var process: String? = null
                var summary: String? = null
                val frames = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && lines[j].tag == "AndroidRuntime" && lines[j].pid == l.pid && !lines[j].msg.startsWith("FATAL EXCEPTION")) {
                    val msg = lines[j].msg.trim()
                    when {
                        process == null && PROCESS.containsMatchIn(msg) -> process = PROCESS.find(msg)!!.groupValues[1]
                        summary == null && msg.isNotEmpty() && !msg.startsWith("at ") -> summary = msg
                        msg.startsWith("at ") && frames.size < FRAMES && summary != null -> frames += msg
                    }
                    j++
                }
                out += AppCrash(l.time, process, AppCrash.Kind.JAVA, summary ?: "(no exception line)", frames)
                i = j
                continue
            }
            val sig = if (l.tag == "libc") SIGNAL.find(l.msg.trim()) else null
            if (sig != null) {
                out += AppCrash(l.time, sig.groupValues[3], AppCrash.Kind.NATIVE, "Signal ${sig.groupValues[1]} (${sig.groupValues[2]})", emptyList())
            }
            i++
        }
        return out
    }

    /** Crashes grouped by process, the most recently crashed process first; each group newest first. */
    fun group(crashes: List<AppCrash>): List<CrashGroup> =
        crashes.withIndex()
            .groupBy { it.value.process ?: "unknown" }
            .map { (proc, items) -> CrashGroup(proc, items.sortedByDescending { it.index }.map { it.value }) to items.maxOf { it.index } }
            .sortedByDescending { it.second }
            .map { it.first }

    /** One line for the log and the screen. */
    fun describe(g: CrashGroup): String =
        "${g.process}: ${g.count} crash${if (g.count == 1) "" else "es"}, last ${g.latest.time} (${g.latest.kind.label}): ${g.latest.summary}"
}
