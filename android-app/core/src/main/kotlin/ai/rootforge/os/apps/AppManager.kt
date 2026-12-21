// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.apps

import ai.rootforge.os.apk.ApkBackup
import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.OutputLog

/** One permission an app asked for. [granted] is null when the phone did not say; [runtime] ones can be granted or revoked. */
data class AppPermission(val name: String, val granted: Boolean?, val runtime: Boolean)

/** What `dumpsys package <pkg>` says about one installed app, for user 0. */
data class AppDetails(
    val packageName: String,
    val versionName: String? = null,
    val versionCode: String? = null,
    val minSdk: String? = null,
    val targetSdk: String? = null,
    val firstInstall: String? = null,
    val lastUpdate: String? = null,
    val installer: String? = null,
    val enabledState: String? = null,
    val stopped: Boolean? = null,
    val permissions: List<AppPermission> = emptyList(),
) {
    val runtimePermissions: List<AppPermission> get() = permissions.filter { it.runtime }

    fun rows(): List<Pair<String, String>> = listOfNotNull(
        "Package" to packageName,
        versionName?.let { "Version" to (versionCode?.let { c -> "$it ($c)" } ?: it) },
        targetSdk?.let { "Target SDK" to (minSdk?.let { m -> "$it (min $m)" } ?: it) },
        firstInstall?.let { "First installed" to it },
        lastUpdate?.let { "Last updated" to it },
        installer?.let { "Installed by" to it },
        enabledState?.let { "State" to it },
        stopped?.let { "Stopped" to if (it) "yes (not running until opened)" else "no" },
        "Permissions" to "${permissions.size} asked for, ${runtimePermissions.count { it.granted == true }} of ${runtimePermissions.size} runtime granted",
    )
}

/** What a person can do to one app from the ADB screen. */
sealed class AppAction(val packageName: String) {
    class Launch(packageName: String) : AppAction(packageName)
    class ForceStop(packageName: String) : AppAction(packageName)
    class Grant(packageName: String, val permission: String) : AppAction(packageName)
    class Revoke(packageName: String, val permission: String) : AppAction(packageName)
    class ClearData(packageName: String) : AppAction(packageName)

    val verb: String
        get() = when (this) {
            is Launch -> "Open"
            is ForceStop -> "Force stop"
            is Grant -> "Grant $permission to"
            is Revoke -> "Revoke $permission from"
            is ClearData -> "Clear data of"
        }

    /** The shell command, or null when the package or permission name is not a plain name. */
    fun command(): String? {
        if (!ApkBackup.isValidPackage(packageName)) return null
        return when (this) {
            is Launch -> "monkey -p $packageName -c android.intent.category.LAUNCHER 1"
            is ForceStop -> "am force-stop $packageName"
            is Grant -> if (AppManager.isValidPermission(permission)) "pm grant $packageName $permission" else null
            is Revoke -> if (AppManager.isValidPermission(permission)) "pm revoke $packageName $permission" else null
            is ClearData -> "pm clear $packageName"
        }
    }
}

