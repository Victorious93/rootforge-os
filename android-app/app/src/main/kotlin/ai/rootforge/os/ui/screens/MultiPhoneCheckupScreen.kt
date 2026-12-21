package ai.rootforge.os.ui.screens

import ai.rootforge.os.checkup.CheckupMode
import ai.rootforge.os.checkup.MultiPhoneCheckup
import ai.rootforge.os.checkup.MultiPhoneReport
import ai.rootforge.os.checkup.RootState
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

/**
 * Multi-phone check-up: one read-only look at every connected phone at once, with a summary and
 * a card per phone, and the report saved as Markdown or CSV.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultiPhoneCheckupScreen(state: AppUiState, actions: AppActions) {
    var report by remember { mutableStateOf<MultiPhoneReport?>(null) }
    var checked by remember { mutableStateOf(false) }
    var includeThisPhone by remember { mutableStateOf(true) }
    var saved by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val idle = state.busy == null
    val phoneApp = actions.canCheckThisPhone

    ScreenColumn {
        NoticeCard(
            "Checks every connected phone at once: how it is connected, model, Android version, battery and storage, " +
                "whether it can be unlocked in 2026, whether it is rooted, and a Play Integrity estimate. " +
                MultiPhoneCheckup.READ_ONLY_NOTE,
        )

        ForgeCard("Check all phones", "USB, Wireless debugging and fastboot phones" + if (phoneApp) ", plus this phone" else "", Icons.Filled.Search) {
            if (phoneApp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeThisPhone, onCheckedChange = { includeThisPhone = it })
                    Text("Also check this phone (the one running RootForge)", style = MaterialTheme.typography.bodyMedium)
                }
            }
            ActionButton(if (checked) "Check all phones again" else "Check all phones", Icons.Filled.Devices, ActionKind.Primary, enabled = idle) {
                saved = null
                copied = null
                actions.multiPhoneCheckup(phoneApp && includeThisPhone) {
                    report = it
                    checked = true
                }
            }
            if (!checked) {
                Text("Plug the phones in, then tap Check all phones.", style = MaterialTheme.typography.bodySmall)
            }
        }

        val r = report ?: return@ScreenColumn
        val s = r.summary
        ForgeCard("Summary", "Checked " + r.generatedAt, Icons.Filled.Devices) {
            KeyValueRow("Phones checked", s.total.toString())
            KeyValueRow("Running Android", s.android.toString())
            KeyValueRow("In fastboot", s.fastboot.toString())
            KeyValueRow("In recovery", s.recovery.toString())
            KeyValueRow("Seen but not reachable", s.notReachable.toString())
            KeyValueRow("Rooted", s.rooted.toString())
            KeyValueRow("Can be unlocked in 2026", s.unlockable.toString())
            KeyValueRow("Need attention", s.needsAttention.toString())
            KeyValueRow("Ready", s.ready.toString())
            Text(MultiPhoneCheckup.INTEGRITY_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (s.total == 0) {
                Text("No phones were found. Plug a phone in with USB debugging turned on, then check again.", style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (s.total > 0) {
            ForgeCard("Save the report", "Saved in the library folder, which is also listed on Flash Tools.", Icons.Filled.Save) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("Export Markdown", Icons.Filled.Save, ActionKind.Outline, enabled = idle) {
                        actions.saveCheckupReport(r, false) { saved = it.file.absolutePath }
                    }
                    ActionButton("Export CSV", Icons.Filled.Save, ActionKind.Outline, enabled = idle) {
                        actions.saveCheckupReport(r, true) { saved = it.file.absolutePath }
                    }
                    ActionButton("Copy Markdown", Icons.Filled.ContentCopy, ActionKind.Outline) {
                        clipboard.setText(AnnotatedString(MultiPhoneCheckup.toMarkdown(r)))
                        copied = "Markdown report copied."
                    }
                    ActionButton("Copy CSV", Icons.Filled.ContentCopy, ActionKind.Outline) {
                        clipboard.setText(AnnotatedString(MultiPhoneCheckup.toCsv(r)))
                        copied = "CSV report copied."
                    }
                }
                saved?.let { Text("Saved to: " + it, style = MaterialTheme.typography.bodySmall) }
                copied?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(
                    "CSV opens in a spreadsheet app. Serial numbers show only their last four characters.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        r.phones.forEach { p ->
            ForgeCard("Phone " + p.number + ": " + p.name, p.mode.label, Icons.Filled.PhoneAndroid) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(p.mode.label, if (p.mode.runsAndroid) ForgeColors.Ok else MaterialTheme.colorScheme.primary)
                    if (p.root == RootState.ROOTED) StatusPill("Rooted", MaterialTheme.colorScheme.secondary)
                    if (p.needsAttention) StatusPill("Needs attention", ForgeColors.Warn)
                }
                p.rows().forEach { (k, v) -> KeyValueRow(k, v) }
                p.unlock?.let { Text(it.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                p.healthWarnings.forEach { NoticeCard(it) }
                p.problems.forEach { NoticeCard(it) }
            }
        }
    }
}
