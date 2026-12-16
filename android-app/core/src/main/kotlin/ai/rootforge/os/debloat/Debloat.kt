// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.debloat

/**
 * How safe it is to remove a preinstalled app for the current user.
 * The list is RootForge's own, written for this project; nothing is copied
 * from Universal Android Debloater (GPL-3.0) or any other list.
 */
enum class RemovalLevel(val label: String) {
    /** Nothing else on a normal phone depends on it. */
    RECOMMENDED("Recommended"),

    /** Safe for most people; you lose a feature you may use. */
    ADVANCED("Advanced"),

    /** Can break other apps or sign-in. Only shown when you ask for expert rows. */
    EXPERT("Expert"),

    /** Removing it can stop the phone from booting or working. Never offered. */
    UNSAFE("Unsafe"),
}

data class DebloatEntry(
    val packageName: String,
    val label: String,
    val maker: String,
    val level: RemovalLevel,
    val note: String,
)

/** What the target phone reports for one package, for user 0. */
enum class PackageState {
    /** Installed and enabled. */
    INSTALLED,

    /** Installed but disabled (`pm disable-user`). */
    DISABLED,

    /** Removed for this user; the APK stays on the system partition (`pm uninstall --user 0`). */
    REMOVED,

    /** Not on this phone at all. */
    ABSENT,
}

enum class DebloatAction(val verb: String) {
    REMOVE("Remove"),
    DISABLE("Disable"),
    RESTORE("Restore"),
}

data class DebloatRow(val entry: DebloatEntry, val state: PackageState)

/** One command for one package, plus why it is in the plan. */
data class DebloatStep(val packageName: String, val command: String)

sealed interface DebloatPlan {
    data class Ready(val action: DebloatAction, val steps: List<DebloatStep>) : DebloatPlan
    data class Refused(val reasons: List<String>) : DebloatPlan
}

