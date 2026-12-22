// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.network.NetworkReport
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The phone's addresses and Wi-Fi link, and whether it reaches the internet and resolves names. Read-only. */
@Composable
fun NetworkCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var report by remember { mutableStateOf<NetworkReport?>(null) }

    ForgeCard("Network check-up", "Addresses, Wi-Fi signal and an internet test on the phone", Icons.Filled.Wifi) {
        ActionButton("Check network", Icons.Filled.Wifi, enabled = ready) { actions.adbNetwork { report = it } }
        report?.let { r ->
            for ((label, value) in r.rows()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyMedium)
                }
            }
            for (w in r.warnings()) Text(w, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}
