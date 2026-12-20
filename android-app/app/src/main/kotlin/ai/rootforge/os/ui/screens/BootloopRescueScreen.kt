package ai.rootforge.os.ui.screens

import ai.rootforge.os.rescue.BootloopRescuePlanner
import ai.rootforge.os.rescue.ModuleFix
import ai.rootforge.os.rescue.RescueBackup
import ai.rootforge.os.rescue.RescueDetection
import ai.rootforge.os.rescue.RescueMode
import ai.rootforge.os.rescue.RescueStep
import ai.rootforge.os.rescue.SlotSwitchPlanner
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.KeyValueRow
import ai.rootforge.os.ui.NoticeCard
import ai.rootforge.os.ui.ScreenColumn
import ai.rootforge.os.ui.StatusPill
import ai.rootforge.os.ui.theme.ForgeColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
private fun StepsList(steps: List<RescueStep>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEach { s ->
            Column {
                Text("${s.number}. ${s.title}", style = MaterialTheme.typography.titleSmall)
                Text(s.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Bootloop rescue: plain-words steps, lowest risk first, for a phone that keeps restarting
 * (a "bootloop": it starts, fails, and starts again without reaching the home screen).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BootloopRescueScreen(state: AppUiState, actions: AppActions) {
    var detection by remember { mutableStateOf<RescueDetection?>(null) }
    var backups by remember { mutableStateOf<List<RescueBackup>>(emptyList()) }
    var checked by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }
    val idle = state.busy == null

    fun recheck() {
        actions.rescueCheck { d, b ->
            detection = d
            backups = b
            checked = true
            if (chosen == null || b.none { it.fileName == chosen && it.usable }) {
                chosen = b.firstOrNull { it.usable && it.matchesPhone }?.fileName ?: b.firstOrNull { it.usable }?.fileName
            }
        }
    }

    ScreenColumn {
        NoticeCard(
            "A bootloop is when a phone keeps restarting and never reaches the home screen. " +
                "Try the steps below from top to bottom: the first ones are the safest and keep your photos and files.",
        )

        ForgeCard("Check the phone", "Reads which mode the phone is in. Nothing is changed.", Icons.Filled.Search) {
            ActionButton(if (checked) "Check phone again" else "Check phone", Icons.Filled.Refresh, ActionKind.Primary, enabled = idle) { recheck() }
            val d = detection
            if (d == null) {
                Text(
                    if (checked) "Checking..." else "Plug the phone in, then tap Check phone. If it is not found, go to step 4.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                KeyValueRow("Phone is in", d.mode.label)
                Text(d.mode.plain, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                d.identity?.let { id ->
                    val name = listOfNotNull(id.codename, id.product).distinct().joinToString(" / ")
                    if (name.isNotEmpty()) KeyValueRow("Model name", name)
                }
                if (d.adbReachable) {
                    KeyValueRow("Root access over ADB", if (d.rootShell) "yes" else "no")
                    if (d.moduleNames.isNotEmpty()) KeyValueRow("Root add-ons found", d.moduleNames.joinToString(", "))
                }
                if (d.mode == RescueMode.FASTBOOT) {
                    KeyValueRow("Boot copy in use (slot)", d.currentSlot?.uppercase() ?: "unknown")
                    KeyValueRow("Two boot copies (A/B)", if (d.abDevice) "yes" else "no or unknown")
                    d.bootloaderUnlocked?.let { KeyValueRow("Bootloader", if (it) "unlocked" else "LOCKED") }
                }
                d.notes.forEach { NoticeCard(it) }
            }
        }

        val d = detection
        val plan = d?.let { BootloopRescuePlanner.plan(it, backups) }.orEmpty()
        fun action(order: Int) = plan.firstOrNull { it.order == order }

        // 1. Modules
        val a1 = action(1)
        ForgeCard("1. " + BootloopRescuePlanner.SAFE_MODE_TITLE, a1?.risk ?: "Lowest risk: keeps your data", Icons.Filled.Block) {
            Text(
                a1?.summary ?: "Start with this if the phone began restarting after a root add-on (module) was installed or updated. " +
                    "A module is an add-on for rooted phones that runs while the phone starts.",
                style = MaterialTheme.typography.bodyMedium,
            )
            StepsList(a1?.steps ?: BootloopRescuePlanner.safeModeSteps())
            a1?.whyNot?.let { NoticeCard(it) }
            if (d != null && d.adbReachable && d.rootShell) {
                Text(
                    "ADB works on this phone and RootForge has root access, so it can turn the add-ons off for you. You will be asked to type a confirmation first.",
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("Turn off all root add-ons", Icons.Filled.Block, ActionKind.Danger, enabled = idle) {
                        actions.rescueFixModules(ModuleFix.DISABLE_ALL)
                    }
                    if (d.hasMagisk) {
                        ActionButton("Remove all Magisk add-ons", Icons.Filled.Block, ActionKind.Danger, enabled = idle) {
                            actions.rescueFixModules(ModuleFix.MAGISK_REMOVE_ALL)
                        }
                    }
                }
                Text(
                    "\"Turn off\" keeps the add-ons installed but stops them running (you can turn them back on later). " +
                        "\"Remove\" deletes Magisk's add-ons.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 2. Restore stock
        val a2 = action(2)
        ForgeCard("2. " + BootloopRescuePlanner.RESTORE_TITLE, a2?.risk ?: "Low risk: keeps your data", Icons.Filled.Restore) {
            Text(
                a2?.summary ?: "Writes back the unchanged startup file (boot or init_boot: the file the phone loads first when it starts) " +
                    "that One-Tap Root saved before rooting. Only works if the bootloader (the phone's startup lock) is already unlocked.",
                style = MaterialTheme.typography.bodyMedium,
            )
            a2?.whyNot?.let { NoticeCard(it) }
            if (checked && backups.isEmpty()) {
                Text("No saved original startup files in the library.", style = MaterialTheme.typography.bodySmall)
            }
            backups.forEach { b ->
                val selected = b.fileName == chosen
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(b.fileName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
                        StatusPill(if (b.usable) "Verified" else "Not usable", if (b.usable) ForgeColors.Ok else ForgeColors.Warn)
                        if (b.matchesPhone) StatusPill("This phone", MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        "Startup file: ${b.partition} · saved for ${b.codename ?: b.product ?: "unknown"} · " +
                            if (b.fromOneTapRoot) "from One-Tap Root" else "has a safety file",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("SHA-256 fingerprint: ${b.sha256.take(16)}...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(b.message, style = MaterialTheme.typography.bodySmall)
                    if (b.usable && !selected) {
                        ActionButton("Use this file", Icons.Filled.Restore, ActionKind.Outline, enabled = idle) { chosen = b.fileName }
                    }
                    if (selected) StatusPill("Selected", MaterialTheme.colorScheme.secondary)
                }
            }
            val pick = backups.firstOrNull { it.fileName == chosen && it.usable }
            if (pick != null) {
                val canWrite = d != null && d.mode != RescueMode.NOT_DETECTED && d.mode != RescueMode.EDL && d.mode != RescueMode.ADB_NOT_ALLOWED
                ActionButton(
                    "Put back ${pick.partition} (type RESCUE ${pick.partition})",
                    Icons.Filled.Restore, ActionKind.Danger, enabled = idle && canWrite,
                ) { actions.rescueRestore(pick.fileName) }
                Text(
                    "RootForge checks the file's fingerprint and safety file again, and that it belongs to this phone, before writing. " +
                        "If the phone is still in Android or recovery, it restarts it into fastboot first.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 3. Slot switch
        val a3 = action(3)
        ForgeCard("3. " + BootloopRescuePlanner.SLOT_TITLE, a3?.risk ?: "Medium risk", Icons.Filled.SwapHoriz) {
            Text(
                a3?.summary ?: "Many newer phones keep two copies of the system (slot A and slot B). If an update or a write went wrong on one, the other may still start.",
                style = MaterialTheme.typography.bodyMedium,
            )
            a3?.whyNot?.let { NoticeCard(it) }
            if (d != null && d.abDevice) {
                val sp = SlotSwitchPlanner.plan(d)
                sp.lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                val target = sp.targetSlot
                if (sp.allowed && target != null) {
                    ActionButton(
                        "Switch to boot copy ${target.uppercase()} (type SLOT $target)",
                        Icons.Filled.SwapHoriz, ActionKind.Danger, enabled = idle,
                    ) { actions.rescueSwitchSlot() }
                }
            }
        }

        // 4. Not found
        ForgeCard("4. " + BootloopRescuePlanner.NOT_FOUND_TITLE, "No risk: checks only", Icons.Filled.HealthAndSafety) {
            Text(
                "If RootForge cannot see the phone, work through the checklist below, then try the button steps.",
                style = MaterialTheme.typography.bodyMedium,
            )
            StepsList(BootloopRescuePlanner.notFoundSteps())
        }
        DeviceNotFoundHelperSection(state, actions)
    }
}
