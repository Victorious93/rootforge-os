// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.storage.StorageReport
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Which apps take the most room on the phone, from `dumpsys diskstats`. Read-only. */
@Composable
fun StorageCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var report by remember { mutableStateOf<StorageReport?>(null) }

    ForgeCard("Storage by app", "Which apps use the most space on the phone", Icons.Filled.Storage) {
        ActionButton("Show storage", Icons.Filled.Storage, enabled = ready) { actions.adbStorage { report = it } }
        report?.let { r ->
            for ((label, value) in r.rows()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (r.apps.isEmpty()) {
                Text(
                    "The phone has no per-app sizes yet. Android measures them about once a day, so try again later.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "The ${minOf(r.apps.size, 25)} biggest of ${r.apps.size} apps. Android measures these about once a day.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (a in r.biggest()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(a.packageName, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(a.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
