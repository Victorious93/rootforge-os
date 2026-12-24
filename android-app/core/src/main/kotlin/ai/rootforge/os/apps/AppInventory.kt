// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.apps

/** One installed package as `pm list packages -f -i -U --show-versioncode` reports it. */
data class InstalledApp(
    val packageName: String,
    val userInstalled: Boolean,
    val enabled: Boolean,
    val versionCode: Long?,
    val installer: String?,
    val uid: Int?,
    val apkPath: String?,
)

/**
 * Every package on the phone, for a spreadsheet: which the user installed, which are disabled, version code, the app
 * that installed it (such as com.android.vending for Google Play), its user id and APK path. Read-only; the CSV is
 * written into RootForge's library on the computer or phone running RootForge.
 */
object AppInventory {
    const val COMMAND = "echo '##ALL'; pm list packages -f -i -U --show-versioncode 2>&1; " +
        "echo '##USER'; pm list packages -3 2>&1; echo '##DISABLED'; pm list packages -d 2>&1"

    private val PACKAGE = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""")

    fun parse(output: String): List<InstalledApp> {
        val sections = mutableMapOf<String, MutableList<String>>()
        var current: String? = null
        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.startsWith("##")) { current = line.removePrefix("##"); sections[current] = mutableListOf(); continue }
            current?.let { sections.getValue(it) += line }
        }
        fun names(key: String) = sections[key].orEmpty().filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.toSet()
        val user = names("USER")
        val disabled = names("DISABLED")
        return sections["ALL"].orEmpty().mapNotNull { line ->
            if (!line.startsWith("package:")) return@mapNotNull null
            val tokens = line.split(Regex("""\s+"""))
            val head = tokens.first().removePrefix("package:")
            val pkg = head.substringAfterLast('=')
            if (!PACKAGE.matches(pkg)) return@mapNotNull null
            val path = if ('=' in head) head.substringBeforeLast('=') else null
            fun after(prefix: String) = tokens.drop(1).firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
            InstalledApp(
                packageName = pkg,
                userInstalled = pkg in user,
                enabled = pkg !in disabled,
                versionCode = after("versionCode:")?.toLongOrNull(),
                installer = after("installer=")?.takeIf { it.isNotEmpty() && it != "null" },
                uid = after("uid:")?.toIntOrNull(),
                apkPath = path?.takeIf { it.startsWith("/") },
            )
        }.distinctBy { it.packageName }.sortedWith(compareBy({ !it.userInstalled }, { it.packageName }))
    }

    const val HEADER = "package,installed_by_user,enabled,version_code,installer,uid,apk_path"

    /** RFC 4180 CSV: every field quoted when it holds a comma, quote or line break. */
    fun csv(apps: List<InstalledApp>): String = buildString {
        append(HEADER).append("\r\n")
        for (a in apps) {
            append(
                listOf(a.packageName, if (a.userInstalled) "yes" else "no", if (a.enabled) "yes" else "no", a.versionCode?.toString().orEmpty(), a.installer.orEmpty(), a.uid?.toString().orEmpty(), a.apkPath.orEmpty())
                    .joinToString(",", transform = ::field),
            ).append("\r\n")
        }
    }

    private fun field(v: String): String =
        if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' } || v.startsWith("=") || v.startsWith("+") || v.startsWith("-") || v.startsWith("@")) {
            // A leading = + - @ would run as a formula in a spreadsheet; a quote in front keeps it text.
            val safe = if (v.firstOrNull() in setOf('=', '+', '-', '@')) "'$v" else v
            "\"" + safe.replace("\"", "\"\"") + "\""
        } else v

    /** `rf-apps-<yyyyMMdd-HHmmss>.csv` in UTC. */
    fun fileName(epochMs: Long): String =
        "rf-apps-" + java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(java.time.ZoneOffset.UTC)
            .format(java.time.Instant.ofEpochMilli(epochMs)) + ".csv"

    fun summary(apps: List<InstalledApp>): String {
        val user = apps.count { it.userInstalled }
        val off = apps.count { !it.enabled }
        return "${apps.size} packages: $user installed by you, ${apps.size - user} from the phone maker, $off disabled."
    }
}
