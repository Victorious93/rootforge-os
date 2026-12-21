// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.apps.AppAction
import ai.rootforge.os.processes.ProcessList
import ai.rootforge.os.processes.RunningProcess
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The phone's busiest processes by memory, read with `ps`. Apps among them get a Force stop button. */
@Composable
fun ProcessesCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var list by remember { mutableStateOf<List<RunningProcess>?>(null) }
    val refresh = { actions.adbProcesses { list = it } }

    ForgeCard("Running processes", "What is using the phone's memory right now", Icons.Filled.Memory) {
        ActionButton("Show processes", Icons.Filled.Memory, enabled = ready) { refresh() }
        list?.let { all ->
            if (all.isEmpty()) {
                Text("The phone did not give a process list RootForge could read.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            } else {
                Text(
                    "${all.size} running. The ${minOf(all.size, ProcessList.SHOWN)} using the most memory:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (p in ProcessList.busiest(all)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(p.memoryLabel, p.cpuPercent?.let { "${"%.1f".format(it)}% CPU" }).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        p.packageName?.let { pkg ->
                            ActionButton("Stop", kind = ActionKind.Outline, enabled = ready) {
                                actions.adbAppAction(AppAction.ForceStop(pkg)) { refresh() }
                            }
                        }
                    }
                }
                Text(
                    "Stop force-stops that app until it is opened again. System processes have no Stop button.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
