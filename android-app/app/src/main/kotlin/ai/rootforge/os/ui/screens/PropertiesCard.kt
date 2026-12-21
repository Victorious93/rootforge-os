// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.props.PhoneProperties
import ai.rootforge.os.props.PhoneProperty
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** The phone's system properties from `getprop`, searchable. Serial and IMEI values are masked. Read-only. */
@Composable
fun PropertiesCard(state: AppUiState, actions: AppActions) {
    val ready = state.ready(TargetMode.ADB)
    var props by remember { mutableStateOf<List<PhoneProperty>?>(null) }
    var query by remember { mutableStateOf("") }

    ForgeCard("Phone properties", "Search the phone's system settings (getprop), read-only", Icons.Filled.Info) {
        ActionButton("Read properties", Icons.Filled.Info, enabled = ready) { actions.adbProperties { props = it } }
        props?.let { all ->
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(),
                label = { Text("Search, e.g. model, patch, verifiedboot") }, singleLine = true,
            )
            val found = PhoneProperties.search(all, query)
            Text(
                "${found.size} of ${all.size} properties" + if (found.size > PhoneProperties.SHOWN) ", first ${PhoneProperties.SHOWN} shown" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            var group: Any? = null
            for (p in found.take(PhoneProperties.SHOWN)) {
                if (p.group != group) {
                    group = p.group
                    Text(p.group.label, style = MaterialTheme.typography.titleSmall)
                }
                Text("${p.key} = ${p.value.ifEmpty { "(empty)" }}", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "Serial number, IMEI, MEID and ICCID values are shown as their last four characters only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
