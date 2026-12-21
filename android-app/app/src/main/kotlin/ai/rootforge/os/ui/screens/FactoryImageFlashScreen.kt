package ai.rootforge.os.ui.screens

import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.humanSize
import ai.rootforge.os.factory.FactoryDataMode
import ai.rootforge.os.factory.FactoryFlashOutcome
import ai.rootforge.os.factory.FactoryFlashPlan
import ai.rootforge.os.factory.FactoryImageFlash
import ai.rootforge.os.factory.FactoryPhoneCheck
import ai.rootforge.os.factory.FactoryPrepareResult
import ai.rootforge.os.factory.PreparedFactoryImage
import ai.rootforge.os.root.PixelFirmwareHelper
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.FilePickerField
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.KeyValueRow
import ai.rootforge.os.ui.NoticeCard
import ai.rootforge.os.ui.ScreenColumn
import ai.rootforge.os.ui.theme.ForgeColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Factory image flash: put an official Google Pixel factory image back on a phone in fastboot.
 * The factory zip must match the SHA-256 Google prints, the phone must report the same model
 * and an unlocked bootloader, the numbered plan is shown first, and a typed phrase is required.
 */
@Composable
fun FactoryImageFlashScreen(state: AppUiState, actions: AppActions) {
    var phone by remember { mutableStateOf<FactoryPhoneCheck?>(null) }
    var checked by remember { mutableStateOf(false) }
    var zipName by rememberSaveable { mutableStateOf<String?>(null) }
    var sha by rememberSaveable { mutableStateOf("") }
    var prepared by remember { mutableStateOf<PreparedFactoryImage?>(null) }
    var prepareError by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var wipe by rememberSaveable { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<FactoryFlashOutcome?>(null) }
    val idle = state.busy == null
    val mode = if (wipe) FactoryDataMode.WIPE_DATA else FactoryDataMode.KEEP_DATA
    val zip: LibraryFile? = state.library.firstOrNull { it.name == zipName }

    ScreenColumn {
        NoticeCard(
            "Puts an official Google Pixel factory image back on a phone, like Google's own flash-all script. " +
                "This writes to the phone. Only use it on a phone whose bootloader (startup lock) is already unlocked. " +
                "RootForge never bypasses a lock.",
        )
        if (!actions.factoryUsesHostFastboot) {
            NoticeCard(
                "On the phone app, very large system files may not fit in one transfer. If that happens RootForge stops before writing anything and asks you to use the PC app.",
            )
        }

        // 1
        ForgeCard("1. Check the phone in fastboot", "Reads the phone. Nothing is changed.", Icons.Filled.Search) {
            ActionButton(if (checked) "Check phone again" else "Check phone in fastboot", Icons.Filled.Refresh, ActionKind.Primary, enabled = idle) {
                actions.factoryCheckPhone { phone = it; checked = true }
            }
            val p = phone
            if (p == null) {
                Text(
                    if (checked) "Checking..." else "Put the phone in fastboot mode (also called bootloader mode) and plug it in, then tap Check phone.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                KeyValueRow("Phone is in", if (p.inFastboot) (if (p.userspaceFastboot) "fastbootd (the phone's own update mode)" else "fastboot mode") else (p.mode?.label ?: "not found"))
                KeyValueRow("Model name (codename)", (p.product ?: "unknown") + (p.modelName?.let { " ($it)" } ?: ""))
                KeyValueRow("Bootloader", when (p.unlocked) { true -> "unlocked"; false -> "LOCKED"; null -> "unknown" })
                KeyValueRow("Battery", p.batteryPercent?.let { "$it%" } ?: "could not be read in fastboot")
                p.currentSlot?.let { KeyValueRow("Boot copy in use (slot)", it.uppercase()) }
                p.blockers.forEach { NoticeCard(it, danger = true) }
                p.warnings.forEach { NoticeCard(it) }
                if (p.ready) Text("The phone is ready for a factory image.", color = MaterialTheme.colorScheme.tertiary)
            }
            Text("Download the factory image for this model from Google's official page and copy the SHA-256 code shown next to it.", style = MaterialTheme.typography.bodySmall)
            ActionButton("Google factory images", Icons.Filled.OpenInNew, ActionKind.Outline) {
                actions.openUrl(PixelFirmwareHelper.factoryImagesUrl(phone?.product))
            }
        }

        // 2
        ForgeCard("2. Pick & verify the official factory zip", "Checks Google's SHA-256 fingerprint, unpacks safely, and writes a safety file for each part.", Icons.Filled.Verified) {
            FilePickerField("Factory image zip", state.library, zip, actions, { zipName = it?.name; prepared = null; prepareError = null; outcome = null }, listOf(".zip"))
            OutlinedTextField(
                value = sha,
                onValueChange = { sha = it; prepared = null; prepareError = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("SHA-256 from Google's page") },
                singleLine = true,
            )
            ActionButton(
                if (working) "Working..." else "Verify & prepare",
                Icons.Filled.Verified, ActionKind.Primary,
                enabled = zip != null && sha.isNotBlank() && !working && idle,
            ) {
                zip?.let { z ->
                    working = true
                    outcome = null
                    val expect = phone?.takeIf { it.inFastboot }?.product
                    actions.factoryPrepare(z, sha, expect) { r ->
                        working = false
                        when (r) {
                            is FactoryPrepareResult.Ok -> { prepared = r.image; prepareError = null }
                            is FactoryPrepareResult.Failed -> { prepared = null; prepareError = r.reason }
                        }
                    }
                }
            }
            prepareError?.let { NoticeCard(it, danger = true) }
            prepared?.let { img ->
                Text("Verified: this is the file Google published.", color = MaterialTheme.colorScheme.tertiary)
                KeyValueRow("Model", "${img.modelName} (${img.codename})")
                KeyValueRow("Build", img.buildId)
                KeyValueRow("Bootloader file", img.bootloader?.let { "${it.originalName} (${humanSize(it.file.length())})" } ?: "none in this zip")
                KeyValueRow("Radio file", img.radio?.let { "${it.originalName} (${humanSize(it.file.length())})" } ?: "none in this zip")
                KeyValueRow("System update zip", "${img.imageZip.originalName} (${humanSize(img.imageZip.file.length())})")
                Text("Safety files written:", style = MaterialTheme.typography.labelLarge)
                img.components.forEach { c ->
                    Text("${c.manifestName}  ·  SHA-256 ${c.sha256.take(16)}...", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
                img.warnings.forEach { NoticeCard(it) }
            }
        }

        // 3
        ForgeCard("3. Keep data or erase everything", "Keep my data is the safer default.", Icons.Filled.FlashOn) {
            for (m in FactoryDataMode.entries) {
                val selected = m == mode
                Row(
                    Modifier.fillMaxWidth().selectable(selected = selected, onClick = { wipe = m == FactoryDataMode.WIPE_DATA; outcome = null }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = { wipe = m == FactoryDataMode.WIPE_DATA; outcome = null })
                    Column {
                        Text(if (m == FactoryDataMode.KEEP_DATA) "Keep my data (safer)" else m.label, style = MaterialTheme.typography.titleSmall)
                        Text(
                            m.plain, style = MaterialTheme.typography.bodySmall,
                            color = if (m == FactoryDataMode.WIPE_DATA) ForgeColors.Danger else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (wipe) NoticeCard("Erase everything: all photos, apps, accounts and files on the phone will be deleted. This cannot be undone.", danger = true)
        }

        // 4
        val img = prepared
        val plan: FactoryFlashPlan? = img?.let { actions.factoryPlan(it, phone, mode) }
        ForgeCard("4. Review the exact steps", "Read-only preview of every fastboot command, in order.", Icons.Filled.Search) {
            if (img == null || plan == null) {
                Text("Verify and prepare a factory image first.", style = MaterialTheme.typography.bodySmall)
            } else {
                plan.steps.forEach { s ->
                    Text("${s.number}. ${s.title}", style = MaterialTheme.typography.titleSmall)
                    s.commands.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                    Text(s.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                plan.blockers.forEach { NoticeCard(it, danger = true) }
                plan.warnings.forEach { NoticeCard(it) }
            }
        }

        // 5
        ForgeCard("5. Confirm & flash", "You will be asked to type a phrase before anything is written.", Icons.Filled.FlashOn) {
            if (img != null && plan != null) {
                val phrase = FactoryImageFlash.confirmationPhrase(mode, img.codename)
                Text("Type exactly: $phrase", style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                if (wipe) NoticeCard("This choice erases all photos, apps, accounts and files on the phone.", danger = true)
                ActionButton(
                    if (wipe) "Erase everything & flash factory image" else "Flash factory image (keep data)",
                    Icons.Filled.FlashOn, ActionKind.Danger,
                    enabled = idle && plan.allowed && !working,
                ) {
                    outcome = null
                    actions.factoryFlash(img, mode) { outcome = it }
                }
                if (!plan.allowed) Text("Fix the problems listed above first.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("Verify and prepare a factory image first.", style = MaterialTheme.typography.bodySmall)
            }
            state.busy?.let { Text("Working: $it", style = MaterialTheme.typography.bodySmall) }
            when (val o = outcome) {
                null -> Unit
                is FactoryFlashOutcome.Done -> Text(o.message, color = MaterialTheme.colorScheme.tertiary)
                is FactoryFlashOutcome.Refused -> NoticeCard("Not flashed: ${o.reason}", danger = true)
                is FactoryFlashOutcome.Stopped -> {
                    NoticeCard("Stopped at step ${o.stepNumber} (${o.stepTitle}): ${o.reason}", danger = true)
                    Text(o.state, style = MaterialTheme.typography.bodyMedium)
                    NoticeCard(FactoryImageFlash.RESCUE_TIP)
                }
            }
            Text("Step-by-step progress is also written to Logs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
