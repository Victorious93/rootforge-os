// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

/** Another installed module that replaces some of the same files under `system/`. */
data class ModuleClashHit(
    val moduleId: String,
    val enabled: Boolean,
    val count: Int,
    val examples: List<String>,
) {
    fun line(): String =
        "File clash: $moduleId (${if (enabled) "enabled" else "disabled"}) also replaces $count of the same path(s), " +
            "for example ${examples.joinToString(", ")}."
}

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

    /**
     * Lists every non-directory under each installed module's `system/` as `on|off <id>/system/...`.
     * Modules marked for removal are skipped. Reads only; no reboot.
     */
    val FILES_SCRIPT: String =
        "cd ${LocalModules.MODULES_DIR} 2>/dev/null || exit 0; " +
            "for d in */; do d=\"\${d%/}\"; " +
            "[ -d \"\$d/system\" ] || continue; " +
            "[ -f \"\$d/remove\" ] && continue; " +
            "if [ -f \"\$d/disable\" ]; then s=off; else s=on; fi; " +
            "find \"\$d/system\" ! -type d 2>/dev/null | while IFS= read -r p; do echo \"\$s \$p\"; done; " +
            "done"

    /** Installed module id to (enabled, paths relative to the module, such as `system/bin/x`). */
    fun parseFiles(output: String): Map<String, Pair<Boolean, Set<String>>> {
        val out = LinkedHashMap<String, Pair<Boolean, MutableSet<String>>>()
        output.lineSequence().take(MAX_LINES).forEach { raw ->
            val line = raw.trimEnd('\r')
            val state = when {
                line.startsWith("on ") -> true
                line.startsWith("off ") -> false
                else -> return@forEach
            }
            val path = line.substringAfter(' ')
            val id = path.substringBefore('/')
            val rel = path.substringAfter('/', "")
            if (id.isEmpty() || !rel.startsWith("system/") || rel.split('/').any { it == ".." }) return@forEach
            out.getOrPut(id) { state to linkedSetOf() }.second += rel
        }
        return out.mapValues { (_, v) -> v.first to v.second.toSet() }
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
    fun find(zipId: String?, zipFiles: Collection<String>, installed: Map<String, Pair<Boolean, Set<String>>>): List<ModuleClashHit> {
        val mine = Claims(zipFiles)
        if (mine.files.isEmpty() && mine.dirs.isEmpty()) return emptyList()
        return installed.filterKeys { it != zipId }.mapNotNull { (id, entry) ->
            val theirs = Claims(entry.second)
            val shared = sortedSetOf<String>()
            shared += mine.files.filter { it in theirs.files || theirs.dirs.any { d -> under(it, d) } }
            shared += theirs.files.filter { f -> mine.dirs.any { d -> under(f, d) } }
            shared += mine.dirs.filter { d -> theirs.dirs.any { o -> under(d, o) || under(o, d) } }
            if (shared.isEmpty()) null else ModuleClashHit(id, entry.first, shared.size, shared.take(EXAMPLES))
        }.sortedWith(compareBy({ !it.enabled }, { it.moduleId }))
    }
}
