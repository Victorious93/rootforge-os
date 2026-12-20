package ai.rootforge.os.ui.screens

import ai.rootforge.os.core.DigestCheck
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.humanSize
import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.root.PixelExtractResult
import ai.rootforge.os.root.PixelFirmwareHelper
import ai.rootforge.os.root.PixelModel
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.DropdownField
import ai.rootforge.os.ui.FilePickerField
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.KeyValueRow
import ai.rootforge.os.ui.NoticeCard
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * "Need the stock file? Official Pixel helper" on the One-Tap Root screen.
 *
 * Links only to Google's own download pages, checks the downloaded factory image
 * against the SHA-256 Google prints, and takes the stock startup image out of the
 * two zip files inside, so nobody has to unpack them by hand.
 */
@Composable
fun PixelFirmwareCard(
    state: AppUiState,
    actions: AppActions,
    phone: DeviceIdentity?,
    /** The partition One-Tap Root will patch, or null before the phone has been checked. */
    partition: String?,
    onUseStock: (LibraryFile) -> Unit,
) {
    val info = phone?.let { PixelFirmwareHelper.describe(it) }
    val pixelConnected = info?.isPixel == true
    var open by rememberSaveable { mutableStateOf(false) }
    val expanded = open || pixelConnected

    var pickedCodename by rememberSaveable { mutableStateOf<String?>(null) }
    var zipName by rememberSaveable { mutableStateOf<String?>(null) }
    var sha by rememberSaveable { mutableStateOf("") }
    var check by remember { mutableStateOf<DigestCheck?>(null) }
    var result by remember { mutableStateOf<PixelExtractResult?>(null) }
    var working by remember { mutableStateOf(false) }

    val model: PixelModel? = info?.model ?: PixelFirmwareHelper.modelFor(pickedCodename)
    val codename = model?.codename
    val buildId = info?.buildId
    // APatch always patches boot, even on newer Pixels; otherwise follow the model.
    val wantPartition = partition?.takeIf { it == "boot" || it == "init_boot" } ?: model?.stockPartition ?: "boot"
    val zip: LibraryFile? = state.library.firstOrNull { it.name == zipName }

    ForgeCard(
        "Need the stock file? Official Pixel helper",
        "For Google Pixel phones: get the original startup image out of Google's official factory image",
        Icons.Filled.Download,
    ) {
        if (phone != null && !pixelConnected) {
            Text(
                "The checked phone does not look like a Google Pixel. This helper only works with official Google Pixel factory images.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = { open = !expanded }) {
            Text(if (expanded) "Hide Pixel helper" else "Show Pixel helper")
        }
        if (!expanded) return@ForgeCard

        if (info?.model != null) {
            KeyValueRow("Pixel", "${info.model!!.marketingName} (${info.model!!.codename})")
        } else {
            DropdownField(
                label = "Which Pixel?",
                options = PixelFirmwareHelper.MODELS,
                selected = model,
                optionLabel = { "${it.marketingName} (${it.codename})" },
                onSelect = { pickedCodename = it.codename; result = null },
                modifier = Modifier.fillMaxWidth(),
                emptyText = "Pick your Pixel model",
            )
        }
        KeyValueRow("Build on phone", buildId ?: "not known yet (tap Check phone)")
        model?.let { m ->
            KeyValueRow(
                "Stock file needed",
                "$wantPartition.img" + if (wantPartition != m.stockPartition) " (the chosen root app patches boot)" else "",
            )
            Text(
                if (m.usesInitBoot) {
                    "Pixel 7 and newer keep part of the startup files in init_boot.img, so root apps patch that file."
                } else {
                    "Pixel 6 and older keep the startup files in boot.img, so root apps patch that file."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (pixelConnected) info?.notes?.forEach { NoticeCard(it) }

        Text("1. Download the factory image from Google", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(
            "Open Google's official page, find your Pixel" + (codename?.let { " (\"$it\")" } ?: "") +
                ", and download the factory image whose build number matches your phone" + (buildId?.let { " ($it)" } ?: "") +
                ". Copy the SHA-256 code shown next to that download. SHA-256 is a fingerprint of the file: if one byte changes, it changes.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Google factory images", Icons.Filled.OpenInNew, ActionKind.Outline) {
                actions.openUrl(PixelFirmwareHelper.factoryImagesUrl(codename))
            }
            ActionButton("Google full OTA images", Icons.Filled.OpenInNew, ActionKind.Outline) {
                actions.openUrl(PixelFirmwareHelper.fullOtaUrl(codename))
            }
        }
        Text(
            "Only use files from these Google pages. Copies from other websites can be changed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text("2. Import the factory image zip and check it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        FilePickerField(
            "Factory image zip",
            state.library,
            zip,
            actions,
            { zipName = it?.name; check = null; result = null },
            listOf(".zip"),
        )
        OutlinedTextField(
            value = sha,
            onValueChange = { sha = it; check = null; result = null },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("SHA-256 from Google's page") },
            singleLine = true,
        )
        ActionButton(
            "Check file",
            Icons.Filled.Verified,
            ActionKind.Outline,
            enabled = zip != null && sha.isNotBlank() && !working && state.busy == null,
        ) {
            zip?.let { z -> actions.pixelVerifyFactoryZip(z, sha) { check = it } }
        }
        check?.let { c ->
            if (c.ok) {
                Text(c.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
            } else {
                NoticeCard(c.message, danger = true)
            }
        }

        Text("3. Take out the stock $wantPartition.img", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(
            "A factory image is a zip that holds another zip. RootForge checks the fingerprint again, opens both, " +
                "and saves $wantPartition.img for you. Nothing is written to the phone.",
            style = MaterialTheme.typography.bodySmall,
        )
        ActionButton(
            if (working) "Working..." else "Get stock $wantPartition.img",
            Icons.Filled.Download,
            ActionKind.Primary,
            enabled = zip != null && sha.isNotBlank() && !working && state.busy == null,
        ) {
            zip?.let { z ->
                working = true
                actions.pixelExtractStock(z, sha, wantPartition, info?.model?.codename ?: codename, buildId) {
                    working = false
                    result = it
                    if (it is PixelExtractResult.Ok) onUseStock(it.image)
                }
            }
        }
        when (val r = result) {
            null -> Unit
            is PixelExtractResult.Failed -> NoticeCard(r.reason, danger = true)
            is PixelExtractResult.Ok -> {
                Text("Stock image ready and selected in step 3 above.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
                KeyValueRow("File", "${r.image.name} (${humanSize(r.image.size)})")
                KeyValueRow("From", "${r.codename}, build ${r.buildId}")
                KeyValueRow("SHA-256", r.sha256)
                KeyValueRow("Saved folder", "${PixelFirmwareHelper.FOLDER_NAME}/${r.folder.name}")
                r.warnings.forEach { NoticeCard(it) }
                Text(
                    "Next: tap Back up & send to phone in step 3.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
