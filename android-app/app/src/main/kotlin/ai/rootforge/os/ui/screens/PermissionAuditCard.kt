// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.privacy.PermissionReport
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** Which apps the user installed may use the camera, microphone, location and other private data. Read-only. */
@Composable
fun PermissionAuditCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var report by remember { mutableStateOf<PermissionReport?>(null) }

    ForgeCard("Permission audit", "Which of your apps can use the camera, microphone, location and more", Icons.Filled.PrivacyTip) {
        ActionButton("Check permissions", Icons.Filled.PrivacyTip, enabled = ready) { actions.adbPermissionAudit { report = it } }
        report?.let { r ->
            Text(
                "${r.apps.size} apps you installed were checked. Apps that came with the phone are left out.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            r.watchList().takeIf { it.isNotEmpty() }?.let {
                Text("Camera, microphone and location together: ${it.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            r.backgroundLocation().takeIf { it.isNotEmpty() }?.let {
                Text("Location all the time: ${it.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            for ((group, apps) in r.byGroup()) {
                Column(Modifier.fillMaxWidth()) {
                    Text("${group.label} (${apps.size})", style = MaterialTheme.typography.bodyMedium)
                    Text(apps.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                "To take a permission back, type the app in App manager above and use Revoke.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
