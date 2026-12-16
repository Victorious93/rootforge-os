// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.debloat.Debloat
import ai.rootforge.os.debloat.DebloatAction
import ai.rootforge.os.debloat.DebloatPlan
import ai.rootforge.os.debloat.DebloatRow
import ai.rootforge.os.debloat.DebloatScan
import ai.rootforge.os.debloat.PackageState
import ai.rootforge.os.debloat.RemovalLevel
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.NoticeCard
import ai.rootforge.os.ui.ScreenColumn
import ai.rootforge.os.ui.StatusPill
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Removes, disables or restores preinstalled apps on the USB target, for user 0 only.
 * Same gates as every other write: dry run by default, a typed phrase, nothing off the list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebloatScreen(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var scan by remember { mutableStateOf<DebloatScan?>(null) }
    var showExpert by remember { mutableStateOf(false) }
    var dryRun by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var refusal by remember { mutableStateOf<List<String>>(emptyList()) }

    fun rescan() {
        actions.debloatScan { scan = it; selected = emptySet(); refusal = emptyList() }
    }

    fun run(action: DebloatAction) {
        val rows = scan?.rows(showExpert = true).orEmpty().filter { it.entry.packageName in selected }
        when (val plan = Debloat.plan(action, rows, allowExpert = showExpert)) {
            is DebloatPlan.Refused -> refusal = plan.reasons
            is DebloatPlan.Ready -> {
                refusal = emptyList()
                actions.debloatApply(plan, dryRun) { if (!dryRun) rescan() }
            }
        }
    }

    ScreenColumn {
        ModeNotice(state, TargetMode.ADB, "Connect a target with USB debugging enabled from the Dashboard.")

        ForgeCard("Debloat", "Remove preinstalled apps for this user, and bring them back", Icons.Filled.CleaningServices) {
            Text(
                "RootForge only offers apps on its own list. Each one is removed for user 0: the APK stays on the phone, " +
                    "so Restore or a factory reset brings it back. Removing or disabling needs the typed phrase ${Debloat.CONFIRM_PHRASE}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ActionButton("Scan apps", Icons.Filled.Refresh, ActionKind.Primary, enabled = ready) { rescan() }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = dryRun, onCheckedChange = { dryRun = it })
                Text(if (dryRun) "Dry run: only show the commands" else "Live: change the target", style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = showExpert, onCheckedChange = { showExpert = it; if (!it) selected = selected.filterTo(mutableSetOf()) { pkg -> scan?.rows(false).orEmpty().any { r -> r.entry.packageName == pkg } } })
                Text("Show expert rows", style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (refusal.isNotEmpty()) {
            NoticeCard(refusal.joinToString("\n"), danger = true)
        }

        val rows = scan?.rows(showExpert).orEmpty()
        if (scan != null) {
            ForgeCard("Apps on this phone", "${rows.size} on RootForge's list, ${selected.size} picked") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("Remove", kind = ActionKind.Danger, enabled = ready && selected.isNotEmpty()) { run(DebloatAction.REMOVE) }
                    ActionButton("Disable", kind = ActionKind.Tonal, enabled = ready && selected.isNotEmpty()) { run(DebloatAction.DISABLE) }
                    ActionButton("Restore", kind = ActionKind.Outline, enabled = ready && selected.isNotEmpty()) { run(DebloatAction.RESTORE) }
                }
                if (rows.isEmpty()) {
                    Text("None of the apps on RootForge's list are on this phone.", style = MaterialTheme.typography.bodySmall)
                }
                rows.forEach { row -> DebloatRowItem(row, row.entry.packageName in selected) { on ->
                    selected = if (on) selected + row.entry.packageName else selected - row.entry.packageName
                } }
            }
        }
    }
}

@Composable
private fun DebloatRowItem(row: DebloatRow, checked: Boolean, onChecked: (Boolean) -> Unit) {
    val locked = row.entry.level == RemovalLevel.UNSAFE && row.state == PackageState.INSTALLED
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Checkbox(checked = checked, onCheckedChange = onChecked, enabled = !locked)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(row.entry.label, style = MaterialTheme.typography.titleSmall)
                StatusPill(row.entry.level.label, levelColor(row.entry.level))
                StatusPill(stateLabel(row.state), MaterialTheme.colorScheme.outline)
            }
            Text("${row.entry.packageName} · ${row.entry.maker}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(row.entry.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun stateLabel(state: PackageState) = when (state) {
    PackageState.INSTALLED -> "Installed"
    PackageState.DISABLED -> "Disabled"
    PackageState.REMOVED -> "Removed"
    PackageState.ABSENT -> "Not here"
}

private fun levelColor(level: RemovalLevel) = when (level) {
    RemovalLevel.RECOMMENDED -> Color(0xFF2E7D32)
    RemovalLevel.ADVANCED -> Color(0xFFF9A825)
    RemovalLevel.EXPERT -> Color(0xFFE65100)
    RemovalLevel.UNSAFE -> Color(0xFFC62828)
}
