package ai.rootforge.os.ui.screens

import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.humanSize
import ai.rootforge.os.device.BootloaderLock
import ai.rootforge.os.root.BootImageInfo
import ai.rootforge.os.root.BootImageParser
import ai.rootforge.os.root.RootBackupRecord
import ai.rootforge.os.root.RootDeviceProbe
import ai.rootforge.os.device.publicLabel
import ai.rootforge.os.device.rosterKey
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.root.RootRecommendation
import ai.rootforge.os.root.RootVerifyResult
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.DropdownField
import ai.rootforge.os.ui.FilePickerField
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.KeyValueRow
import ai.rootforge.os.ui.NoticeCard
import ai.rootforge.os.ui.ScreenColumn
import ai.rootforge.os.usb.TargetMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun RootScreen(state: AppUiState, actions: AppActions, onOpenRescue: (() -> Unit)? = null) {
    var modeTab by rememberSaveable { mutableStateOf(0) } // 0 = One-Tap Root, 1 = Manual Root

    ScreenColumn {
        RootUnlockChecks(state, actions)
        IntegrityCheckupCard(state, actions)

        if (onOpenRescue != null) {
            ActionButton("Phone keeps restarting? Open Bootloop rescue", Icons.Filled.Restore, ActionKind.Outline) { onOpenRescue() }
        }

        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("One-Tap Root", "Manual steps").forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = modeTab == idx,
                    onClick = { modeTab = idx },
                    shape = SegmentedButtonDefaults.itemShape(idx, 2),
                ) { Text(label) }
            }
        }

        if (modeTab == 0) {
            OneTapRootView(state, actions)
        } else {
            ManualRootView(state, actions)
        }
    }
}

