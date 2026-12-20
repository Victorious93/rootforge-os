package ai.rootforge.os.ui.screens

import ai.rootforge.os.core.LinkState
import ai.rootforge.os.device.HostPlatform
import ai.rootforge.os.troubleshoot.DeviceNotFoundHelper
import ai.rootforge.os.troubleshoot.HelperHost
import ai.rootforge.os.troubleshoot.StepState
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import ai.rootforge.os.ui.StatusPill
import ai.rootforge.os.ui.theme.ForgeColors
import ai.rootforge.os.usb.UsbScanFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

fun helperHostOf(state: AppUiState): HelperHost = when {
    !HostPlatform.isHostComputer(state.hostCaption) -> HelperHost.PHONE_APP
    state.hostWindows -> HelperHost.WINDOWS_PC
    state.hostMac -> HelperHost.MAC_PC
    else -> HelperHost.LINUX_PC
}

/** True when no phone that RootForge can talk to is listed. */
fun noPhoneFound(state: AppUiState): Boolean = UsbScanFilter.partition(state.targets).flashTargets.isEmpty()

/**
 * "Why isn't my phone showing up?": a button on the Devices screen, and the step-by-step
 * checklist itself, which opens by itself while no phone is found.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceNotFoundHelperSection(state: AppUiState, actions: AppActions) {
    val missing = noPhoneFound(state)
    var opened by rememberSaveable { mutableStateOf(false) }
    val show = missing || opened
    val host = helperHostOf(state)
    val linkMessage = when (val l = state.link) {
        is LinkState.Connecting -> l.message
        is LinkState.Failed -> l.message
        else -> null
    }
    val report = remember(host, state.targets, state.desktopScan, linkMessage) {
        DeviceNotFoundHelper.build(host, state.targets, state.desktopScan, linkMessage)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton(
            if (show && !missing) "Hide: " + DeviceNotFoundHelper.TITLE else DeviceNotFoundHelper.TITLE,
            Icons.Filled.HelpOutline,
            ActionKind.Outline,
        ) { opened = !opened }
    }
    if (!show) return
    ForgeCard(DeviceNotFoundHelper.TITLE, "Steps to try, in order. The step marked \"Likely cause\" is the best one to check first.", Icons.Filled.HelpOutline) {
        Text(report.headline, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        report.steps.forEach { step ->
            val color: Color = when (step.state) {
                StepState.OK -> ForgeColors.Ok
                StepState.LIKELY -> MaterialTheme.colorScheme.secondary
                StepState.CHECK -> ForgeColors.Warn
                StepState.NOT_NEEDED -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(step.number.toString() + ". " + step.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
                    StatusPill(step.state.label, color)
                }
                if (step.state != StepState.NOT_NEEDED) {
                    Text(step.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    step.links.forEach { link ->
                        ActionButton(link.label, Icons.Filled.OpenInBrowser, ActionKind.Outline) { actions.openUrl(link.url) }
                    }
                }
            }
        }
        ActionButton("Scan again", Icons.Filled.Refresh) { actions.identifyDevices() }
    }
}
