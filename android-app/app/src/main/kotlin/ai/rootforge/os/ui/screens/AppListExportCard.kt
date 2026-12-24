// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Saves every package on the phone to a CSV in the library, for a spreadsheet or to compare two phones. */
@Composable
fun AppListExportCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var saved by remember { mutableStateOf<String?>(null) }

    ForgeCard("Export app list", "Every app on the phone as a spreadsheet file (CSV)", Icons.Filled.TableChart) {
        ActionButton("Export app list", Icons.Filled.TableChart, enabled = ready) { actions.adbExportApps { saved = it.name } }
        Text(
            "One row per app: whether you installed it, whether it is disabled, version, the store that installed it, user id and APK path. Saved in the library; nothing on the phone changes.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        saved?.let { Text("Saved as $it in the library.", style = MaterialTheme.typography.bodyMedium) }
    }
}