object Debloat {
    /** Phrase typed to confirm removing or disabling apps. Restoring needs no phrase. */
    const val CONFIRM_PHRASE = "REMOVE APPS"

    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /**
     * Packages that are never removed or disabled from RootForge, whatever any list
     * says, because a phone without them may not boot or may lose its UI.
     */
    val NEVER: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.shell",
        "com.android.providers.settings",
        "com.android.providers.telephony",
        "com.android.providers.media",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.networkstack",
        "com.google.android.networkstack",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.webview",
        "com.android.webview",
        "com.android.bluetooth",
        "com.android.nfc",
        "com.android.inputdevices",
        "com.android.keychain",
        "com.android.location.fused",
        "com.android.externalstorage",
        "com.android.documentsui",
    )

    fun isValidPackageName(name: String): Boolean = name.length <= 255 && PACKAGE_NAME.matches(name)

    /**
     * Commands, all for user 0 so the APK stays on the system partition and a factory
     * reset brings every app back:
     * - remove: `pm uninstall -k --user 0 <pkg>`
     * - disable: `pm disable-user --user 0 <pkg>`
     * - restore: `cmd package install-existing --user 0 <pkg>` then `pm enable --user 0 <pkg>`
     */
    fun command(action: DebloatAction, packageName: String): String {
        require(isValidPackageName(packageName)) { "Not a package name: $packageName" }
        return when (action) {
            DebloatAction.REMOVE -> "pm uninstall -k --user 0 $packageName"
            DebloatAction.DISABLE -> "pm disable-user --user 0 $packageName"
            DebloatAction.RESTORE -> "cmd package install-existing --user 0 $packageName; pm enable --user 0 $packageName"
        }
    }

    /**
     * Reads `pm list packages` output (one `package:<name>` per line; other lines,
     * such as warnings, are skipped).
     */
    fun parsePackageList(output: String): Set<String> =
        output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").substringAfterLast('=').trim() }
            .filter { isValidPackageName(it) }
            .toSet()

    /**
     * Joins three listings from the target phone:
     * `pm list packages -u` (installed plus removed-for-user), `pm list packages`
     * (installed for user 0) and `pm list packages -d` (disabled).
     */
    fun state(packageName: String, all: Set<String>, installed: Set<String>, disabled: Set<String>): PackageState = when {
        packageName in disabled -> PackageState.DISABLED
        packageName in installed -> PackageState.INSTALLED
        packageName in all -> PackageState.REMOVED
        else -> PackageState.ABSENT
    }

    /** Catalog rows present on this phone, most removable first, then by name. */
    fun rows(
        catalog: List<DebloatEntry>,
        all: Set<String>,
        installed: Set<String>,
        disabled: Set<String>,
        showExpert: Boolean,
    ): List<DebloatRow> =
        catalog
            .asSequence()
            .map { DebloatRow(it, state(it.packageName, all, installed, disabled)) }
            .filter { it.state != PackageState.ABSENT }
            .filter { showExpert || it.entry.level <= RemovalLevel.ADVANCED }
            .sortedWith(compareBy<DebloatRow>({ it.entry.level.ordinal }, { it.entry.label.lowercase() }))
            .toList()

    /**
     * Builds the commands for [selected]. Refuses the whole plan if any package is
     * unknown, unsafe, on [NEVER], expert without [allowExpert], or not in a state the
     * action applies to, so nothing runs half-planned.
     */
    fun plan(
        action: DebloatAction,
        selected: Collection<DebloatRow>,
        allowExpert: Boolean,
    ): DebloatPlan {
        if (selected.isEmpty()) return DebloatPlan.Refused(listOf("Pick at least one app."))
        val reasons = mutableListOf<String>()
        val known = DebloatCatalog.byPackage
        for (row in selected) {
            val pkg = row.entry.packageName
            when {
                !isValidPackageName(pkg) -> reasons += "$pkg is not a package name."
                known[pkg] == null -> reasons += "$pkg is not on RootForge's list."
                action != DebloatAction.RESTORE && pkg in NEVER -> reasons += "${row.entry.label} ($pkg) is needed by the system and is never removed."
                action != DebloatAction.RESTORE && row.entry.level == RemovalLevel.UNSAFE -> reasons += "${row.entry.label} is marked unsafe."
                action != DebloatAction.RESTORE && row.entry.level == RemovalLevel.EXPERT && !allowExpert ->
                    reasons += "${row.entry.label} is an expert removal; turn on expert rows first."
                action == DebloatAction.REMOVE && row.state != PackageState.INSTALLED && row.state != PackageState.DISABLED ->
                    reasons += "${row.entry.label} is already removed."
                action == DebloatAction.DISABLE && row.state != PackageState.INSTALLED ->
                    reasons += "${row.entry.label} is not installed and enabled."
                action == DebloatAction.RESTORE && row.state == PackageState.INSTALLED ->
                    reasons += "${row.entry.label} is already installed and enabled."
                action == DebloatAction.RESTORE && row.state == PackageState.ABSENT ->
                    reasons += "${row.entry.label} is not on this phone."
            }
        }
        if (reasons.isNotEmpty()) return DebloatPlan.Refused(reasons)
        val steps = selected
            .distinctBy { it.entry.packageName }
            .map { DebloatStep(it.entry.packageName, command(action, it.entry.packageName)) }
        return DebloatPlan.Ready(action, steps)
    }

    /** Whether this action needs the typed [CONFIRM_PHRASE]. Restore puts things back, so it does not. */
    fun needsConfirm(action: DebloatAction): Boolean = action != DebloatAction.RESTORE

    /** `pm` prints "Success" on success; anything else (Failure [...], an exception) is a failure. */
    fun succeeded(output: String): Boolean {
        val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return true // `pm enable` / `disable-user` print a state line or nothing on some builds
        if (lines.any { it.startsWith("Failure") || it.startsWith("Error") || it.contains("Exception") }) return false
        return true
    }
}
