// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.device.BrandSupport
import ai.rootforge.os.device.ModelSupport
import ai.rootforge.os.device.SupportMatrix
import ai.rootforge.os.device.UnlockRoute
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.NoticeCard
import ai.rootforge.os.ui.ScreenColumn
import ai.rootforge.os.ui.StatusPill
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private const val MAX_MODEL_ROWS = 60

/**
 * What RootForge can do for each maker and, with a build catalog loaded, each model.
 * Read-only: built from tables already in the app; nothing is fetched or written.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SupportScreen(state: AppUiState, actions: AppActions) {
    var query by rememberSaveable { mutableStateOf("") }
    val brands = remember { SupportMatrix.brands() }
    val models = remember(state.buildCatalog) { state.buildCatalog?.let { SupportMatrix.models(it.catalog) }.orEmpty() }
    val attachedBrandIds = state.identities.values.mapNotNull { SupportMatrix.brandRowFor(it, brands)?.brand?.id }.toSet()

    ScreenColumn {
        ForgeCard("Support table", "What RootForge can do for each maker and model", Icons.Filled.TableChart) {
            Text(
                "Built from RootForge's own brand table and, for models, the build catalog on the Dashboard. " +
                    "Nothing here is fetched or written. A row says what is possible, not that it was tested on that model.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search maker, model or codename") }, singleLine = true)
        }

        UnlockLookupCard(actions)

        val brandRows = SupportMatrix.filterBrands(brands, query).sortedByDescending { it.brand.id in attachedBrandIds }
        ForgeCard("Makers", "${brandRows.size} of ${brands.size}") {
            brandRows.forEachIndexed { i, row ->
                if (i > 0) HorizontalDivider()
                BrandRowItem(row, attached = row.brand.id in attachedBrandIds, actions)
            }
        }

        if (state.buildCatalog == null) {
            NoticeCard("Load the build catalog on the Dashboard (Download or Import file) to see each model's ROMs, recoveries and root builds here.")
        } else {
            val matched = SupportMatrix.filterModels(models, query)
            ForgeCard(
                "Models in the build catalog",
                "${matched.size} match" + if (matched.size > MAX_MODEL_ROWS) ", first $MAX_MODEL_ROWS shown; search to narrow" else "",
                Icons.Filled.PhoneAndroid,
            ) {
                matched.take(MAX_MODEL_ROWS).forEachIndexed { i, row ->
                    if (i > 0) HorizontalDivider()
                    ModelRowItem(row)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrandRowItem(row: BrandSupport, attached: Boolean, actions: AppActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.brand.displayName, style = MaterialTheme.typography.titleSmall)
            if (attached) StatusPill("Attached", MaterialTheme.colorScheme.primary)
            StatusPill(row.unlock.label, unlockColor(row.unlock))
            if (row.rootWizard) StatusPill("Root wizard", Color(0xFF2E7D32))
            if (row.fastbootFlash) StatusPill("Fastboot flash", Color(0xFF2E7D32))
            if (row.edlGuide) StatusPill("MSM / EDL guide", Color(0xFF1565C0))
        }
        Text(row.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val unlockUrl = row.unlockUrl
        val firmware = row.firmwarePage
        if (unlockUrl != null || firmware != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (unlockUrl != null) ActionButton("Unlock site", kind = ActionKind.Outline) { actions.openUrl(unlockUrl) }
                if (firmware != null) ActionButton("Official firmware page", kind = ActionKind.Outline) { actions.openUrl(firmware) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRowItem(row: ModelSupport) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("${row.brandName} ${row.model}".trim(), style = MaterialTheme.typography.titleSmall)
        Text(row.codename, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            row.unlock?.let { StatusPill(it.label, unlockColor(it)) }
            StatusPill("${row.roms} ROM" + if (row.roms == 1) "" else "s", MaterialTheme.colorScheme.outline)
            StatusPill("${row.recoveries} recover" + if (row.recoveries == 1) "y" else "ies", MaterialTheme.colorScheme.outline)
            StatusPill("${row.roots} root", MaterialTheme.colorScheme.outline)
        }
        if (row.recoveryNames.isNotEmpty()) {
            Text("Recoveries: ${row.recoveryNames.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun unlockColor(route: UnlockRoute) = when (route) {
    UnlockRoute.TOKEN_SITE -> Color(0xFF1565C0)
    UnlockRoute.FASTBOOT -> Color(0xFF2E7D32)
    UnlockRoute.CLOSED -> Color(0xFFC62828)
}