@Composable
private fun OneTapRootView(state: AppUiState, actions: AppActions) {
    var probe by remember { mutableStateOf<RootDeviceProbe?>(null) }
    var rec by remember { mutableStateOf<RootRecommendation?>(null) }
    var chosenManager by rememberSaveable { mutableStateOf(RootManager.MAGISK) }
    var stockImage by remember { mutableStateOf<LibraryFile?>(null) }
    var backup by remember { mutableStateOf<RootBackupRecord?>(null) }
    var patchedImage by remember { mutableStateOf<LibraryFile?>(null) }
    var verifyResult by remember { mutableStateOf<RootVerifyResult?>(null) }

    val adbReady = state.ready(TargetMode.ADB)
    val fbReady = state.ready(TargetMode.FASTBOOT)
    val anyReady = adbReady || fbReady
    val partition = probe?.partitionFor(chosenManager) ?: rec?.partition ?: "boot"
    val canBootOnce = probe?.canBootOnce(partition) ?: (partition == "boot")
    val supportedManagers = listOf(RootManager.KERNELSU, RootManager.MAGISK, RootManager.APATCH)

    ForgeCard(
        "1. Check your phone",
        "Reads model, kernel, startup partition, battery, and bootloader status. Nothing is written.",
        Icons.Filled.PhoneAndroid,
    ) {
        ActionButton(
            text = if (probe == null) "Check phone" else "Check phone again",
            icon = Icons.Filled.Refresh,
            kind = ActionKind.Primary,
            enabled = anyReady && state.busy == null,
        ) {
            actions.oneTapRootProbe { p, r, existingBackup ->
                probe = p
                rec = r
                chosenManager = r.recommended
                if (existingBackup != null) backup = existingBackup
                verifyResult = null
            }
        }

        val p = probe
        if (p == null) {
            Text(
                "Connect an unlocked phone over USB (or Wireless debugging), then tap Check phone. " +
                    "One-Tap Root only works on a phone whose bootloader is already unlocked.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val phoneName = listOfNotNull(p.identity.brand, p.identity.model).joinToString(" ").ifBlank { p.identity.codename ?: "Unknown phone" }
            KeyValueRow("Phone", phoneName)
            KeyValueRow("Android", p.identity.androidVersion ?: "unknown (fastboot)")
            KeyValueRow("Kernel", p.kernel?.shortLabel() ?: p.kernelRaw ?: "not read in fastboot")
            KeyValueRow("Startup partition", partition + if (p.identity.slot != null) " (slot ${p.identity.slot})" else "")
            KeyValueRow(
                "Bootloader",
                when (p.identity.bootloader) {
                    BootloaderLock.UNLOCKED -> "Unlocked (ready)"
                    BootloaderLock.LOCKED -> "LOCKED — cannot root"
                    BootloaderLock.UNKNOWN -> "Unknown — check in fastboot"
                },
            )
            KeyValueRow(
                "Battery",
                p.batteryPercent?.let { "$it%" + if (p.batteryCharging == true) " (charging)" else "" } ?: "unknown",
            )
            KeyValueRow("Current root", if (p.currentRootActive) "Active (su works)" else "Not active")

            if (p.identity.bootloader == BootloaderLock.LOCKED) {
                NoticeCard("This phone's bootloader is locked. Unlock the bootloader first — One-Tap Root will refuse to flash a locked phone.")
            } else {
                val pct = p.batteryPercent
                if (pct != null && pct < 20 && p.batteryCharging != true) {
                    NoticeCard("Battery is at $pct%. Charge to at least 20% or plug in power before flashing.")
                }
            }
        }
    }

    ForgeCard(
        "2. Recommended root app",
        "RootForge picks the best official root app for your phone's kernel",
        Icons.Filled.Security,
    ) {
        val r = rec
        if (r != null) {
            Text(r.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            r.existingRootNote?.let { NoticeCard(it) }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            supportedManagers.forEachIndexed { idx, m ->
                SegmentedButton(
                    selected = chosenManager == m,
                    onClick = { chosenManager = m },
                    shape = SegmentedButtonDefaults.itemShape(idx, supportedManagers.size),
                ) { Text(m.label) }
            }
        }
        val opt = r?.options?.firstOrNull { it.manager == chosenManager }
        if (opt != null) {
            Text(opt.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!opt.supported) {
                NoticeCard("${chosenManager.label} is not officially supported on this phone's kernel or CPU. Magisk is the safest pick here.")
            }
            opt.caveat?.let { NoticeCard(it) }
        }
        chosenManager.homepage?.let { url ->
            ActionButton("Official ${chosenManager.label} downloads", Icons.Filled.OpenInNew, ActionKind.Outline) {
                actions.openUrl(url)
            }
        }
    }

    PixelFirmwareCard(
        state = state,
        actions = actions,
        phone = probe?.identity,
        partition = if (probe != null) partition else null,
        onUseStock = { stockImage = it },
    )

    ForgeCard(
        "3. Original startup image & safe backup",
        "RootForge saves and verifies your original $partition image before touching the phone",
        Icons.Filled.Upload,
    ) {
        FilePickerField("Original $partition image", state.library, stockImage, actions, { stockImage = it }, listOf(".img"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (probe?.currentRootActive == true) {
                ActionButton(
                    "Read from phone",
                    Icons.Filled.Download,
                    ActionKind.Outline,
                    enabled = adbReady && probe != null && state.busy == null,
                ) {
                    probe?.let { p ->
                        actions.oneTapRootReadStock(p, partition) { pulled -> stockImage = pulled }
                    }
                }
            }
            ActionButton(
                "Back up & send to phone",
                Icons.Filled.Upload,
                ActionKind.Primary,
                enabled = adbReady && probe != null && stockImage != null && state.busy == null,
            ) {
                val p = probe
                val s = stockImage
                if (p != null && s != null) {
                    actions.oneTapRootBackupAndStage(p, s, chosenManager, partition) { saved ->
                        backup = saved
                        patchedImage = null
                    }
                }
            }
        }
        Text(
            "Use the official $partition.img from your phone's exact factory or OTA firmware. Never use unofficial firmware dumps.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        backup?.let { b ->
            KeyValueRow("Saved backup", b.stockBackupFileName)
            KeyValueRow("Backup SHA-256", b.stockSha256.take(24) + "...")
        }
    }

    ForgeCard(
        "4. Patch in ${chosenManager.label} & pull back",
        "Patching always runs inside the official ${chosenManager.label} app on the phone",
        Icons.Filled.Download,
    ) {
        chosenManager.patchSteps.forEachIndexed { i, step ->
            Text("${i + 1}. $step", style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(
                "Open ${chosenManager.label}",
                Icons.Filled.OpenInNew,
                ActionKind.Outline,
                enabled = adbReady && state.busy == null,
            ) { actions.launchManager(chosenManager) }
            ActionButton(
                "Pull patched image",
                Icons.Filled.Download,
                ActionKind.Primary,
                enabled = adbReady && probe != null && backup != null && state.busy == null,
            ) {
                val p = probe
                val b = backup
                if (p != null && b != null) {
                    actions.oneTapRootPullPatched(p, chosenManager, b) { pulled, updated ->
                        patchedImage = pulled
                        backup = updated
                    }
                }
            }
        }
        patchedImage?.let { f ->
            KeyValueRow("Patched file", "${f.name} (${humanSize(f.size)})")
            Text(
                "Safety manifest created automatically for this phone so flashing stays locked to this exact device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }

    ForgeCard(
        "5. Root your phone (one confirmed action)",
        "Reboots to fastboot, double-checks safety & backup, flashes $partition, and reboots to Android",
        Icons.Filled.FlashOn,
    ) {
        val readyToFlash = anyReady && probe != null && backup != null && patchedImage != null &&
            probe?.identity?.bootloader == BootloaderLock.UNLOCKED && state.busy == null

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(
                "Boot once to test",
                Icons.Filled.PlayArrow,
                ActionKind.Outline,
                enabled = anyReady && probe != null && patchedImage != null && canBootOnce && state.busy == null,
            ) {
                val p = probe
                val f = patchedImage
                if (p != null && f != null) actions.oneTapRootBootOnce(p, f, partition)
            }
            ActionButton(
                "Root phone",
                Icons.Filled.FlashOn,
                ActionKind.Danger,
                enabled = readyToFlash,
            ) {
                val p = probe
                val b = backup
                val f = patchedImage
                if (p != null && b != null && f != null) {
                    actions.oneTapRootFlash(p, b, f, partition, chosenManager)
                }
            }
        }
        if (!canBootOnce) {
            Text(
                "Boot once to test is disabled for init_boot because init_boot does not hold the kernel.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    ForgeCard(
        "6. Verify root & One-Tap Undo",
        "Check that root works, or restore your verified original $partition image at any time",
        Icons.Filled.Restore,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(
                "Check root",
                Icons.Filled.CheckCircle,
                ActionKind.Tonal,
                enabled = adbReady && state.busy == null,
            ) {
                actions.oneTapRootVerify(chosenManager) { verifyResult = it }
            }
            ActionButton(
                "One-Tap Undo",
                Icons.Filled.Restore,
                ActionKind.Danger,
                enabled = anyReady && backup != null && state.busy == null,
            ) {
                backup?.let { b -> actions.oneTapRootUndo(probe, b) }
            }
        }
        verifyResult?.let { v ->
            KeyValueRow("Root status", if (v.rooted) "Active (uid=0)" else "Not active yet")
            Text(v.summary, style = MaterialTheme.typography.bodySmall, color = if (v.rooted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (backup == null) {
            Text(
                "One-Tap Undo unlocks as soon as RootForge saves a verified backup of your original startup image.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ManualRootView(state: AppUiState, actions: AppActions) {
    var manager by rememberSaveable { mutableStateOf(RootManager.MAGISK) }
    var boot by remember { mutableStateOf<LibraryFile?>(null) }
    var inspected by remember { mutableStateOf<BootImageParser.Result?>(null) }
    var managerApk by remember { mutableStateOf<LibraryFile?>(null) }
    var patched by remember { mutableStateOf<LibraryFile?>(null) }
    var partition by rememberSaveable { mutableStateOf("boot") }
    val adbReady = state.ready(TargetMode.ADB)
    val fbReady = state.ready(TargetMode.FASTBOOT)

    ForgeCard("Root manager", "Patching runs inside the manager app on the target", Icons.Filled.Security) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            RootManager.entries.forEachIndexed { i, m ->
                SegmentedButton(
                    selected = manager == m, onClick = { manager = m },
                    shape = SegmentedButtonDefaults.itemShape(i, RootManager.entries.size),
                ) { Text(m.label) }
            }
        }
        Text(
            "RootForge does not bundle or reimplement ${manager.label}'s patcher. It moves the images and drives the " +
                "target so you can patch with the official manager, then flashes the result.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        manager.homepage?.let { url ->
            ActionButton("${manager.label} releases", Icons.Filled.OpenInNew, ActionKind.Outline) { actions.openUrl(url) }
        }
        manager.caveat?.let { NoticeCard(it) }
    }

    ForgeCard("1. Boot image", "Stock boot.img or init_boot.img for the target's exact build", Icons.Filled.PhoneAndroid) {
        FilePickerField("Boot image", state.library, boot, actions, { boot = it; inspected = null }, listOf(".img"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Inspect", Icons.Filled.Search, ActionKind.Outline, enabled = boot != null) {
                boot?.let { inspected = actions.inspectBoot(it) }
            }
            ActionButton("Push to target", Icons.Filled.Upload, ActionKind.Primary, enabled = adbReady && boot != null) {
                boot?.let(actions::stageBoot)
            }
        }
        when (val r = inspected) {
            is BootImageParser.Result.Ok -> BootInfo(r.info)
            is BootImageParser.Result.Invalid -> NoticeCard(r.reason)
            null -> Unit
        }
    }

    ForgeCard("2. Patch with ${manager.label}", "On the target phone", Icons.Filled.Download) {
        FilePickerField("Manager APK (optional, to install)", state.library, managerApk, actions, { managerApk = it }, listOf(".apk"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Install APK", Icons.Filled.Upload, ActionKind.Outline, enabled = adbReady && managerApk != null) {
                managerApk?.let(actions::adbInstall)
            }
            ActionButton("Open ${manager.label}", Icons.Filled.OpenInNew, ActionKind.Tonal, enabled = adbReady) {
                actions.launchManager(manager)
            }
        }
        manager.patchSteps.forEachIndexed { i, step ->
            Text("${i + 1}. $step", style = MaterialTheme.typography.bodySmall)
        }
        ActionButton("Pull patched image", Icons.Filled.Download, ActionKind.Primary, enabled = adbReady) {
            actions.fetchPatched(manager) { patched = it }
        }
    }

    ForgeCard("3. Flash", "Boot once first if you want to test before writing", Icons.Filled.FlashOn) {
        FilePickerField("Patched image", state.library, patched, actions, { patched = it }, listOf(".img"))
        DropdownField("Partition", listOf("boot", "init_boot", "vendor_boot"), partition, { it }, { partition = it })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Reboot to bootloader", enabled = adbReady) { actions.adbReboot("bootloader") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Boot once", Icons.Filled.PlayArrow, ActionKind.Outline, enabled = fbReady && patched != null) { patched?.let(actions::fastbootBoot) }
            ActionButton("Flash", Icons.Filled.FlashOn, ActionKind.Danger, enabled = fbReady && patched != null) { patched?.let { actions.fastbootFlash(partition, it) } }
        }
        NoticeCard(
            "Which partition: devices launched with Android 13 or newer on a GKI kernel usually patch init_boot; older ones patch boot. " +
                "Use the same partition the stock image came from. Some devices also need vbmeta flashed with verification disabled; " +
                "this app does not do that for you.",
        )
    }
}

@Composable
private fun BootInfo(info: BootImageInfo) {
    Text("Valid boot image", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
    KeyValueRow("Header version", info.headerVersion.toString())
    KeyValueRow("Kernel", humanSize(info.kernelSize))
    KeyValueRow("Ramdisk", humanSize(info.ramdiskSize))
    KeyValueRow("OS version", info.osVersion ?: "not recorded")
    KeyValueRow("Patch level", info.osPatchLevel ?: "not recorded")
    KeyValueRow("AVB footer", if (info.hasAvbFooter) "present (signed)" else "not found")
    KeyValueRow("Command line", info.cmdline.ifBlank { "empty" }.take(120))
}

/** The 2026 unlock check for every identified phone, shown before the root steps. */
@Composable
private fun RootUnlockChecks(state: AppUiState, actions: AppActions) {
    val phones = state.targets.mapNotNull { t -> state.identities[t.rosterKey()]?.let { t to it } }
    if (phones.isEmpty()) {
        NoticeCard("Before rooting, check whether the phone can be unlocked. Identify a phone on Devices, or look it up by hand on the Support table.")
        return
    }
    phones.forEach { (t, identity) ->
        ForgeCard(TITLE_ROOT, t.publicLabel()) {
            UnlockCheckForIdentity(identity, actions)
        }
    }
}

private const val TITLE_ROOT = "Before you root: can this phone be unlocked in 2026?"
