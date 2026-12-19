// Victorious Framework
package ai.rootforge.os.ui.screens

import ai.rootforge.os.adbwifi.WirelessAdb
import ai.rootforge.os.adbwifi.WirelessServiceKind
import ai.rootforge.os.ui.ActionButton
import ai.rootforge.os.ui.ActionKind
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.ui.AppUiState
import ai.rootforge.os.ui.ForgeCard
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Wifi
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/** Android 11+ Wireless debugging: the desktop uses the host's adb, the phone app its own TLS client. */
@Composable
fun WirelessAdbCard(state: AppUiState, actions: AppActions) {
    var pairAddress by rememberSaveable { mutableStateOf("") }
    var connectAddress by rememberSaveable { mutableStateOf("") }
    // The code is single-use and never saved.
    var code by remember { mutableStateOf("") }
    ForgeCard("Wireless debugging", "Pair and connect an Android 11+ phone over Wi-Fi", Icons.Filled.Wifi) {
        Text(
            "On the phone: Developer options > Wireless debugging > Pair device with pairing code. " +
                "Type the IP address and port it shows, and its six-digit code. After pairing, connect to the address on the Wireless debugging screen itself (a different port).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ActionButton(
            if (state.wirelessScanning) "Looking..." else "Find phones",
            Icons.Filled.Search,
            ActionKind.Outline,
            enabled = !state.wirelessScanning,
        ) { actions.wirelessScan() }
        for (service in state.wirelessFound) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${service.kind.label} · ${service.address}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                ActionButton("Use") {
                    if (service.kind == WirelessServiceKind.PAIRING) pairAddress = service.address else connectAddress = service.address
                }
            }
        }
        OutlinedTextField(
            pairAddress, { pairAddress = it.trim() }, Modifier.fillMaxWidth(),
            label = { Text("Pairing address (IP:port)") }, singleLine = true,
            isError = pairAddress.isNotEmpty() && !WirelessAdb.isValidAddress(pairAddress),
        )
        OutlinedTextField(
            code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
            label = { Text("Pairing code") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        )
        ActionButton(
            "Pair",
            Icons.Filled.Wifi,
            ActionKind.Primary,
            enabled = WirelessAdb.isValidAddress(pairAddress) && WirelessAdb.isValidCode(code),
        ) {
            actions.wirelessPair(pairAddress, code)
            code = ""
        }
        OutlinedTextField(
            connectAddress, { connectAddress = it.trim() }, Modifier.fillMaxWidth(),
            label = { Text("Connect address (IP:port)") }, singleLine = true,
            isError = connectAddress.isNotEmpty() && !WirelessAdb.isValidAddress(connectAddress),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Connect", enabled = WirelessAdb.isValidAddress(connectAddress)) { actions.wirelessConnect(connectAddress) }
        }
    }
}
