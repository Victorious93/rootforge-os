// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.files

/** One entry of a directory on the target, from `ls -la`. */
data class RemoteEntry(
    val name: String,
    val isDirectory: Boolean,
    val isLink: Boolean,
    /** Bytes for a file; null for a directory, link or device. */
    val size: Long?,
    val modified: String,
) {
    val isFile: Boolean get() = !isDirectory && !isLink && size != null
}

/**
 * Browsing the target's files over ADB: `ls -la` on one directory at a time, read-only.
 * Paths are quoted for the target's shell, and a name that could not be passed back safely
 * (a newline in it) is left out of the listing.
 */
object RemoteFiles {
    // toybox/toolbox `ls -la`: mode links owner group size-or-major,minor date time name
    private val LINE = Regex(
        "^([dlcbsp-])[rwxsStT-]{9}\\S*\\s+\\d+\\s+\\S+\\s+\\S+\\s+(\\d+|\\d+,\\s*\\d+)\\s+(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2})\\s+(.+)$",
    )

    fun isValidPath(path: String): Boolean =
        path.startsWith("/") && path.length <= 4096 && path.none { it == '\u0000' || it == '\n' || it == '\r' }

    /** Single-quoted for `sh -c`. */
    fun quote(path: String): String = "'" + path.replace("'", "'\\''") + "'"

    fun listCommand(path: String): String {
        require(isValidPath(path)) { "Not an absolute path" }
        return "ls -la ${quote(path)}"
    }

    fun parse(output: String): List<RemoteEntry> = output.lineSequence()
        .mapNotNull { LINE.matchEntire(it.trimEnd()) }
        .mapNotNull { m ->
            val type = m.groupValues[1]
            val rawName = m.groupValues[4]
            val isLink = type == "l"
            val name = if (isLink) rawName.substringBefore(" -> ") else rawName
            if (name == "." || name == ".." || name.isEmpty() || '/' in name) return@mapNotNull null
            RemoteEntry(
                name = name,
                isDirectory = type == "d",
                isLink = isLink,
                size = if (type == "-") m.groupValues[2].toLongOrNull() else null,
                modified = m.groupValues[3].replace(Regex("\\s+"), " "),
            )
        }
        .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        .toList()

    fun child(dir: String, name: String): String = if (dir.endsWith("/")) dir + name else "$dir/$name"

    /** The parent directory, or null at `/`. */
    fun parent(path: String): String? {
        val p = path.trimEnd('/')
        if (p.isEmpty()) return null
        val i = p.lastIndexOf('/')
        return if (i <= 0) "/" else p.substring(0, i)
    }

    /** A library-safe file name for a pulled file. */
    fun saveName(name: String): String = name.replace(Regex("[^A-Za-z0-9._+-]"), "_").trimStart('.').ifEmpty { "file" }
}
