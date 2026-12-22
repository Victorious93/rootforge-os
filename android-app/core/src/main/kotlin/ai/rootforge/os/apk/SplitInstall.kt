// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.apk

/**
 * Installing an app that ships as several APK files (a base plus splits), as saved by
 * [ApkBackup]: `<package>.apk` and `<package>-split_<name>.apk` in the library. Installing the
 * base alone fails or gives a broken app, so the install picks up its splits by name.
 *
 * On the phone app this is a `pm install-create` session (write each file, then commit, or
 * abandon on failure); the desktop runs `adb install-multiple`.
 */
object SplitInstall {
    private val SESSION = Regex("\\[(\\d+)]")

    /** The library files that belong with [baseName], in name order. Only `<stem>-split_*.apk` names count. */
    fun splitsFor(baseName: String, libraryNames: Collection<String>): List<String> {
        if (!baseName.endsWith(".apk") || baseName.contains("-split_")) return emptyList()
        val stem = Regex.escape(baseName.removeSuffix(".apk"))
        val pattern = Regex("^$stem-split_[A-Za-z0-9._-]+\\.apk$")
        return libraryNames.filter { pattern.matches(it) }.sorted()
    }

    /** `pm install-create` prints `Success: created install session [1234]`. */
    fun parseSession(output: String): Int? =
        if (!output.contains("Success")) null else SESSION.find(output)?.groupValues?.get(1)?.toIntOrNull()

    fun createCommand(totalBytes: Long): String {
        require(totalBytes > 0) { "Nothing to install" }
        return "pm install-create -r -S $totalBytes"
    }

    fun writeCommand(session: Int, index: Int, sizeBytes: Long, remotePath: String): String {
        require(remotePath.matches(Regex("^/data/local/tmp/[A-Za-z0-9._-]+\\.apk$"))) { "Unexpected staging path" }
        return "pm install-write -S $sizeBytes $session ${index}_part.apk '$remotePath'"
    }

    fun commitCommand(session: Int) = "pm install-commit $session"
    fun abandonCommand(session: Int) = "pm install-abandon $session"
}
