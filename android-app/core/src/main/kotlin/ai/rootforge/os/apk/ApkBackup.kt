// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.apk

import ai.rootforge.os.debloat.Debloat

/** One APK file of an installed app on the target, and the library name it is saved under. */
data class ApkPart(val remotePath: String, val saveAs: String)

/**
 * Backing up an installed app's APK files from the target into the library, read-only on the
 * target: `pm path <package>` lists the base APK and any split APKs, and each is pulled.
 * Split APKs need all parts to install again (`adb install-multiple`); the base alone may not
 * run. App data is not included.
 */
object ApkBackup {
    private val SAFE_REMOTE = Regex("^/[A-Za-z0-9._~+=/-]+\\.apk$")

    fun isValidPackage(name: String): Boolean = Debloat.isValidPackageName(name)

    fun pmPathCommand(packageName: String): String {
        require(isValidPackage(packageName)) { "Not a package name: $packageName" }
        return "pm path $packageName"
    }

    /**
     * Parses `pm path` output (`package:/data/app/.../base.apk`, one line per APK). Paths that
     * are not plain absolute `.apk` paths are dropped, so nothing odd is passed to a pull.
     */
    fun parsePmPath(output: String): List<String> = output.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("package:") }
        .map { it.removePrefix("package:").trim() }
        .filter { SAFE_REMOTE.matches(it) && ".." !in it }
        .distinct()
        .toList()

    /** Library names: `<package>.apk` for the base, `<package>-<split>.apk` for each split. */
    fun parts(packageName: String, remotePaths: List<String>): List<ApkPart> {
        require(isValidPackage(packageName)) { "Not a package name: $packageName" }
        val used = HashSet<String>()
        return remotePaths.map { path ->
            val file = path.substringAfterLast('/').removeSuffix(".apk")
            val base = if (file == "base" || remotePaths.size == 1) packageName else "$packageName-${file.replace(Regex("[^A-Za-z0-9._-]"), "_")}"
            var name = "$base.apk"
            var n = 2
            while (!used.add(name)) name = "$base-${n++}.apk"
            ApkPart(path, name)
        }
    }
}
