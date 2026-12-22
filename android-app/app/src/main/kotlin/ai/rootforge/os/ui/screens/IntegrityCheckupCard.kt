// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.integrity.EstimateKind
import ai.rootforge.os.integrity.IntegrityCheckup
import ai.rootforge.os.integrity.PlayIntegrityCheckup
import ai.rootforge.os.integrity.SignalTone
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.NoticeCard
import ai.rootforge.os.ui.StatusPill
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private const val CYAN = 0xFF00E5FF
private const val PINK = 0xFFFF2BD6
private const val AMBER = 0xFFFFD166

/**
 * Read-only Play Integrity check-up: estimates from signs read on the phone, never a live Google answer.
 * Shown on the ADB screen (next to Phone health) and on the Root screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntegrityCheckupCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var connected by remember { mutableStateOf<IntegrityCheckup?>(null) }
    var local by remember { mutableStateOf<IntegrityCheckup?>(null) }

    ForgeCard(
        "Play Integrity check-up",
        "Read-only estimate of whether banking, wallet and streaming apps are likely to trust this phone",
        Icons.Filled.Security,
    ) {
        Text(
            "Play Integrity is Google's check that a phone is a genuine, unchanged Android phone. Apps ask for it at three levels.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        NoticeCard(PlayIntegrityCheckup.ESTIMATE_NOTE)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ActionButton("Check connected phone", Icons.Filled.Security, ActionKind.Primary, enabled = ready) {
                actions.integrityCheckup(false) { connected = it }
            }
            if (actions.canCheckThisPhone) {
                ActionButton("Check this phone", Icons.Filled.Security, ActionKind.Outline) {
                    actions.integrityCheckup(true) { local = it }
                }
            }
        }
        if (!ready) {
            Text(
                "To check another phone, connect it with USB debugging on the Dashboard first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        connected?.let {
            Text("Connected phone", style = MaterialTheme.typography.titleSmall, color = Color(CYAN))
            IntegrityCheckupView(it)
        }
        local?.let {
            Text("This phone", style = MaterialTheme.typography.titleSmall, color = Color(CYAN))
            IntegrityCheckupView(it)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntegrityCheckupView(report: IntegrityCheckup) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        report.estimates.forEach { e ->
            val color = when (e.kind) {
                EstimateKind.LIKELY_PASS -> Color(CYAN)
                EstimateKind.LIKELY_FAIL -> Color(PINK)
                EstimateKind.UNSURE -> Color(AMBER)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(e.level.label, style = MaterialTheme.typography.titleSmall)
                StatusPill("${e.kind.label} (estimate)", color)
            }
            Text(e.level.plainMeaning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            e.reasons.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }

        Text("What RootForge read", style = MaterialTheme.typography.titleSmall, color = Color(CYAN))
        report.signals.forEach { s ->
            val color = when (s.tone) {
                SignalTone.GOOD -> Color(CYAN)
                SignalTone.BAD -> Color(PINK)
                SignalTone.CAUTION -> Color(AMBER)
                SignalTone.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    StatusPill(s.value, color)
                }
                Text(s.meaning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        NoticeCard(PlayIntegrityCheckup.HONEST_LIMIT)
        Text(
            PlayIntegrityCheckup.READ_ONLY_NOTE,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
