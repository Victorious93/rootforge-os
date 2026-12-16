// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.debloat

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.OutputLog

/** The three `pm list packages` listings of the target, already parsed. */
data class DebloatScan(val all: Set<String>, val installed: Set<String>, val disabled: Set<String>) {
    fun rows(showExpert: Boolean): List<DebloatRow> =
        Debloat.rows(DebloatCatalog.entries, all, installed, disabled, showExpert)
}

data class DebloatResult(val done: List<String>, val failed: List<String>, val dryRun: Boolean, val confirmed: Boolean)

/**
 * Runs a debloat plan over any shell: the Android app's own ADB client or the
 * desktop host's `adb`. Same gates on both: dry run by default, a typed phrase for
 * remove and disable, one package at a time, nothing outside the plan.
 */
class DebloatRunner(private val log: OutputLog, private val approvals: ApprovalCenter) {
    suspend fun scan(shell: suspend (String) -> String): DebloatScan {
        val all = Debloat.parsePackageList(shell("pm list packages -u"))
        val installed = Debloat.parsePackageList(shell("pm list packages"))
        val disabled = Debloat.parsePackageList(shell("pm list packages -d"))
        val scan = DebloatScan(all, installed, disabled)
        val listed = scan.rows(showExpert = true).size
        log.info("Debloat scan: ${all.size} packages on the target, $listed on RootForge's list.")
        return scan
    }

    /**
     * [shell] returns the command output and its exit code (null when the transport
     * cannot report one).
     */
    suspend fun apply(
        plan: DebloatPlan.Ready,
        dryRun: Boolean,
        source: String = "RootForge OS",
        shell: suspend (String) -> Pair<String, Int?>,
    ): DebloatResult {
        val labels = plan.steps.map { step ->
            val entry = DebloatCatalog.byPackage[step.packageName]
            if (entry == null) step.packageName else "${entry.label} (${step.packageName})"
        }
        if (dryRun) {
            log.info("Dry run: ${plan.action.verb.lowercase()} ${plan.steps.size} app(s). Nothing is sent to the target.")
            plan.steps.forEach { log.command("adb shell ${it.command}") }
            return DebloatResult(emptyList(), emptyList(), dryRun = true, confirmed = false)
        }
        if (Debloat.needsConfirm(plan.action)) {
            val ok = approvals.request(
                title = "${plan.action.verb} ${plan.steps.size} app(s) on the target",
                lines = labels + listOf(
                    "This acts for user 0 only. The APK stays on the phone, so Restore or a factory reset brings each app back.",
                    "An app another app depends on can break that app until you restore it.",
                ),
                source = source,
                phrase = Debloat.CONFIRM_PHRASE,
            )
            if (!ok) {
                log.warn("${plan.action.verb} was not confirmed; nothing was changed on the target.")
                return DebloatResult(emptyList(), emptyList(), dryRun = false, confirmed = false)
            }
        }
        val done = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (step in plan.steps) {
            log.command("adb shell ${step.command}")
            val (out, exit) = try {
                shell(step.command)
            } catch (e: Exception) {
                (e.message ?: e.javaClass.simpleName) to -1
            }
            if (out.isNotBlank()) log.out(out.trim())
            if ((exit == null || exit == 0) && Debloat.succeeded(out)) done += step.packageName else failed += step.packageName
        }
        log.info("${plan.action.verb}: ${done.size} done, ${failed.size} failed.")
        if (failed.isNotEmpty()) log.warn("Failed: ${failed.joinToString(", ")}")
        return DebloatResult(done, failed, dryRun = false, confirmed = true)
    }
}