object AppManager {
    const val CLEAR_PHRASE = "CLEAR DATA"
    private val PERMISSION = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""")
    private val PERM_ENTRY = Regex("""^([A-Za-z][A-Za-z0-9_.]*):\s*granted=(true|false)""")
    private val PLAIN_PERM = Regex("""^([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)(?:,.*)?$""")

    fun isValidPermission(name: String): Boolean = name.length <= 200 && PERMISSION.matches(name)

    fun detailsCommand(packageName: String): String? =
        if (ApkBackup.isValidPackage(packageName)) "dumpsys package $packageName" else null

    private val ENABLED = mapOf(
        "0" to "enabled (default)", "1" to "enabled", "2" to "disabled",
        "3" to "disabled by the user", "4" to "disabled until used",
    )

    /**
     * Reads the first `Package [<pkg>]` block of `dumpsys package <pkg>` (an updated system app also has a
     * "Hidden system packages" block further down, which is the factory copy and is skipped). Returns null when the
     * output has no block for that package, which is what the phone prints for an app that is not installed.
     */
    fun parse(text: String, packageName: String): AppDetails? {
        val lines = text.lines()
        val header = Regex("""^(\s*)Package \[${Regex.escape(packageName)}\] \(""")
        val start = lines.indexOfFirst { header.containsMatchIn(it) }
        if (start < 0) return null
        val baseIndent = indentOf(lines[start])
        var versionName: String? = null
        var versionCode: String? = null
        var minSdk: String? = null
        var targetSdk: String? = null
        var firstInstall: String? = null
        var lastUpdate: String? = null
        var installer: String? = null
        var enabled: String? = null
        var stopped: Boolean? = null
        val requested = linkedSetOf<String>()
        val install = linkedMapOf<String, Boolean>()
        val runtime = linkedMapOf<String, Boolean>()
        var section: String? = null
        var sectionIndent = 0
        var userBlocks = 0
        for (raw in lines.drop(start + 1)) {
            if (raw.isBlank()) continue
            val indent = indentOf(raw)
            if (indent <= baseIndent) break
            val line = raw.trim()
            if (section != null && indent <= sectionIndent) section = null
            if (line.startsWith("User ") && Regex("""^User \d+:""").containsMatchIn(line)) {
                userBlocks++
                if (userBlocks == 1) {
                    Regex("""\benabled=(\d)""").find(line)?.let { enabled = ENABLED[it.groupValues[1]] ?: it.groupValues[1] }
                    Regex("""\bstopped=(true|false)""").find(line)?.let { stopped = it.groupValues[1] == "true" }
                }
                continue
            }
            // Only user 0 (the first user block) counts for what follows a User line.
            if (userBlocks > 1) continue
            when (line) {
                "requested permissions:", "install permissions:", "runtime permissions:" -> {
                    section = line.removeSuffix(":")
                    sectionIndent = indent
                    continue
                }
            }
            if (section != null) {
                when (section) {
                    "requested permissions" -> PLAIN_PERM.matchEntire(line)?.let { requested += it.groupValues[1] }
                    "install permissions" -> PERM_ENTRY.find(line)?.let { install[it.groupValues[1]] = it.groupValues[2] == "true" }
                    "runtime permissions" -> PERM_ENTRY.find(line)?.let { runtime[it.groupValues[1]] = it.groupValues[2] == "true" }
                }
                continue
            }
            if (line.endsWith(":")) {
                // Any other list (declared permissions, usesLibraries, ...) is skipped as a whole.
                section = "other"
                sectionIndent = indent
                continue
            }
            Regex("""\bversionCode=(\d+)""").find(line)?.let { versionCode = versionCode ?: it.groupValues[1] }
            Regex("""\bminSdk=(\d+)""").find(line)?.let { minSdk = minSdk ?: it.groupValues[1] }
            Regex("""\btargetSdk=(\d+)""").find(line)?.let { targetSdk = targetSdk ?: it.groupValues[1] }
            valueAfter(line, "versionName=")?.let { versionName = versionName ?: it }
            valueAfter(line, "firstInstallTime=")?.let { firstInstall = firstInstall ?: it }
            valueAfter(line, "lastUpdateTime=")?.let { lastUpdate = lastUpdate ?: it }
            Regex("""\binstallerPackageName=(\S+)""").find(line)?.let { m ->
                installer = installer ?: m.groupValues[1].takeIf { it != "null" }
            }
        }
        val names = (requested + install.keys + runtime.keys).distinct()
        val permissions = names.map { name ->
            when {
                name in runtime -> AppPermission(name, runtime[name], runtime = true)
                name in install -> AppPermission(name, install[name], runtime = false)
                else -> AppPermission(name, null, runtime = false)
            }
        }.sortedWith(compareByDescending<AppPermission> { it.runtime }.thenBy { it.name })
        return AppDetails(
            packageName, versionName, versionCode, minSdk, targetSdk, firstInstall, lastUpdate, installer,
            enabled, stopped, permissions,
        )
    }

    /** True when the command's output shows no failure. Each tool reports failure in its own words. */
    fun succeeded(action: AppAction, output: String, exitCode: Int?): Boolean {
        if (exitCode != null && exitCode != 0) return false
        val o = output.lowercase()
        if ("exception" in o || "error" in o || "aborted" in o || "unknown package" in o) return false
        return when (action) {
            is AppAction.ClearData -> "success" in o
            is AppAction.Launch -> "events injected: 1" in o
            else -> true
        }
    }

    private fun indentOf(s: String): Int = s.length - s.trimStart().length

    private fun valueAfter(line: String, key: String): String? {
        if (!line.startsWith(key)) return null
        return line.removePrefix(key).trim().takeIf { it.isNotEmpty() && it != "null" }
    }
}

/**
 * Runs app manager actions over any shell: the phone app's own ADB client or the desktop host's `adb`. Opening and
 * force-stopping change nothing that lasts. Granting or revoking a permission asks first. Clearing data erases the
 * app's files and settings for good, so it needs the typed phrase [AppManager.CLEAR_PHRASE].
 */
class AppManagerRunner(private val log: OutputLog, private val approvals: ApprovalCenter) {
    suspend fun details(packageName: String, shell: suspend (String) -> Pair<String, Int?>): AppDetails? {
        val cmd = AppManager.detailsCommand(packageName) ?: run {
            log.warn("Type a package name such as com.example.app.")
            return null
        }
        log.command("adb shell $cmd")
        val details = AppManager.parse(shell(cmd).first, packageName)
        if (details == null) log.warn("$packageName is not installed on the target.")
        else details.rows().forEach { (k, v) -> log.out("$k: $v") }
        return details
    }

    suspend fun act(action: AppAction, source: String = "RootForge OS", shell: suspend (String) -> Pair<String, Int?>): Boolean {
        val cmd = action.command() ?: run {
            log.warn("${action.verb} ${action.packageName}: not a plain package or permission name, nothing was sent.")
            return false
        }
        val asked = when (action) {
            is AppAction.Grant, is AppAction.Revoke -> approvals.request(
                title = "${action.verb} ${action.packageName}",
                lines = listOf("adb shell $cmd", "You can change it back the same way, or in the phone's app settings."),
                source = source,
            )
            is AppAction.ClearData -> approvals.request(
                title = "Clear all data of ${action.packageName}",
                lines = listOf(
                    "adb shell $cmd",
                    "This deletes the app's files, accounts, settings and cache on the target for good. The app stays installed.",
                    "Back up anything you need from the app first. RootForge cannot bring the data back.",
                ),
                source = source,
                phrase = AppManager.CLEAR_PHRASE,
            )
            else -> true
        }
        if (!asked) {
            log.warn("${action.verb} ${action.packageName} was not confirmed; nothing was sent.")
            return false
        }
        log.command("adb shell $cmd")
        val (out, exit) = try {
            shell(cmd)
        } catch (e: Exception) {
            (e.message ?: e.javaClass.simpleName) to -1
        }
        if (out.isNotBlank()) log.out(out.trim().take(2000))
        val ok = AppManager.succeeded(action, out, exit)
        if (ok) log.info("${action.verb} ${action.packageName}: done.") else log.warn("${action.verb} ${action.packageName} failed.")
        return ok
    }
}
