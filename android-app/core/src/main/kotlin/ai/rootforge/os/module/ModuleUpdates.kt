// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

/** How one installed module compares with the kept repository listings. Read-only; nothing is changed. */
enum class ModuleUpdateState(val label: String) {
    UPDATE_AVAILABLE("update listed"),
    UP_TO_DATE("same as listing"),
    NEWER_THAN_LISTING("newer than listing"),
    LISTINGS_DISAGREE("listings differ"),
    UNKNOWN_VERSION("versionCode unreadable"),
    NOT_LISTED("not in a kept listing"),
}

/** One listing that has this module id, with the release it currently advertises. */
data class ListedRelease(val repositoryId: String, val repositoryName: String, val version: String, val versionCode: Int)

data class ModuleUpdateStatus(
    val installed: InstalledModule,
    val state: ModuleUpdateState,
    val listed: List<ListedRelease>,
) {
    /** One line for the This phone tab, such as "update listed: v2 (20) in Alt-Repo". */
    fun summary(): String = when (state) {
        ModuleUpdateState.NOT_LISTED -> state.label
        else -> state.label + ": " + listed.joinToString("; ") { "${it.version} (${it.versionCode}) in ${it.repositoryName}" }
    }
}

/**
 * Compares the modules read from `/data/adb/modules` with the kept listings by module id and
 * versionCode. A listing only says what a repository advertises: an id match does not prove it is
 * the same module, so the result is a hint for the user, never an install decision.
 */
object ModuleUpdates {
    fun compare(installed: List<InstalledModule>, listings: List<KeptListing>): List<ModuleUpdateStatus> =
        installed.map { module ->
            val listed = listings.mapNotNull { kept ->
                kept.listing.find(module.id)?.let {
                    ListedRelease(kept.listing.repositoryId, kept.listing.repositoryName, it.version, it.versionCode)
                }
            }.sortedBy { it.repositoryId }
            ModuleUpdateStatus(module, stateOf(module, listed), listed)
        }

    private fun stateOf(module: InstalledModule, listed: List<ListedRelease>): ModuleUpdateState {
        if (listed.isEmpty()) return ModuleUpdateState.NOT_LISTED
        val have = module.versionCode.trim().toIntOrNull() ?: return ModuleUpdateState.UNKNOWN_VERSION
        val codes = listed.map { it.versionCode }.toSet()
        if (codes.size > 1) return ModuleUpdateState.LISTINGS_DISAGREE
        val code = codes.single()
        return when {
            code > have -> ModuleUpdateState.UPDATE_AVAILABLE
            code == have -> ModuleUpdateState.UP_TO_DATE
            else -> ModuleUpdateState.NEWER_THAN_LISTING
        }
    }
}
