// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.remote.RemoteKey
import ai.rootforge.os.remote.RemoteText
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/** Press keys on the phone and type text into whatever field has focus there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteKeysCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var text by remember { mutableStateOf("") }
    var hidden by remember { mutableStateOf(true) }
    val problem = if (text.isEmpty()) null else RemoteText.problem(text)

    ForgeCard("Remote keys", "Press buttons and type on the phone from here", Icons.Filled.Keyboard) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (key in RemoteKey.entries) {
                ActionButton(key.label, kind = ActionKind.Outline, enabled = ready) { actions.adbKey(key) }
            }
        }
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth(),
            label = { Text("Text to type on the phone") }, singleLine = true,
            visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
            isError = problem != null,
            supportingText = { problem?.let { Text(it) } },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Type it", Icons.Filled.Keyboard, enabled = ready && text.isNotEmpty() && problem == null) {
                actions.adbTypeText(text)
                text = ""
            }
            ActionButton(if (hidden) "Show text" else "Hide text", kind = ActionKind.Outline) { hidden = !hidden }
        }
        Text(
            "Tap a text field on the phone first. The text is hidden here and is not written to the log, so a long password can be typed this way. Plain ASCII only.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
