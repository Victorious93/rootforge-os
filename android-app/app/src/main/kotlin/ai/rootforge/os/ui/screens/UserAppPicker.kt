// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.apps.UserApps
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Lists the phone's user apps (`pm list packages -3`) with a search box, so a package can be picked instead of typed.
 * [extra] is shown under the list with every app found, for a card that acts on all of them.
 */
@Composable
fun UserAppPicker(
    ready: Boolean,
    actions: AppActions,
    onPick: (String) -> Unit,
    extra: @Composable (List<String>) -> Unit = {},
) {
    var apps by remember { mutableStateOf<List<String>?>(null) }
    var query by remember { mutableStateOf("") }
    ActionButton("List user apps", Icons.Filled.Apps, kind = ActionKind.Outline, enabled = ready) { actions.adbUserApps { apps = it } }
    apps?.let { all ->
        if (all.isEmpty()) {
            Text("The phone listed no user apps.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search apps") }, singleLine = true)
            val found = UserApps.search(all, query)
            Text(
                "${found.size} of ${all.size} user apps" + if (found.size > UserApps.SHOWN) ", first ${UserApps.SHOWN} shown" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (pkg in found.take(UserApps.SHOWN)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pkg, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ActionButton("Use", kind = ActionKind.Outline) { onPick(pkg) }
                }
            }
            extra(all)
        }
    }
}
