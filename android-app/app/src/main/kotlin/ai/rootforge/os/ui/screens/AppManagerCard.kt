// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.apk.ApkBackup
import ai.rootforge.os.apps.AppAction
import ai.rootforge.os.apps.AppDetails
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val PERMISSION_ROWS = 40

/**
 * One app on the connected phone: its details from `dumpsys package`, and open, force stop, grant or revoke a
 * runtime permission, and clear data (typed CLEAR DATA). Shown on the ADB screen on the phone app and the desktop.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppManagerCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var pkg by remember { mutableStateOf("") }
    var details by remember { mutableStateOf<AppDetails?>(null) }
    var looked by remember { mutableStateOf(false) }
    val valid = ApkBackup.isValidPackage(pkg)
    val refresh = { actions.adbAppDetails(pkg) { details = it; looked = true } }

    ForgeCard("App manager", "Details, permissions and actions for one app on the phone", Icons.Filled.Apps) {
        OutlinedTextField(
            pkg, { pkg = it.trim(); details = null; looked = false }, Modifier.fillMaxWidth(),
            label = { Text("Package name, e.g. com.example.app") }, singleLine = true,
            isError = pkg.isNotEmpty() && !valid,
        )
        ActionButton("Show details", Icons.Filled.Apps, enabled = ready && valid) { refresh() }
        UserAppPicker(ready, actions, onPick = { picked ->
            pkg = picked
            actions.adbAppDetails(picked) { details = it; looked = true }
        })
        if (looked && details == null) {
            Text("That app is not installed on the phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        details?.let { d ->
            for ((label, value) in d.rows()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyMedium)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Open", enabled = ready) { actions.adbAppAction(AppAction.Launch(d.packageName)) { refresh() } }
                ActionButton("Force stop", kind = ActionKind.Outline, enabled = ready) {
                    actions.adbAppAction(AppAction.ForceStop(d.packageName)) { refresh() }
                }
                ActionButton("Clear data", kind = ActionKind.Danger, enabled = ready) {
                    actions.adbAppAction(AppAction.ClearData(d.packageName)) { refresh() }
                }
            }
            Text(
                "Clear data deletes the app's files, accounts and settings for good and asks you to type CLEAR DATA. Grant and revoke ask first and can be changed back.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val runtime = d.runtimePermissions
            if (runtime.isNotEmpty()) Text("Runtime permissions", style = MaterialTheme.typography.titleSmall)
            runtime.take(PERMISSION_ROWS).forEach { p ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${p.name.removePrefix("android.permission.")}: ${if (p.granted == true) "granted" else "not granted"}",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (p.granted == true) {
                        ActionButton("Revoke", kind = ActionKind.Outline, enabled = ready) {
                            actions.adbAppAction(AppAction.Revoke(d.packageName, p.name)) { refresh() }
                        }
                    } else {
                        ActionButton("Grant", kind = ActionKind.Outline, enabled = ready) {
                            actions.adbAppAction(AppAction.Grant(d.packageName, p.name)) { refresh() }
                        }
                    }
                }
            }
            if (runtime.size > PERMISSION_ROWS) {
                Text("${runtime.size - PERMISSION_ROWS} more runtime permissions are in the output panel.", style = MaterialTheme.typography.bodySmall)
            }
            val others = d.permissions.filterNot { it.runtime }
            if (others.isNotEmpty()) {
                Text(
                    "${others.size} other permissions are granted when the app is installed and cannot be changed here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
