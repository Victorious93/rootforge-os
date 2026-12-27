// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

/** Another installed module that replaces some of the same files under `system/`. */
data class ModuleClashHit(
    val moduleId: String,
    val enabled: Boolean,
    val count: Int,
    val examples: List<String>,
    /** Installed since the last boot; its files take effect at the next reboot. */
    val pending: Boolean = false,
) {
    fun line(): String {
        val state = when {
            pending -> "installed, waiting for a reboot"
            enabled -> "enabled"
            else -> "disabled"
        }
        return "File clash: $moduleId ($state) also replaces $count of the same path(s), for example ${examples.joinToString(", ")}."
    }
}

/** One installed module's claim on `system/` paths, as read by [ModuleClash.FILES_SCRIPT]. */
data class InstalledFiles(val enabled: Boolean, val paths: Set<String>, val pending: Boolean = false)

/**
 * Read-only check for modules that replace the same files. A module's `system/` tree is overlaid on
 * the system partition; when two modules carry the same path only one copy takes effect, and RootForge
 * does not control which. A `.replace` file claims its whole directory. The result is a warning shown
 * before the `INSTALL MODULE` confirmation; it never blocks an install by itself.
 */
object ModuleClash {
    const val MAX_LINES = 200_000
    const val EXAMPLES = 3
    const val NOTE = "When two modules replace the same file only one copy takes effect, and RootForge does not choose which."

    const val UPDATE_DIR = "/data/adb/modules_update"

    /**
     * Lists every non-directory under each module's `system/` as `on|off|new <id>/system/...`:
     * `on`/`off` for `/data/adb/modules` (modules marked for removal are skipped), `new` for
     * `/data/adb/modules_update`, where Magisk and KernelSU keep a module installed since the last boot.
     * Reads only; no reboot.
     */
    val FILES_SCRIPT: String =
        "for base in ${LocalModules.MODULES_DIR} $UPDATE_DIR; do " +
            "cd \"\$base\" 2>/dev/null || continue; " +
            "for d in */; do d=\"\${d%/}\"; " +
            "[ -d \"\$d/system\" ] || continue; " +
            "if [ \"\$base\" = $UPDATE_DIR ]; then s=new; else " +
            "[ -f \"\$d/remove\" ] && continue; " +
            "if [ -f \"\$d/disable\" ]; then s=off; else s=on; fi; fi; " +
            "find \"\$d/system\" ! -type d 2>/dev/null | while IFS= read -r p; do echo \"\$s \$p\"; done; " +
            "done; done"

    /**
     * Installed module id to its `system/` paths. A module waiting in `modules_update` replaces the
     * copy in `modules` with the same id, because that is what the next boot will mount.
     */
    fun parseFiles(output: String): Map<String, InstalledFiles> {
        val current = LinkedHashMap<String, Pair<Boolean, MutableSet<String>>>()
        val pending = LinkedHashMap<String, MutableSet<String>>()
        output.lineSequence().take(MAX_LINES).forEach { raw ->
            val line = raw.trimEnd('\r')
            val state = when {
                line.startsWith("on ") -> "on"
                line.startsWith("off ") -> "off"
                line.startsWith("new ") -> "new"
                else -> return@forEach
            }
            val path = line.substringAfter(' ')
            val id = path.substringBefore('/')
            val rel = path.substringAfter('/', "")
            if (id.isEmpty() || !rel.startsWith("system/") || rel.split('/').any { it == ".." }) return@forEach
            if (state == "new") pending.getOrPut(id) { linkedSetOf() } += rel
            else current.getOrPut(id) { (state == "on") to linkedSetOf() }.second += rel
        }
        val out = LinkedHashMap<String, InstalledFiles>()
        current.forEach { (id, v) -> if (id !in pending) out[id] = InstalledFiles(v.first, v.second.toSet()) }
        pending.forEach { (id, paths) -> out[id] = InstalledFiles(enabled = true, paths = paths.toSet(), pending = true) }
        return out
    }

    private class Claims(paths: Collection<String>) {
        val files = paths.filter { it.startsWith("system/") && !it.endsWith("/.replace") }.toSet()
        val dirs = paths.filter { it.startsWith("system/") && it.endsWith("/.replace") }.map { it.removeSuffix("/.replace") }.toSet()
    }

    private fun under(path: String, dir: String) = path == dir || path.startsWith("$dir/")

    const val NOT_CHECKED = "File clashes were not checked: the installed modules' files could not be listed."
    const val NONE = "File clash check: no other installed module replaces the same files."
    const val DRY_RUN_NOTE = "File clashes with installed modules are checked when you install for real (that needs su)."

    /** The approval [lines] with the clash result inserted after the command line. [hits] null means not checked. */
    fun withClashes(lines: List<String>, hits: List<ModuleClashHit>?): List<String> {
        val extra = when {
            hits == null -> listOf(NOT_CHECKED)
            hits.isEmpty() -> listOf(NONE)
            else -> hits.map { it.line() } + NOTE
        }
        val anchor = lines.indexOfFirst { it.startsWith("Command: ") }
            .takeIf { it >= 0 } ?: lines.indexOfFirst { it.startsWith("Installed through: ") }
        val at = if (anchor < 0) lines.size else anchor + 1
        return lines.take(at) + extra + lines.drop(at)
    }

    /** `su -c '<FILES_SCRIPT>'` for `adb shell` on a USB target. */
    val ADB_SHELL_COMMAND: String get() = LocalModules.suShell(FILES_SCRIPT)

    /**
     * Clashes for [check]'s zip from the output of [FILES_SCRIPT], or null when the listing did not
     * finish with exit code 0 (no su, denied, or the stream closed early).
     */
    fun fromListing(check: ModuleArchiveReport, output: String, exitCode: Int?): List<ModuleClashHit>? =
        if (exitCode != 0) null else find(check.moduleProp["id"], check.files, parseFiles(output))

    /** Clashes between the zip's [zipFiles] (archive entry names) and the other installed modules. */
    fun find(zipId: String?, zipFiles: Collection<String>, installed: Map<String, InstalledFiles>): List<ModuleClashHit> {
        val mine = Claims(zipFiles)
        if (mine.files.isEmpty() && mine.dirs.isEmpty()) return emptyList()
        return installed.filterKeys { it != zipId }.mapNotNull { (id, entry) ->
            val theirs = Claims(entry.paths)
            val shared = sortedSetOf<String>()
            shared += mine.files.filter { it in theirs.files || theirs.dirs.any { d -> under(it, d) } }
            shared += theirs.files.filter { f -> mine.dirs.any { d -> under(f, d) } }
            shared += mine.dirs.filter { d -> theirs.dirs.any { o -> under(d, o) || under(o, d) } }
            if (shared.isEmpty()) null else ModuleClashHit(id, entry.enabled, shared.size, shared.take(EXAMPLES), entry.pending)
        }.sortedWith(compareBy({ !it.enabled }, { it.moduleId }))
    }
}
