// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.apps

import ai.rootforge.os.debloat.Debloat

/** The phone's user-installed apps (`pm list packages -3`), for picking one instead of typing its package name. */
object UserApps {
    const val SHOWN = 60

    /** Package names from `pm list packages -3` output, sorted, invalid names dropped. */
    fun parse(output: String): List<String> = Debloat.parsePackageList(output).sorted()

    /** Packages containing every word of [query], case ignored. A blank query keeps all. */
    fun search(packages: List<String>, query: String): List<String> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return packages
        return packages.filter { p -> words.all { it in p.lowercase() } }
    }
}
