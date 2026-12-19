// Victorious Framework
package ai.rootforge.os.adb

import ai.rootforge.os.adbwifi.WirelessDiscovery
import ai.rootforge.os.adbwifi.WirelessService
import ai.rootforge.os.core.OutputLog
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finds phones whose Wireless debugging is on, on this Wi-Fi network, with Android's NSD
 * (mDNS) service discovery. A scan runs for [SCAN_MS] after a tap and then stops, so the
 * app does not keep multicast traffic going in the background. Nothing is connected to:
 * a found address only fills in the Wireless debugging card.
 */
class AndroidWirelessScanner(context: Context, private val scope: CoroutineScope, private val log: OutputLog) {
    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)
    private val foundState = MutableStateFlow<List<WirelessService>>(emptyList())
    val found: StateFlow<List<WirelessService>> = foundState.asStateFlow()
    private val scanningState = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = scanningState.asStateFlow()

    fun scan() {
        val manager = nsd ?: run { log.error("This phone has no network service discovery."); return }
        if (scanningState.value) return
        scanningState.value = true
        foundState.value = emptyList()
        // Android resolves one service at a time, so found services queue here.
        val queue = Channel<Pair<String, NsdServiceInfo>>(Channel.UNLIMITED)
        val started = listOf(WirelessDiscovery.PAIRING_TYPE, WirelessDiscovery.CONNECT_TYPE).mapNotNull { type ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) { queue.trySend(type to info) }
                override fun onServiceLost(info: NsdServiceInfo) = Unit
                override fun onDiscoveryStarted(serviceType: String) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            runCatching { manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }.map { listener }.getOrNull()
        }
        log.command("Looking for Wireless debugging phones on this Wi-Fi...")
        val resolver = scope.launch {
            for ((type, info) in queue) {
                val resolved = withTimeoutOrNull(RESOLVE_MS) { resolve(manager, info) } ?: continue
                val service = toService(type, resolved) ?: continue
                foundState.value = WirelessDiscovery.merge(foundState.value, service)
            }
        }
        scope.launch {
            delay(SCAN_MS)
            started.forEach { runCatching { manager.stopServiceDiscovery(it) } }
            queue.close()
            resolver.join()
            scanningState.value = false
            val n = foundState.value.size
            log.info(
                if (n == 0) "No Wireless debugging phones found. Turn on Wireless debugging on the other phone, on the same Wi-Fi; " +
                    "for pairing, keep its Pair device with pairing code screen open."
                else "Found $n Wireless debugging service${if (n == 1) "" else "s"}. Tap Use to fill in the address.",
            )
        }
    }

    @Suppress("DEPRECATION") // resolveService is the API that works on every version this app supports.
    private suspend fun resolve(manager: NsdManager, info: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { cont ->
            val listener = object : NsdManager.ResolveListener {
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) { if (cont.isActive) cont.resume(serviceInfo) }
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { if (cont.isActive) cont.resume(null) }
            }
            runCatching { manager.resolveService(info, listener) }.onFailure { if (cont.isActive) cont.resume(null) }
        }

    @Suppress("DEPRECATION") // NsdServiceInfo.host: hostAddresses needs API 34.
    private fun toService(type: String, info: NsdServiceInfo): WirelessService? {
        val kind = WirelessDiscovery.kindOf(info.serviceType ?: type) ?: WirelessDiscovery.kindOf(type) ?: return null
        val host = info.host as? Inet4Address ?: return null
        val name = info.serviceName ?: return null
        return WirelessService(name, kind, "${host.hostAddress}:${info.port}")
    }

    companion object {
        const val SCAN_MS = 8_000L
        const val RESOLVE_MS = 3_000L
    }
}
