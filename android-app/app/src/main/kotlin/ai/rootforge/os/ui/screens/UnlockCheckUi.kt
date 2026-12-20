// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.device.BrandCatalog
import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.device.RuleConfidence
import ai.rootforge.os.device.UnlockCarrier
import ai.rootforge.os.device.UnlockQuery
import ai.rootforge.os.device.UnlockRegion
import ai.rootforge.os.device.UnlockRule
import ai.rootforge.os.device.UnlockVerdict
import ai.rootforge.os.device.UnlockVerdictKind
import ai.rootforge.os.device.Unlockability
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.DropdownField
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.NoticeCard
import ai.rootforge.os.ui.StatusPill
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInBrowser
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
import java.time.LocalDate

private const val TITLE = "Can this phone be unlocked and rooted in 2026?"

@Composable
private fun verdictColor(kind: UnlockVerdictKind): Color = when (kind) {
    UnlockVerdictKind.YES_OFFICIALLY -> Color(0xFF00E5FF)
    UnlockVerdictKind.YES_BUT -> Color(0xFFFFD166)
    UnlockVerdictKind.NOT_OFFICIALLY -> Color(0xFFFF2BD6)
    UnlockVerdictKind.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Shows one verdict in plain words. Read-only. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnlockVerdictView(verdict: UnlockVerdict, actions: AppActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusPill(verdict.headline, verdictColor(verdict.kind))
            StatusPill(verdict.confidence.label, MaterialTheme.colorScheme.outline)
        }
        Text(verdict.brandName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(verdict.reason, style = MaterialTheme.typography.bodySmall)
        verdict.bootloaderNote?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        verdict.detectedNote?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!verdict.notOfficial && verdict.requirements.isNotEmpty()) {
            Text("What it needs", style = MaterialTheme.typography.titleSmall)
            verdict.requirements.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (!verdict.notOfficial && verdict.losses.isNotEmpty()) {
            Text("What you can lose", style = MaterialTheme.typography.titleSmall)
            verdict.losses.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (verdict.notOfficial) {
            Text(
                "RootForge only lists official routes. It does not suggest other ways to unlock.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        verdict.lastChecked?.let {
            Text(
                "Last checked $it · rules version ${ai.rootforge.os.device.UnlockRules.VERSION}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (verdict.stale) {
            NoticeCard("This answer was last checked more than 6 months ago. Makers change their unlock rules, so check the official page before you rely on it.")
        }
        val official = verdict.officialUrl
        val source = verdict.sourceUrl
        if (official != null || source != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (official != null) {
                    ActionButton(verdict.officialLabel ?: "Official unlock page", Icons.Filled.OpenInBrowser, ActionKind.Outline) { actions.openUrl(official) }
                }
                if (source != null && source != official) {
                    ActionButton("Source", Icons.Filled.OpenInBrowser, ActionKind.Outline) { actions.openUrl(source) }
                }
            }
        }
        verdict.sourceLabel?.let {
            Text("Based on: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Devices screen: the check for one identified phone, shown before its root plan. */
@Composable
fun UnlockCheckForIdentity(identity: DeviceIdentity, actions: AppActions) {
    val today = remember { LocalDate.now() }
    val verdict = remember(identity, today) { Unlockability.check(identity, today) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(TITLE, style = MaterialTheme.typography.titleSmall, color = Color(0xFF00E5FF))
        UnlockVerdictView(verdict, actions)
        var carrier by rememberSaveable(identity.rosterKey()) { mutableStateOf(UnlockCarrier.ANY) }
        var region by rememberSaveable(identity.rosterKey()) { mutableStateOf(UnlockRegion.ANY) }
        DropdownField("Sold by (optional)", UnlockCarrier.entries, carrier, { it.label }, { carrier = it })
        DropdownField("Sold in (optional)", UnlockRegion.entries, region, { it.label }, { region = it })
        if (carrier != UnlockCarrier.ANY || region != UnlockRegion.ANY) {
            val adjusted = remember(identity, carrier, region, today) {
                val base = Unlockability.queryFor(identity)
                Unlockability.check(
                    base.copy(
                        carrier = carrier,
                        region = if (region != UnlockRegion.ANY) region else base.region,
                        detectedNote = if (region != UnlockRegion.ANY) null else base.detectedNote,
                    ),
                    today,
                )
            }
            Text("With your answers:", style = MaterialTheme.typography.labelMedium)
            UnlockVerdictView(adjusted, actions)
        }
    }
}

/** Support table: look up any maker and model by hand. */
@Composable
fun UnlockLookupCard(actions: AppActions) {
    val today = remember { LocalDate.now() }
    var brandId by rememberSaveable { mutableStateOf<String?>(null) }
    var model by rememberSaveable { mutableStateOf("") }
    var android by rememberSaveable { mutableStateOf("") }
    var region by rememberSaveable { mutableStateOf(UnlockRegion.ANY) }
    var carrier by rememberSaveable { mutableStateOf(UnlockCarrier.ANY) }
    val brands = remember { BrandCatalog.all }

    ForgeCard(TITLE, "Pick a maker, and add the model, Android version, region or seller if you know them", Icons.Filled.Lock) {
        Text(
            "Answers come from RootForge's own rules list. Each answer shows how sure it is, when it was last checked and where it came from. " +
                "Root that needs an unlocked bootloader is only possible where the bootloader can be unlocked.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DropdownField("Maker", brands, brands.firstOrNull { it.id == brandId }, { it.displayName }, { brandId = it.id })
        OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("Model (optional, e.g. SM-S911U)") }, singleLine = true)
        OutlinedTextField(
            android,
            { android = it.filter { c -> c.isDigit() || c == '.' }.take(6) },
            Modifier.fillMaxWidth(),
            label = { Text("Android version (optional, e.g. 16)") },
            singleLine = true,
        )
        DropdownField("Sold in", UnlockRegion.entries, region, { it.label }, { region = it })
        DropdownField("Sold by", UnlockCarrier.entries, carrier, { it.label }, { carrier = it })
        val id = brandId
        if (id != null) {
            val verdict = remember(id, model, android, region, carrier, today) {
                Unlockability.check(
                    UnlockQuery(
                        brandId = id,
                        model = model.trim().ifBlank { null },
                        androidVersion = android.trim().ifBlank { null },
                        region = region,
                        carrier = carrier,
                    ),
                    today,
                )
            }
            UnlockVerdictView(verdict, actions)
            if (verdict.otherRules.isNotEmpty()) {
                Text("Other rules for this maker", style = MaterialTheme.typography.titleSmall)
                verdict.otherRules.forEach { OtherRuleRow(it) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OtherRuleRow(rule: UnlockRule) {
    val applies = buildList {
        if (rule.regions.isNotEmpty()) add(rule.regions.joinToString(" / ") { it.label })
        if (rule.carriers.isNotEmpty()) add(rule.carriers.joinToString(" / ") { it.label })
        if (rule.modelPatterns.isNotEmpty()) add("some model numbers")
        if (rule.fingerprintPatterns.isNotEmpty()) add("some builds")
        rule.minAndroid?.let { add("Android $it or newer") }
        rule.maxAndroid?.let { add("Android $it or older") }
        rule.validUntil?.let { add("until $it") }
        rule.validAfter?.let { add("after $it") }
    }.joinToString(", ").ifBlank { "general" }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusPill(rule.verdict.label, verdictColor(rule.verdict))
            Text(applies, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(rule.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rule.confidence == RuleConfidence.UNKNOWN) {
            Text("Not enough reliable information.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
