// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.display.DisplayAction
import ai.rootforge.os.display.DisplayState
import ai.rootforge.os.display.DisplayTweaks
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
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Animation speed, screen density and stay-awake on the connected phone. Every change can be reset here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DisplayTweaksCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var display by remember { mutableStateOf<DisplayState?>(null) }
    var dpi by remember { mutableStateOf("") }
    val apply = { a: DisplayAction -> actions.adbDisplayAction(a) { display = it } }

    ForgeCard("Display tweaks", "Animation speed, screen density and stay awake", Icons.Filled.Tune) {
        ActionButton("Read display settings", Icons.Filled.Tune, enabled = ready) { actions.adbDisplay { display = it } }
        display?.let { d ->
            for ((label, value) in d.rows()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("Animations", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (s in DisplayTweaks.SCALES) {
                    ActionButton(if (s == 0f) "Off" else DisplayTweaks.scaleLabel(s), kind = ActionKind.Outline, enabled = ready) { apply(DisplayAction.Animations(s)) }
                }
            }
            Text("Density", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(
                dpi, { v -> dpi = v.filter(Char::isDigit).take(3) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("dpi (${DisplayTweaks.DENSITY_RANGE.first}-${DisplayTweaks.DENSITY_RANGE.last}; bigger number = smaller text)") },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val n = dpi.toIntOrNull()
                ActionButton("Set density", kind = ActionKind.Outline, enabled = ready && n != null && n in DisplayTweaks.DENSITY_RANGE) { n?.let { apply(DisplayAction.Density(it)) } }
                ActionButton("Reset density", kind = ActionKind.Outline, enabled = ready && d.overrideDensity != null) { apply(DisplayAction.ResetDensity) }
                ActionButton("Reset screen size", kind = ActionKind.Outline, enabled = ready && d.overrideSize != null) { apply(DisplayAction.ResetSize) }
            }
            ActionButton(
                if (d.stayAwake) "Let the screen sleep while charging" else "Keep the screen on while charging",
                kind = ActionKind.Outline, enabled = ready,
            ) { apply(DisplayAction.StayAwake(!d.stayAwake)) }
            Text(
                "Changes take effect at once and stay after a restart. Reset density and Reset screen size put back the phone's own values.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
