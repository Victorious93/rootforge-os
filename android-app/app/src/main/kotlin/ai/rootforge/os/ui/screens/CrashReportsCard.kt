// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.crash.CrashGroup
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow

/** Which apps crashed since the phone last restarted, from Android's crash log buffer. Read-only. */
@Composable
fun CrashReportsCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var groups by remember { mutableStateOf<List<CrashGroup>?>(null) }
    var open by remember { mutableStateOf<String?>(null) }

    ForgeCard("Crash reports", "Which apps crashed, and the error each one hit", Icons.Filled.BugReport) {
        ActionButton("Find crashes", Icons.Filled.BugReport, enabled = ready) { actions.adbCrashes { groups = it; open = null } }
        groups?.let { all ->
            if (all.isEmpty()) {
                Text(
                    "No crashes in the phone's crash log. The log is cleared when the phone restarts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (g in all) {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "${g.process} · ${g.count} crash${if (g.count == 1) "" else "es"} · last ${g.latest.time}",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${g.latest.kind.label}: ${g.latest.summary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (g.latest.frames.isNotEmpty()) {
                        if (open == g.process) {
                            for (f in g.latest.frames) Text(f, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace))
                            ActionButton("Hide stack", kind = ActionKind.Outline) { open = null }
                        } else {
                            ActionButton("Show stack", kind = ActionKind.Outline) { open = g.process }
                        }
                    }
                }
            }
        }
    }
}
