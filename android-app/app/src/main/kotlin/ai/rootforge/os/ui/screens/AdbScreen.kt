package ai.rootforge.os.ui.screens

import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.FilePickerField
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.ScreenColumn
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AssistChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val BROWSE_LIMIT = 200

private val QUICK_COMMANDS = listOf(
    "getprop ro.product.model" to "Model",
    "pm list packages -3" to "User apps",
    "dumpsys battery" to "Battery",
    "df -h" to "Storage",
    "uname -a" to "Kernel",
    "id" to "Identity",
    "ls /sdcard" to "List /sdcard",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdbScreen(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var command by rememberSaveable { mutableStateOf("") }
    var apk by remember { mutableStateOf<LibraryFile?>(null) }
    var pushFile by remember { mutableStateOf<LibraryFile?>(null) }
    var remotePath by rememberSaveable { mutableStateOf("/sdcard/Download/") }
    var pullPath by rememberSaveable { mutableStateOf("/sdcard/Download/") }
    var zip by remember { mutableStateOf<LibraryFile?>(null) }
    var health by remember { mutableStateOf<ai.rootforge.os.health.HealthReport?>(null) }
    var computerPort by rememberSaveable { mutableStateOf("") }
    var phonePort by rememberSaveable { mutableStateOf("") }
    var forwards by remember { mutableStateOf<List<ai.rootforge.os.forward.ForwardRule>?>(null) }
    var browsePath by rememberSaveable { mutableStateOf("/sdcard") }
    var browsed by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<ai.rootforge.os.files.RemoteEntry>>(emptyList()) }
    val openDir: (String) -> Unit = { dir ->
        browsePath = dir
        actions.adbListDir(dir) { found -> entries = found; browsed = dir }
    }
    var backupPackage by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("") }

    ScreenColumn {
        ModeNotice(state, TargetMode.ADB, "Connect a target with USB debugging enabled from the Dashboard.")

        ForgeCard("Shell", "Run a command on the target", Icons.Filled.Terminal) {
            OutlinedTextField(command, { command = it }, Modifier.fillMaxWidth(), label = { Text("Command") }, singleLine = true)
            ActionButton("Run", Icons.Filled.PlayArrow, ActionKind.Primary, enabled = ready && command.isNotBlank()) { actions.adbShell(command.trim()) }
            if (state.terminalHandoff) {
                ActionButton("Open full terminal", Icons.Filled.Terminal, ActionKind.Outline, enabled = state.terminalApp.isNotEmpty()) { actions.openTerminalApp() }
                if (state.terminalApp.isEmpty()) {
                    Text("No terminal app is set. Choose one in Settings (Termux is com.termux).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QUICK_COMMANDS.forEach { (cmd, label) ->
                    AssistChip(onClick = { command = cmd; if (ready) actions.adbShell(cmd) }, label = { Text(label) })
                }
            }
        }

        ForgeCard("Install APK", "Pushes the file and runs pm install -r", Icons.Filled.Android) {
            FilePickerField("APK", state.library, apk, actions, { apk = it }, listOf(".apk"))
            ActionButton("Install on target", Icons.Filled.Download, ActionKind.Primary, enabled = ready && apk != null) { apk?.let(actions::adbInstall) }
        }

        ForgeCard("Push and pull files", icon = Icons.Filled.FolderOpen) {
            FilePickerField("File to push", state.library, pushFile, actions, { pushFile = it })
            OutlinedTextField(remotePath, { remotePath = it }, Modifier.fillMaxWidth(), label = { Text("Target path (absolute)") }, singleLine = true)
            ActionButton("Push", Icons.Filled.Upload, enabled = ready && pushFile != null && remotePath.startsWith("/")) {
                pushFile?.let { f -> actions.adbPush(f, if (remotePath.endsWith("/")) remotePath + f.name else remotePath) }
            }
            OutlinedTextField(pullPath, { pullPath = it }, Modifier.fillMaxWidth(), label = { Text("Path to pull from target") }, singleLine = true)
            ActionButton("Pull into library", Icons.Filled.Download, enabled = ready && pullPath.startsWith("/") && !pullPath.endsWith("/")) {
                actions.adbPull(pullPath, pullPath.substringAfterLast('/'))
            }
        }

        ForgeCard("Back up an app", "Copies its APK files into the library (no app data)", Icons.Filled.Android) {
            OutlinedTextField(
                backupPackage, { backupPackage = it.trim() }, Modifier.fillMaxWidth(),
                label = { Text("Package name, e.g. com.example.app") }, singleLine = true,
                isError = backupPackage.isNotEmpty() && !ai.rootforge.os.apk.ApkBackup.isValidPackage(backupPackage),
            )
            Text(
                "Type a package name or pick one with List user apps. An app split into several APKs is saved as several files; keep them together.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ActionButton("Back up APK", Icons.Filled.Download, enabled = ready && ai.rootforge.os.apk.ApkBackup.isValidPackage(backupPackage)) {
                actions.adbBackupApk(backupPackage)
            }
            UserAppPicker(ready, actions, onPick = { backupPackage = it }) { all ->
                ActionButton("Back up all ${all.size} user apps", Icons.Filled.Download, enabled = ready) { actions.adbBackupAllApks(all) }
                Text(
                    "Saves every user app's APK files into the library, one app at a time. Large apps take space; app data is not included.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        RemoteKeysCard(state, actions)

        AppManagerCard(state, actions)

        ProcessesCard(state, actions)

        PropertiesCard(state, actions)

        ForgeCard("Phone health", "Battery and storage of the connected phone", Icons.Filled.BatteryFull) {
            ActionButton("Check", Icons.Filled.BatteryFull, enabled = ready) { actions.adbHealth { health = it } }
            health?.let { report ->
                for ((label, value) in report.rows()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                for (w in report.warnings()) Text(w, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }

        NetworkCard(state, actions)

        StorageCard(state, actions)

        DisplayTweaksCard(state, actions)

        CrashReportsCard(state, actions)

        PermissionAuditCard(state, actions)

        AppListExportCard(state, actions)

        IntegrityCheckupCard(state, actions)

        if (state.portForward) {
            ForgeCard("Port forwarding", "Reach a port on the phone from this computer, or the other way round", Icons.Filled.SwapHoriz) {
                val pf = ai.rootforge.os.forward.PortForward
                val computer = pf.endpoint(computerPort)
                val phone = pf.endpoint(phonePort)
                OutlinedTextField(
                    computerPort, { computerPort = it.trim() }, Modifier.fillMaxWidth(),
                    label = { Text("This computer (port)") }, singleLine = true,
                    isError = computerPort.isNotEmpty() && !pf.isValidEndpoint(computer, phoneSide = false),
                )
                OutlinedTextField(
                    phonePort, { phonePort = it.trim() }, Modifier.fillMaxWidth(),
                    label = { Text("Phone (port, or localabstract:name)") }, singleLine = true,
                    isError = phonePort.isNotEmpty() && !pf.isValidEndpoint(phone, phoneSide = true),
                )
                val valid = pf.isValidEndpoint(computer, phoneSide = false) && pf.isValidEndpoint(phone, phoneSide = true)
                val tcpPhone = phone.startsWith("tcp:")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("Computer to phone", enabled = ready && valid) {
                        actions.portForwardAdd(false, computer, phone) { forwards = it }
                    }
                    ActionButton("Phone to computer", enabled = ready && valid && tcpPhone) {
                        actions.portForwardAdd(true, phone, computer) { forwards = it }
                    }
                    ActionButton("List", enabled = ready) { actions.portForwardList { forwards = it } }
                }
                val rules = forwards
                if (rules != null && rules.isEmpty()) Text("No forwards for this phone.", style = MaterialTheme.typography.bodySmall)
                for (rule in rules.orEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        val text = if (rule.reverse) "Phone ${rule.local} → computer ${rule.remote}" else "Computer ${rule.local} → phone ${rule.remote}"
                        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        ActionButton("Remove", enabled = ready) { actions.portForwardRemove(rule) { forwards = it } }
                    }
                }
            }
        }

        ForgeCard("Browse files", "Look through the target's folders and pull a file into the library", Icons.Filled.FolderOpen) {
            OutlinedTextField(
                browsePath, { browsePath = it }, Modifier.fillMaxWidth(),
                label = { Text("Folder on the target") }, singleLine = true,
                isError = browsePath.isNotEmpty() && !ai.rootforge.os.files.RemoteFiles.isValidPath(browsePath),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Open", Icons.Filled.FolderOpen, enabled = ready && ai.rootforge.os.files.RemoteFiles.isValidPath(browsePath)) { openDir(browsePath) }
                ActionButton("Up", enabled = ready && ai.rootforge.os.files.RemoteFiles.parent(browsePath) != null) {
                    ai.rootforge.os.files.RemoteFiles.parent(browsePath)?.let(openDir)
                }
            }
            val shownDir = browsed
            if (shownDir != null) {
                if (entries.isEmpty()) {
                    Text("Nothing here, or the target does not let this app read it.", style = MaterialTheme.typography.bodySmall)
                }
                for (e in entries.take(BROWSE_LIMIT)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        val detail = when {
                            e.isDirectory -> "folder"
                            e.isLink -> "link"
                            else -> e.size?.let { ai.rootforge.os.core.humanSize(it) } ?: "special"
                        }
                        Text("${e.name}  ·  $detail", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        when {
                            e.isDirectory || e.isLink -> ActionButton("Open", enabled = ready) { openDir(ai.rootforge.os.files.RemoteFiles.child(shownDir, e.name)) }
                            e.isFile -> ActionButton("Pull", Icons.Filled.Download, enabled = ready) {
                                actions.adbPull(ai.rootforge.os.files.RemoteFiles.child(shownDir, e.name), ai.rootforge.os.files.RemoteFiles.saveName(e.name))
                            }
                        }
                    }
                }
                if (entries.size > BROWSE_LIMIT) {
                    Text("Showing the first $BROWSE_LIMIT of ${entries.size}. Type a deeper folder to see more.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        ForgeCard("Sideload", "For a target in recovery with Apply update from ADB selected", Icons.Filled.SystemUpdate) {
            FilePickerField("Update or module zip", state.library, zip, actions, { zip = it }, listOf(".zip"))
            ActionButton("Sideload", Icons.Filled.SystemUpdate, ActionKind.Primary, enabled = ready && zip != null) { zip?.let(actions::adbSideload) }
        }

        ForgeCard("Reboot", icon = Icons.Filled.PowerSettingsNew) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("System", enabled = ready) { actions.adbReboot("") }
                ActionButton("Recovery", enabled = ready) { actions.adbReboot("recovery") }
                ActionButton("Bootloader", enabled = ready) { actions.adbReboot("bootloader") }
                ActionButton("Fastbootd", enabled = ready) { actions.adbReboot("fastboot") }
                ActionButton("Sideload", enabled = ready) { actions.adbReboot("sideload") }
                ActionButton("EDL", kind = ActionKind.Danger, enabled = ready) { actions.adbReboot("edl") }
            }
        }

        ForgeCard("Logcat", "Streams into the output panel", Icons.Filled.Terminal) {
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter (optional, e.g. *:W or ActivityManager:I *:S)") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.logcatRunning) ActionButton("Stop", Icons.Filled.Stop, ActionKind.Danger) { actions.stopLogcat() }
                else ActionButton("Start", Icons.Filled.PlayArrow, ActionKind.Primary, enabled = ready) { actions.startLogcat(filter.trim()) }
            }
        }
    }
}
