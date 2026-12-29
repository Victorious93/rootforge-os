package ai.rootforge.os.core

import ai.rootforge.os.adb.AdbConnection
import ai.rootforge.os.adb.AdbKeyStore
import ai.rootforge.os.adb.AdbTcpTransport
import ai.rootforge.os.adbwifi.AdbPairing
import ai.rootforge.os.adbwifi.AdbPairingTls
import ai.rootforge.os.adbwifi.AdbTcpSocket
import ai.rootforge.os.adbwifi.AdbTls
import ai.rootforge.os.adbwifi.WirelessAdb
import ai.rootforge.os.adbwifi.isWifi
import ai.rootforge.os.device.DeviceIdentityParser
import ai.rootforge.os.device.DeviceRoster
import ai.rootforge.os.device.SerialMask
import ai.rootforge.os.device.SerialOpLock
import ai.rootforge.os.device.publicLabel
import ai.rootforge.os.device.rosterKey
import ai.rootforge.os.edl.FirehoseClient
import ai.rootforge.os.edl.SaharaClient
import ai.rootforge.os.fastboot.FastbootClient
import ai.rootforge.os.fastboot.FastbootException
import ai.rootforge.os.fastboot.FastbootReconnect
import ai.rootforge.os.fastboot.FastbootReply
import ai.rootforge.os.fastboot.FlashPlanner
import ai.rootforge.os.fastboot.FlashSafety
import ai.rootforge.os.fastboot.RebootTarget
import ai.rootforge.os.fastboot.TargetIdentity
import ai.rootforge.os.usb.UsbScanFilter
import ai.rootforge.os.module.BuiltModule
import ai.rootforge.os.module.InstalledModule
import ai.rootforge.os.module.LocalModules
import ai.rootforge.os.recovery.AdbRootSession
import ai.rootforge.os.recovery.ProcessRootSession
import ai.rootforge.os.recovery.RecoveryCommands
import ai.rootforge.os.recovery.RecoveryInstallResult
import ai.rootforge.os.recovery.RecoveryInstaller
import ai.rootforge.os.recovery.RecoveryProbe
import ai.rootforge.os.recovery.RecoverySource
import ai.rootforge.os.recovery.RootSession
import ai.rootforge.os.module.ModuleArchiveCheck
import ai.rootforge.os.module.ModuleClash
import ai.rootforge.os.module.ModuleClashHit
import ai.rootforge.os.module.ModuleArchiveReport
import ai.rootforge.os.module.ModuleBuilder
import ai.rootforge.os.module.ModuleSpec
import ai.rootforge.os.root.BootImageInfo
import ai.rootforge.os.root.BootImageParser
import ai.rootforge.os.root.RootDetection
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.root.RootPaths
import ai.rootforge.os.root.parsePartitionBytes
import ai.rootforge.os.root.stockBackupSizeMismatch
import ai.rootforge.os.root.stockDumpFinished
import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.BulkTransport
import ai.rootforge.os.usb.TargetMode
import ai.rootforge.os.usb.UsbHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

data class LocalRootSnapshot(
    val detection: RootDetection = RootDetection(emptyList(), null, "Not scanned yet."),
    val modules: List<InstalledModule> = emptyList(),
    val listed: Boolean = false,
)

/**
 * The single place that touches the target. The UI, the bridge for
 * droidcommand-ai and tests all go through here, so every destructive
 * operation passes the same plan, typed confirmation and re-check.
 */
class TargetController(
    private val usb: UsbHost,
    val log: OutputLog,
    val library: Library,
    val approvals: ApprovalCenter,
    private val keyStore: AdbKeyStore,
    private val scope: CoroutineScope,
    private val openTransport: (AttachedTarget) -> BulkTransport = { usb.open(it) },
    private val localPackages: () -> Set<String> = { emptySet() },
    private val canRunLocalSu: Boolean = false,
    /** Wireless debugging pairing needs TLS keying-material export (Android 12+). Null: this phone cannot pair. */
    private val pairExporter: AdbPairingTls.KeyingMaterialExporter? = null,
) {
    /** The phone connected over Wi-Fi, if any. It is listed with the USB devices but never opened over USB. */
    private val wifiTargetState = MutableStateFlow<List<AttachedTarget>>(emptyList())
    val targets: StateFlow<List<AttachedTarget>> = combine(usb.targets, wifiTargetState) { usbList, wifi -> usbList + wifi }
        .stateIn(scope, SharingStarted.Eagerly, usb.targets.value)

    private val linkState = MutableStateFlow<LinkState>(LinkState.Disconnected)
    val link: StateFlow<LinkState> = linkState.asStateFlow()
    private val infoState = MutableStateFlow<TargetInfo?>(null)
    val info: StateFlow<TargetInfo?> = infoState.asStateFlow()
    private val busyState = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = busyState.asStateFlow()
    private val progressState = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = progressState.asStateFlow()
    private val logcatState = MutableStateFlow(false)
    val logcatRunning: StateFlow<Boolean> = logcatState.asStateFlow()
    private val localRootState = MutableStateFlow(LocalRootSnapshot())
    val localRoot: StateFlow<LocalRootSnapshot> = localRootState.asStateFlow()
    private val identityState = MutableStateFlow<Map<String, ai.rootforge.os.device.DeviceIdentity>>(emptyMap())
    val identities: StateFlow<Map<String, ai.rootforge.os.device.DeviceIdentity>> = identityState.asStateFlow()
    private val serialLock = SerialOpLock()
    val serialBusy: StateFlow<Map<String, String>> = serialLock.busyMap
    private val transportGate = Any()
    @Volatile private var transportEpochValue = 0L
    private var adb: AdbConnection? = null
    private var fastboot: FastbootClient? = null
    private var sahara: Pair<SaharaClient, BulkTransport>? = null
    @Volatile private var activeTarget: AttachedTarget? = null
    /** Serial of the phone that is about to reboot; kept across the disconnect. */
    @Volatile private var rebootWaitSerial: String? = null

    fun activeSerial(): String? = activeTarget?.rosterKey()

    /** Bumps when the connected phone changes. Fleet confirm dialogs compare this before and after Allow. */
    fun transportEpoch(): Long = transportEpochValue
    private var logcatJob: Job? = null
    @Volatile private var logcatStop = false

    val currentMode: TargetMode? get() = (linkState.value as? LinkState.Connected)?.mode

    // ----- connection ---------------------------------------------------------------------------------

    fun requestPermission(target: AttachedTarget) {
        log.info("Asking Android for USB access to ${target.vidPid}...")
        usb.requestPermission(target)
    }

    fun disconnect() {
        synchronized(transportGate) { disconnectUnlocked() }
    }

    private fun disconnectUnlocked() {
        val live = activeTarget != null || adb != null || fastboot != null || sahara != null
        if (activeTarget?.isWifi == true) wifiTargetState.value = emptyList()
        logcatStop = true
        adb?.close(); adb = null
        fastboot?.close(); fastboot = null
        sahara?.second?.close(); sahara = null
        activeTarget = null
        firehoseClient = null
        infoState.value = null
        linkState.value = LinkState.Disconnected
        if (live) transportEpochValue++
    }

    /** Drops the link if the connected device was unplugged or re-enumerated (a reboot). */
    fun onTargetsChanged(current: List<AttachedTarget>) {
        val active = activeTarget
        if (active != null && !active.isWifi && current.none { it.deviceName == active.deviceName && it.mode == active.mode }) {
            log.warn("The target disconnected (or changed mode).")
            disconnect()
        }
        identityState.value = DeviceRoster.prune(identityState.value, current + wifiTargetState.value)
        scope.launch { identifyAttached() }
    }

    suspend fun connect(target: AttachedTarget): Result<Unit> {
        if (target.isWifi) return connectWifi(target.serial.orEmpty())
        if (!target.hasPermission) {
            requestPermission(target)
            return Result.failure(IOException("USB permission needed: accept the Android prompt, then connect again."))
        }
        val key = target.rosterKey()
        val blocked = serialLock.connectRefusal(key)
        if (blocked != null) {
            val msg = "Finish the current action ($blocked) before connecting another device."
            log.error(msg)
            return Result.failure(IOException(msg))
        }
        return operationOn(key, "Connecting to ${target.publicLabel()}") {
            linkState.value = LinkState.Connecting("Opening ${target.vidPid}")
            var published = false
            try {
                val transport = openTransport(target)
                synchronized(transportGate) {
                    val other = serialLock.otherBusyAction(key)
                    if (other != null) {
                        transport.close()
                        throw IOException("Finish the current action ($other) before connecting another device.")
                    }
                    disconnectUnlocked()
                    activeTarget = target
                    transportEpochValue++
                    published = true
                }
                when (target.mode) {
                    TargetMode.ADB -> connectAdb(transport, target)
                    TargetMode.FASTBOOT -> connectFastboot(transport, target)
                    TargetMode.EDL -> connectEdl(transport, target)
                    TargetMode.UNKNOWN -> {
                        transport.close()
                        throw IOException("${target.vidPid} is not an ADB, fastboot or EDL interface.")
                    }
                }
            } catch (e: Exception) {
                if (published) disconnect()
                linkState.value = LinkState.Failed(e.message ?: e.javaClass.simpleName)
                throw e
            }
        }
    }

    // ----- Wireless debugging (Android 11+ targets) -------------------------------------------------------

    /**
     * Pairs with a phone's "Pair device with pairing code" screen. The code is never logged.
     * Pairing stores this host's ADB key on the phone; connect to the Wireless debugging
     * address (a different port) afterwards.
     */
    suspend fun pairWifi(address: String, code: String): Result<Unit> {
        if (!WirelessAdb.isValidAddress(address) || !WirelessAdb.isValidCode(code)) {
            return Result.failure(IOException("Type the IP address and port from the pairing screen, and its six-digit code."))
        }
        val exporter = pairExporter
        if (exporter == null) {
            val msg = "Pairing over Wi-Fi needs Android 12 or newer on this phone. Pair from the RootForge desktop app, then connect from here."
            log.error(msg)
            return Result.failure(IOException(msg))
        }
        return operationOn(null, "Pairing over Wi-Fi") {
            val (host, port) = WirelessAdb.hostAndPort(address)
            val key = keyStore.loadOrCreate()
            log.command(WirelessAdb.maskedPairLine(address))
            when (val r = AdbPairingTls.pair(host, port, code, key.tlsKeyPair(), key.publicKeyPayload(), exporter)) {
                is AdbPairing.Result.Paired ->
                    log.info("Paired. Now connect to the address shown on the Wireless debugging screen itself (not the pairing port).")
                is AdbPairing.Result.Failed -> throw IOException(r.reason)
            }
        }
    }

    /** Connects to a paired phone's Wireless debugging address over TLS. */
    suspend fun connectWifi(address: String): Result<Unit> {
        if (!WirelessAdb.isValidAddress(address)) return Result.failure(IOException("Type the address as IP:port."))
        val target = WirelessAdb.target(address)
        val key = target.rosterKey()
        val blocked = serialLock.connectRefusal(key)
        if (blocked != null) {
            val msg = "Finish the current action ($blocked) before connecting another device."
            log.error(msg)
            return Result.failure(IOException(msg))
        }
        return operationOn(key, "Connecting to $address over Wi-Fi") {
            linkState.value = LinkState.Connecting("Opening $address")
            var published = false
            try {
                val (host, port) = WirelessAdb.hostAndPort(address)
                val adbKey = keyStore.loadOrCreate()
                val transport = AdbTcpTransport(AdbTcpSocket.connect(host, port), AdbTls.sslContext(adbKey.tlsKeyPair()))
                synchronized(transportGate) {
                    val other = serialLock.otherBusyAction(key)
                    if (other != null) {
                        transport.close()
                        throw IOException("Finish the current action ($other) before connecting another device.")
                    }
                    disconnectUnlocked()
                    activeTarget = target
                    wifiTargetState.value = listOf(target)
                    transportEpochValue++
                    published = true
                }
                connectAdb(transport, target)
            } catch (e: Exception) {
                if (published) disconnect()
                linkState.value = LinkState.Failed(e.message ?: e.javaClass.simpleName)
                throw e
            }
        }
    }

    private fun connectAdb(transport: BulkTransport, target: AttachedTarget) {
        val conn = AdbConnection(transport, keyStore.loadOrCreate())
        log.command(if (target.isWifi) "adb connect ${target.serial} (Wi-Fi)" else "adb connect (USB ${target.vidPid})")
        conn.connect(onAuthPrompt = {
            log.warn("Look at the target screen: tap Allow USB debugging (tick Always allow to remember this host).")
            linkState.value = LinkState.Connecting("Waiting for you to allow USB debugging on the target")
        })
        synchronized(transportGate) {
            val other = serialLock.otherBusyAction(target.rosterKey())
            if (other != null) {
                conn.close()
                throw IOException("Finish the current action ($other) before connecting another device.")
            }
            adb = conn
        }
        log.out(conn.banner.ifBlank { "connected" })
        linkState.value = LinkState.Connected(TargetMode.ADB, target.publicLabel())
        loadAdbInfo(conn, target)
    }

    private fun connectFastboot(transport: BulkTransport, target: AttachedTarget) {
        val fb = FastbootClient(transport)
        synchronized(transportGate) {
            val other = serialLock.otherBusyAction(target.rosterKey())
            if (other != null) {
                transport.close()
                throw IOException("Finish the current action ($other) before connecting another device.")
            }
            fastboot = fb
        }
        linkState.value = LinkState.Connected(TargetMode.FASTBOOT, target.publicLabel())
        log.command("fastboot getvar all")
        val vars = fb.getvarAll { logMasked(it) }
        val identity = DeviceIdentityParser.fromFastboot(vars, target)
        publishIdentity(identity)
        infoState.value = identity.toTargetInfo()
    }

    private fun connectEdl(transport: BulkTransport, target: AttachedTarget) {
        val client = SaharaClient(transport)
        synchronized(transportGate) {
            val other = serialLock.otherBusyAction(target.rosterKey())
            if (other != null) {
                transport.close()
                throw IOException("Finish the current action ($other) before connecting another device.")
            }
            sahara = client to transport
        }
        linkState.value = LinkState.Connected(TargetMode.EDL, target.publicLabel())
        log.command("sahara: read device identity")
        val d = client.readDeviceInfo()
        val previous = identityState.value[target.rosterKey()]
        val identity = DeviceIdentityParser.fromEdl(target, d.serial, d.msmHwId, previous)
        publishIdentity(identity)
        infoState.value = identity.toTargetInfo()
        logMasked("serial=${d.serial} hwid=${d.msmHwId} sbl=${d.sblVersion}")
    }

    // ----- info ---------------------------------------------------------------------------------------

    private fun loadAdbInfo(conn: AdbConnection, target: AttachedTarget) {
        val p = conn.getprop()
        val pkgs = runCatching { conn.shell("pm list packages").output }.getOrDefault("")
        val identity = DeviceIdentityParser.fromAdb(p, pkgs, target)
        publishIdentity(identity)
        if (activeTarget?.rosterKey() == target.rosterKey()) {
            infoState.value = identity.toTargetInfo()
        }
    }

    private fun publishIdentity(identity: ai.rootforge.os.device.DeviceIdentity) {
        val key = identity.rosterKey().ifEmpty { return }
        identityState.update { it + (key to identity) }
        log.info("Identified ${identity.brand ?: "unknown"} ${identity.model ?: ""} (${identity.codename ?: "no codename"}) · ${identity.mode.label} · serial ${identity.maskedSerial}".replace("  ", " "))
    }

    private fun knownSerials(): List<String> =
        (usb.targets.value.mapNotNull { it.serial } + identityState.value.values.mapNotNull { it.serial } + listOfNotNull(activeTarget?.serial))
            .distinct()

    private fun logMasked(text: String) {
        log.out(SerialMask.replaceKnown(text, knownSerials()))
    }

    suspend fun identifyAttached(force: Boolean = false) {
        val current = usb.targets.value
        identityState.value = DeviceRoster.prune(identityState.value, current + wifiTargetState.value)
        for (target in current) {
            if (target.mode == TargetMode.UNKNOWN) continue
            if (!force && !DeviceRoster.needsIdentify(target, identityState.value)) continue
            runCatching { identifyOne(target) }.onFailure { e ->
                log.warn("Identify ${target.publicLabel()} failed: ${e.message}")
                publishIdentity(DeviceIdentityParser.stub(target, e.message ?: e.javaClass.simpleName))
            }
        }
    }

    private suspend fun identifyOne(target: AttachedTarget) {
        if (!target.hasPermission) {
            publishIdentity(DeviceIdentityParser.stub(target, DeviceRoster.NOTE_USB_PERMISSION))
            return
        }
        val key = target.rosterKey()
        serialLock.withLock(key, SerialOpLock.IDENTIFY_LABEL) {
            val active = activeTarget
            if (active?.rosterKey() == key) {
                when (target.mode) {
                    TargetMode.ADB -> adb?.takeIf { it.connected }?.let { loadAdbInfo(it, target) }
                    TargetMode.FASTBOOT -> fastboot?.let { fb ->
                        val vars = fb.getvarAll { logMasked(it) }
                        val identity = DeviceIdentityParser.fromFastboot(vars, target)
                        publishIdentity(identity)
                        infoState.value = identity.toTargetInfo()
                    }
                    TargetMode.EDL -> sahara?.first?.let { client ->
                        val d = client.readDeviceInfo()
                        val identity = DeviceIdentityParser.fromEdl(target, d.serial, d.msmHwId, identityState.value[key])
                        publishIdentity(identity)
                        infoState.value = identity.toTargetInfo()
                    }
                    TargetMode.UNKNOWN -> Unit
                }
                return@withLock
            }
            val transport = openTransport(target)
            try {
                when (target.mode) {
                    TargetMode.ADB -> {
                        val conn = AdbConnection(transport, keyStore.loadOrCreate())
                        conn.connect(onAuthPrompt = {
                            log.warn("Look at ${target.publicLabel()}: tap Allow USB debugging.")
                        })
                        loadAdbInfo(conn, target)
                        conn.close()
                    }
                    TargetMode.FASTBOOT -> {
                        val fb = FastbootClient(transport)
                        val vars = fb.getvarAll { logMasked(it) }
                        publishIdentity(DeviceIdentityParser.fromFastboot(vars, target))
                        fb.close()
                    }
                    TargetMode.EDL -> {
                        val client = SaharaClient(transport)
                        val d = client.readDeviceInfo()
                        publishIdentity(DeviceIdentityParser.fromEdl(target, d.serial, d.msmHwId, identityState.value[key]))
                        transport.close()
                    }
                    TargetMode.UNKNOWN -> transport.close()
                }
            } catch (e: Exception) {
                runCatching { transport.close() }
                throw e
            }
        }
    }

    suspend fun refreshInfo(): Result<Unit> = operation("Refreshing device info") {
        val target = activeTarget ?: return@operation
        when (currentMode) {
            TargetMode.ADB -> loadAdbInfo(requireAdb(), target)
            TargetMode.FASTBOOT -> {
                val vars = requireFastboot().getvarAll { logMasked(it) }
                val identity = DeviceIdentityParser.fromFastboot(vars, target)
                publishIdentity(identity)
                infoState.value = identity.toTargetInfo()
            }
            else -> Unit
        }
    }

    fun fastbootVars(): Map<String, String> = infoState.value?.takeIf { it.mode == TargetMode.FASTBOOT }?.rows?.toMap().orEmpty()

    internal fun currentIdentity(fastbootVars: Map<String, String>? = null): TargetIdentity =
        TargetIdentity.merge(
            fastbootVars?.let { TargetIdentity.fromFastboot(it) },
            infoState.value?.let { TargetIdentity.fromTargetInfo(it) },
        )

    fun scanUsb() {
        usb.refresh()
        val scan = UsbScanFilter.partition(usb.targets.value)
        log.command("usb scan")
        val serials = knownSerials()
        UsbScanFilter.describe(scan).forEach { line ->
            val masked = SerialMask.replaceKnown(line, serials)
            if (line.startsWith("Ignored ") || line.startsWith("No ADB")) log.info(masked) else log.out(masked)
        }
        scope.launch { identifyAttached(force = true) }
    }

    fun inspectLibraryFile(file: LibraryFile): FileInspection {
        val head = file.file.readPrefix(4096)
        val sha = FileDigest.sha256Hex(file.file)
        return FileInspector.inspect(file.name, file.size, head, sha, FlashSafety.loadSidecar(library, file.name))
    }

    fun verifyLibrarySha256(file: LibraryFile, expectedHex: String): DigestCheck {
        val check = FileDigest.verify(expectedHex, FileDigest.sha256Hex(file.file))
        if (check.ok) log.info("${file.name}: ${check.message}") else log.error("${file.name}: ${check.message}")
        return check
    }

    // ----- ADB ----------------------------------------------------------------------------------------

    suspend fun adbShell(command: String, boundEpoch: Long? = null): Result<ShellOutcome> = operation("adb shell", boundEpoch) {
        log.command("adb shell $command")
        val conn = captureAdb(boundEpoch)
        val r = conn.shell(command, timeoutMs = 120_000) { logMasked(it) }
        if (r.exitCode != null && r.exitCode != 0) log.warn("exit status ${r.exitCode}")
        ShellOutcome(r.output, r.exitCode)
    }

    suspend fun adbReboot(target: String, boundEpoch: Long? = null): Result<Unit> = operation("Reboot ${target.ifBlank { "system" }}", boundEpoch) {
        log.command("adb reboot $target")
        captureAdb(boundEpoch).reboot(target)
        log.info("Reboot requested; the target will reappear in a moment.")
    }

    suspend fun adbInstall(apk: LibraryFile): Result<String> = operation("Install ${apk.name}") {
        val conn = requireAdb()
        val splitNames = ai.rootforge.os.apk.SplitInstall.splitsFor(apk.name, library.files.value.map { it.name })
        if (splitNames.isNotEmpty()) return@operation installSplitApp(conn, apk, splitNames)
        val remote = "/data/local/tmp/rf-install-${System.currentTimeMillis()}.apk"
        log.command("adb push ${apk.name} $remote")
        apk.file.inputStream().use { conn.push(it, apk.size, remote) { d, t -> setProgress("Pushing ${apk.name}", d, t) } }
        clearProgress()
        log.command("adb shell pm install -r $remote")
        val r = conn.shell("pm install -r '$remote'", timeoutMs = 300_000) { log.out(it) }
        conn.shell("rm -f '$remote'")
        if (!r.output.contains("Success")) throw IOException("pm install did not report Success")
        r.output.trim()
    }

    /** A base APK plus its splits from the library, in one `pm install-create` session. */
    private fun installSplitApp(conn: AdbConnection, base: LibraryFile, splitNames: List<String>): String {
        val parts = listOf(base) + splitNames.map { LibraryFile(it, library.fileFor(it)) }
        log.info("${base.name} has ${splitNames.size} split file${if (splitNames.size == 1) "" else "s"} in the library; installing all ${parts.size} together.")
        val stamp = System.currentTimeMillis()
        val remotes = parts.indices.map { "/data/local/tmp/rf-install-$stamp-$it.apk" }
        try {
            parts.forEachIndexed { i, f ->
                log.command("adb push ${f.name} ${remotes[i]}")
                f.file.inputStream().use { conn.push(it, f.size, remotes[i]) { d, t -> setProgress("Pushing ${f.name}", d, t) } }
            }
            clearProgress()
            val create = ai.rootforge.os.apk.SplitInstall.createCommand(parts.sumOf { it.size })
            log.command("adb shell $create")
            val session = ai.rootforge.os.apk.SplitInstall.parseSession(conn.shell(create, timeoutMs = 60_000).output)
                ?: throw IOException("pm install-create did not start a session")
            return try {
                parts.forEachIndexed { i, f ->
                    val write = ai.rootforge.os.apk.SplitInstall.writeCommand(session, i, f.size, remotes[i])
                    log.command("adb shell $write")
                    val w = conn.shell(write, timeoutMs = 300_000)
                    if (!w.output.contains("Success")) throw IOException("pm install-write failed for ${f.name}: ${w.output.trim().take(200)}")
                }
                val commit = ai.rootforge.os.apk.SplitInstall.commitCommand(session)
                log.command("adb shell $commit")
                val r = conn.shell(commit, timeoutMs = 300_000) { log.out(it) }
                if (!r.output.contains("Success")) throw IOException("pm install-commit did not report Success")
                r.output.trim()
            } catch (e: Exception) {
                runCatching { conn.shell(ai.rootforge.os.apk.SplitInstall.abandonCommand(session)) }
                throw e
            }
        } finally {
            clearProgress()
            runCatching { conn.shell("rm -f " + remotes.joinToString(" ") { "'$it'" }) }
        }
    }

    suspend fun adbPush(file: LibraryFile, remotePath: String): Result<Unit> = operation("Push ${file.name}") {
        require(remotePath.startsWith("/")) { "Remote path must be absolute" }
        log.command("adb push ${file.name} $remotePath")
        file.file.inputStream().use { requireAdb().push(it, file.size, remotePath) { d, t -> setProgress("Pushing ${file.name}", d, t) } }
        clearProgress()
        log.info("Pushed ${humanSize(file.size)}.")
    }

    suspend fun adbPull(remotePath: String, saveAs: String): Result<LibraryFile> = operation("Pull $remotePath") {
        pullToLibrary(remotePath, saveAs)
    }

    /** Copies an installed app's APK files (base and splits) into the library. Read-only on the target. */
    suspend fun adbBackupApk(packageName: String): Result<List<LibraryFile>> = operation("Back up $packageName") {
        if (!ai.rootforge.os.apk.ApkBackup.isValidPackage(packageName)) throw IOException("Type a package name such as com.example.app.")
        val cmd = ai.rootforge.os.apk.ApkBackup.pmPathCommand(packageName)
        log.command("adb shell $cmd")
        val paths = ai.rootforge.os.apk.ApkBackup.parsePmPath(requireAdb().shell(cmd, timeoutMs = 30_000).output)
        if (paths.isEmpty()) throw IOException("$packageName is not installed on the target (or pm path gave no APK).")
        val saved = ai.rootforge.os.apk.ApkBackup.parts(packageName, paths).map { pullToLibrary(it.remotePath, it.saveAs) }
        if (saved.size > 1) log.info("$packageName is a split app: keep all ${saved.size} files together to install it again.")
        saved
    }

    /** Lists one directory on the target (`ls -la`), read-only. */
    suspend fun adbListDir(path: String): Result<List<ai.rootforge.os.files.RemoteEntry>> = operation("List $path") {
        val cmd = ai.rootforge.os.files.RemoteFiles.listCommand(path)
        log.command("adb shell $cmd")
        val r = requireAdb().shell(cmd, timeoutMs = 30_000)
        val entries = ai.rootforge.os.files.RemoteFiles.parse(r.output)
        if (entries.isEmpty() && r.exitCode != null && r.exitCode != 0) throw IOException(r.output.trim().ifBlank { "ls failed" }.take(300))
        entries
    }

    suspend fun adbDeviceCheck(): Result<Unit> = operation("Device check") {
        val target = activeTarget ?: throw IOException("No target connected.")
        loadAdbInfo(requireAdb(), target)
        log.command("adb device check")
        infoState.value?.rows?.forEach { (k, v) -> logMasked("$k: $v") }
    }

    suspend fun adbListPackages(thirdPartyOnly: Boolean = false): Result<String> = operation("List packages") {
        val cmd = if (thirdPartyOnly) "pm list packages -3" else "pm list packages"
        log.command("adb shell $cmd")
        requireAdb().shell(cmd, timeoutMs = 60_000) { log.out(it) }.output
    }

    suspend fun debloatScan(): Result<ai.rootforge.os.debloat.DebloatScan> = operation("Debloat scan") {
        val conn = requireAdb()
        ai.rootforge.os.debloat.DebloatRunner(log, approvals).scan { conn.shell(it, timeoutMs = 60_000).output }
    }

    /** The ADB session is captured before the confirm dialog, so the plan never follows a different phone. */
    suspend fun debloatApply(plan: ai.rootforge.os.debloat.DebloatPlan.Ready, dryRun: Boolean): Result<ai.rootforge.os.debloat.DebloatResult> =
        operation("${plan.action.verb} apps") {
            val conn = requireAdb()
            ai.rootforge.os.debloat.DebloatRunner(log, approvals).apply(plan, dryRun) { cmd ->
                val r = conn.shell(cmd, timeoutMs = 60_000)
                r.output to r.exitCode
            }
        }

    /** What `dumpsys package` says about one app on the target, read-only. Null when it is not installed. */
    suspend fun adbAppDetails(packageName: String): Result<ai.rootforge.os.apps.AppDetails?> = operation("App details") {
        val conn = requireAdb()
        ai.rootforge.os.apps.AppManagerRunner(log, approvals).details(packageName) { cmd ->
            val r = conn.shell(cmd, timeoutMs = 30_000)
            r.output to r.exitCode
        }
    }

    /** The ADB session is captured before any confirm dialog, so the action never follows a different phone. */
    suspend fun adbAppAction(action: ai.rootforge.os.apps.AppAction): Result<Boolean> = operation("${action.verb} app") {
        val conn = requireAdb()
        ai.rootforge.os.apps.AppManagerRunner(log, approvals).act(action) { cmd ->
            val r = conn.shell(cmd, timeoutMs = 30_000)
            r.output to r.exitCode
        }
    }

    /** Presses one key on the phone (`input keyevent`). */
    suspend fun adbKey(key: ai.rootforge.os.remote.RemoteKey): Result<Unit> = operation("Press ${key.label}") {
        log.command("adb shell ${key.command}")
        val r = requireAdb().shell(key.command, timeoutMs = 15_000)
        if (r.exitCode != null && r.exitCode != 0) throw IOException(r.output.trim().ifBlank { "input keyevent failed" }.take(300))
    }

    /** Types text on the phone (`input text`). The text is not logged: it may be a password. */
    suspend fun adbTypeText(text: String): Result<Unit> = operation("Type text") {
        val cmd = ai.rootforge.os.remote.RemoteText.command(text)
            ?: throw IOException(ai.rootforge.os.remote.RemoteText.problem(text) ?: "This text cannot be typed.")
        log.command("adb shell input text (${text.length} characters, not logged)")
        val r = requireAdb().shell(cmd, timeoutMs = 30_000)
        if (r.exitCode != null && r.exitCode != 0) throw IOException(r.output.trim().ifBlank { "input text failed" }.take(300))
        log.info("Typed ${text.length} characters on the phone.")
    }

        /** The phone's system properties (`getprop`), read-only. Serial and IMEI values come back masked. */
    suspend fun adbProperties(): Result<List<ai.rootforge.os.props.PhoneProperty>> = operation("Phone properties") {
        log.command("adb shell getprop")
        val props = ai.rootforge.os.props.PhoneProperties.parse(requireAdb().shell(ai.rootforge.os.props.PhoneProperties.COMMAND, timeoutMs = 30_000).output)
        log.info("${props.size} properties read (serial and IMEI values masked).")
        props
    }

    /** The target's running processes (`ps`), read-only. */
    suspend fun adbProcesses(): Result<List<ai.rootforge.os.processes.RunningProcess>> = operation("Running processes") {
        log.command("adb shell ${ai.rootforge.os.processes.ProcessList.COMMAND}")
        val list = ai.rootforge.os.processes.ProcessList.parse(requireAdb().shell(ai.rootforge.os.processes.ProcessList.COMMAND, timeoutMs = 30_000).output)
        if (list.isEmpty()) log.warn("The phone's ps gave no process list RootForge could read.")
        else log.info("${list.size} processes running.")
        list
    }

    /** Which apps take the most room, from `dumpsys diskstats` (sizes can be up to a day old). Read-only. */
    suspend fun adbStorage(): Result<ai.rootforge.os.storage.StorageReport> = operation("Storage by app") {
        log.command("adb shell ${ai.rootforge.os.storage.StorageByApp.COMMAND}")
        val report = ai.rootforge.os.storage.StorageByApp.parse(requireAdb().shell(ai.rootforge.os.storage.StorageByApp.COMMAND, timeoutMs = 60_000).output)
        report.rows().forEach { (k, v) -> log.out("$k: $v") }
        report.biggest().forEach { log.out("${it.packageName}: ${it.label}") }
        if (report.apps.isEmpty()) log.info("The phone has no per-app sizes yet. Android measures them about once a day.")
        report
    }

    /** Crashes still held in the phone's crash log buffer, grouped by app, newest first. Read-only. */
    suspend fun adbCrashes(): Result<List<ai.rootforge.os.crash.CrashGroup>> = operation("Crash reports") {
        log.command("adb shell ${ai.rootforge.os.crash.CrashReports.COMMAND}")
        val groups = ai.rootforge.os.crash.CrashReports.group(
            ai.rootforge.os.crash.CrashReports.parse(requireAdb().shell(ai.rootforge.os.crash.CrashReports.COMMAND, timeoutMs = 30_000).output),
        )
        if (groups.isEmpty()) log.info("No crashes in the phone's crash log since it last restarted.")
        groups.forEach { log.out(ai.rootforge.os.crash.CrashReports.describe(it)) }
        groups
    }

    /** Which apps the user installed hold camera, microphone, location and other guarded permissions. Read-only. */
    suspend fun adbPermissionAudit(): Result<ai.rootforge.os.privacy.PermissionReport> = operation("Permission audit") {
        log.command("adb shell pm list packages -3; dumpsys package <each> | grep granted=true")
        log.info("Reading every app you installed. This can take a minute on a phone with many apps.")
        val report = ai.rootforge.os.privacy.PermissionAudit.parse(requireAdb().shell(ai.rootforge.os.privacy.PermissionAudit.COMMAND, timeoutMs = 240_000).output)
        log.info("${report.apps.size} apps you installed were checked.")
        report.byGroup().forEach { (g, apps) -> log.out("${g.label} (${apps.size}): ${apps.joinToString(", ")}") }
        report.backgroundLocation().takeIf { it.isNotEmpty() }?.let { log.warn("Location all the time: ${it.joinToString(", ")}") }
        report
    }

    /** Writes every package on the phone (user or maker, enabled, version, installer) to a CSV in the library. Read-only on the phone. */
    suspend fun adbExportApps(): Result<LibraryFile> = operation("Export app list") {
        log.command("adb shell pm list packages -f -i -U --show-versioncode; pm list packages -3; pm list packages -d")
        val apps = ai.rootforge.os.apps.AppInventory.parse(requireAdb().shell(ai.rootforge.os.apps.AppInventory.COMMAND, timeoutMs = 60_000).output)
        if (apps.isEmpty()) throw IOException("The phone gave no package list RootForge could read.")
        val dest = library.fileFor(ai.rootforge.os.apps.AppInventory.fileName(System.currentTimeMillis()))
        dest.writeText(ai.rootforge.os.apps.AppInventory.csv(apps))
        library.refresh()
        log.info(ai.rootforge.os.apps.AppInventory.summary(apps))
        log.info("Saved the list to the library as ${dest.name}.")
        LibraryFile(dest.name, dest)
    }

    /** Screen size, density, animation speed and stay-awake, read-only. */
    suspend fun adbDisplay(): Result<ai.rootforge.os.display.DisplayState> = operation("Display settings") {
        log.command("adb shell wm size; wm density; settings get global *_animation_scale; stay_on_while_plugged_in")
        val s = ai.rootforge.os.display.DisplayTweaks.parse(requireAdb().shell(ai.rootforge.os.display.DisplayTweaks.COMMAND, timeoutMs = 30_000).output)
        s.rows().forEach { (k, v) -> log.out("$k: $v") }
        s
    }

    /** Applies one display tweak, then reads the settings back. Each tweak can be reset from the same card. */
    suspend fun adbDisplayAction(action: ai.rootforge.os.display.DisplayAction): Result<ai.rootforge.os.display.DisplayState> = operation(action.label) {
        val cmd = action.command() ?: throw IOException("That value is outside what RootForge allows (density ${ai.rootforge.os.display.DisplayTweaks.DENSITY_RANGE.first}-${ai.rootforge.os.display.DisplayTweaks.DENSITY_RANGE.last} dpi).")
        val conn = requireAdb()
        log.command("adb shell $cmd")
        val r = conn.shell(cmd, timeoutMs = 30_000)
        if (r.exitCode != null && r.exitCode != 0) throw IOException(r.output.trim().ifBlank { "the phone refused the change" }.take(300))
        val s = ai.rootforge.os.display.DisplayTweaks.parse(conn.shell(ai.rootforge.os.display.DisplayTweaks.COMMAND, timeoutMs = 30_000).output)
        s.rows().forEach { (k, v) -> log.out("$k: $v") }
        s
    }

    /** Addresses, Wi-Fi link and an internet and name-lookup test, run on the phone. Read-only. */
    suspend fun adbNetwork(): Result<ai.rootforge.os.network.NetworkReport> = operation("Network check-up") {
        log.command("adb shell ip -o addr; dumpsys wifi | grep mWifiInfo; ping -c 3 1.1.1.1; ping -c 1 dns.google")
        val report = ai.rootforge.os.network.NetworkCheckup.parse(requireAdb().shell(ai.rootforge.os.network.NetworkCheckup.COMMAND, timeoutMs = 30_000).output)
        report.rows().forEach { (k, v) -> log.out("$k: $v") }
        report.warnings().forEach { log.warn(it) }
        report
    }

        /** Battery and storage of the connected phone, read-only. */
    suspend fun adbHealth(): Result<ai.rootforge.os.health.HealthReport> = operation("Phone health") {
        log.command("adb shell dumpsys battery; df -k /data /sdcard")
        val report = ai.rootforge.os.health.PhoneHealth.parse(requireAdb().shell(ai.rootforge.os.health.PhoneHealth.COMMAND, timeoutMs = 30_000).output)
        report.rows().forEach { (k, v) -> log.out("$k: $v") }
        report.warnings().forEach { log.warn(it) }
        report
    }

    /** Play Integrity check-up of the connected phone. Read-only: getprop, getenforce, pm list packages. */
    suspend fun adbIntegrityCheckup(): Result<ai.rootforge.os.integrity.IntegrityCheckup> = operation("Play Integrity check-up") {
        log.command("adb shell getprop; getenforce; pm list packages")
        val report = ai.rootforge.os.integrity.PlayIntegrityCheckup.parse(
            requireAdb().shell(ai.rootforge.os.integrity.PlayIntegrityCheckup.COMMAND, timeoutMs = 30_000).output,
        )
        logIntegrityCheckup(report)
        report
    }

    /** Play Integrity check-up of this phone, read without ADB. Read-only. */
    suspend fun localIntegrityCheckup(): Result<ai.rootforge.os.integrity.IntegrityCheckup> = operation("Play Integrity check-up (this phone)") {
        log.command("getprop; getenforce; pm list packages")
        val out = ai.rootforge.os.recovery.ProcessCapture.run(
            listOf("sh", "-c", ai.rootforge.os.integrity.PlayIntegrityCheckup.COMMAND), 30_000,
        ).output
        val report = ai.rootforge.os.integrity.PlayIntegrityCheckup.parse(
            ai.rootforge.os.integrity.PlayIntegrityCheckup.dropUntrustedPackageList(out),
        )
        logIntegrityCheckup(report)
        report
    }

    private fun logIntegrityCheckup(report: ai.rootforge.os.integrity.IntegrityCheckup) {
        report.logLines().forEach { log.out(it) }
        log.info(ai.rootforge.os.integrity.PlayIntegrityCheckup.ESTIMATE_NOTE)
    }

    suspend fun adbScreenInfo(): Result<Unit> = operation("Screen info") {
        val conn = requireAdb()
        log.command("adb shell wm size")
        conn.shell("wm size") { log.out(it) }
        log.command("adb shell wm density")
        conn.shell("wm density") { log.out(it) }
    }

    suspend fun adbScreenshot(): Result<LibraryFile> = operation("Screenshot") {
        val remote = "/sdcard/Download/rf-screencap.png"
        log.command("adb shell screencap -p $remote")
        val cap = requireAdb().shell("screencap -p '$remote'", timeoutMs = 30_000) { log.out(it) }
        if (cap.exitCode != null && cap.exitCode != 0) throw IOException("screencap failed (exit ${cap.exitCode})")
        pullToLibrary(remote, "rf-screencap.png")
    }

    suspend fun adbScreenRecord(seconds: Int): Result<LibraryFile> = operation("Screen record") {
        val cmd = ai.rootforge.os.screen.ScreenRecord.command(seconds)
        val conn = requireAdb()
        log.command("adb shell $cmd")
        log.info("Recording the target's screen for $seconds s. The target shows nothing while it records.")
        val r = conn.shell(cmd, timeoutMs = ai.rootforge.os.screen.ScreenRecord.timeoutMs(seconds)) { log.out(it) }
        if (r.exitCode != null && r.exitCode != 0) throw IOException("screenrecord failed (exit ${r.exitCode})")
        val saved = pullToLibrary(ai.rootforge.os.screen.ScreenRecord.REMOTE_PATH, ai.rootforge.os.screen.ScreenRecord.libraryName(System.currentTimeMillis()))
        conn.shell("rm -f ${ai.rootforge.os.screen.ScreenRecord.REMOTE_PATH}")
        saved
    }

    suspend fun adbSideload(zip: LibraryFile): Result<Unit> = operation("Sideload ${zip.name}") {
        val conn = requireAdb()
        if (!conn.banner.startsWith("sideload")) {
            throw IOException("The target is not in sideload mode (banner '${conn.banner.take(24)}'). In recovery choose Apply update, then Apply from ADB.")
        }
        log.command("adb sideload ${zip.name}")
        conn.sideload(zip.file, progress = { done, total -> setProgress("Sideloading", done, total) })
        clearProgress()
        log.info("Sideload finished; check the target screen for the result.")
    }

    fun startLogcat(filter: String = "") {
        if (logcatState.value) return
        val conn = adb ?: run { log.error("Connect to a target over ADB first."); return }
        logcatStop = false
        logcatState.value = true
        logcatJob = scope.launch(Dispatchers.IO) {
            try {
                serialLock.withLock(activeTarget?.rosterKey(), "Logcat") {
                    busyState.value = "Logcat"
                    log.command("adb logcat -v threadtime $filter".trim())
                    try {
                        conn.streamShell("logcat -v threadtime $filter".trim(), { logcatStop }) { logMasked(it) }
                    } catch (e: Exception) {
                        log.error("logcat ended: ${e.message}")
                    } finally {
                        logcatState.value = false
                    }
                }
            } finally {
                refreshBusy()
            }
        }
    }

    fun stopLogcat() {
        logcatStop = true
    }

    // ----- fastboot -----------------------------------------------------------------------------------

    suspend fun fastbootPartitionInfo(): Result<Unit> = operation("Partition info") {
        log.command("fastboot getvar all")
        val fb = requireFastboot()
        val vars = fb.getvarAll { logMasked(it) }
        vars.filterKeys { it.startsWith("partition-") || it in setOf("product", "current-slot", "slot-count") }
            .toSortedMap()
            .forEach { (k, v) -> logMasked("$k: $v") }
        val target = activeTarget
        if (target != null) {
            val identity = DeviceIdentityParser.fromFastboot(vars, target)
            publishIdentity(identity)
            infoState.value = identity.toTargetInfo()
        }
    }

    suspend fun fastbootCommand(command: String): Result<String> = operation("fastboot $command") {
        log.command("fastboot $command")
        val fb = requireFastboot()
        when (val r = fb.command(command, 60_000) { log.out(it) }) {
            is FastbootReply.Okay -> r.message.also { if (it.isNotBlank()) log.out(it) }
            is FastbootReply.Fail -> throw FastbootException(r.message)
            is FastbootReply.Data -> throw FastbootException("unexpected DATA reply")
        }
    }

    suspend fun fastbootReboot(target: RebootTarget, boundEpoch: Long? = null): Result<Unit> = operation("Reboot ${target.label}", boundEpoch) {
        log.command("fastboot ${target.command}")
        captureFastboot(boundEpoch).reboot(target)
        log.info("Reboot requested.")
    }

    suspend fun fastbootFlash(partition: String, image: LibraryFile, source: String = "RootForge OS"): Result<Unit> =
        operation("Flash $partition") {
            val fb = requireFastboot()
            val vars = fb.getvarAll()
            val identity = currentIdentity(vars)
            val safety = FlashSafety.evaluateLibrary(library, image, identity)
            FlashSafety.refuse(log, safety)
            val head = image.file.readPrefix(4096)
            val plan = FlashPlanner.plan(
                partition = partition,
                slot = vars["current-slot"],
                imageName = image.name,
                imageSize = image.size,
                imageHead = head,
                maxDownload = FastbootClient.parseNumber(vars["max-download-size"]),
                deviceUnlocked = vars["unlocked"]?.let { it == "yes" || it == "true" },
            )
            if (!plan.allowed) {
                plan.blockers.forEach { log.error("Refused: $it") }
                throw IOException("Refused: " + plan.blockers.first())
            }
            val approved = approvals.request(
                title = "Flash ${plan.partition}",
                lines = plan.lines + safety.planLines(identity),
                source = source,
                phrase = plan.confirmationPhrase,
            )
            if (!approved) throw IOException("Flash was not confirmed; nothing was written.")
            // Re-check immediately before writing: the plan is only valid for the device it described.
            val after = fb.getvarAll()
            if (after["unlocked"] != vars["unlocked"] || after["current-slot"] != vars["current-slot"] || after["serialno"] != vars["serialno"]) {
                throw IOException("The device state changed after you confirmed; nothing was written. Start again.")
            }
            FlashSafety.refuse(log, FlashSafety.evaluateLibrary(library, image, currentIdentity(after)))
            log.command("fastboot flash $partition ${image.name}")
            image.file.inputStream().buffered().use {
                fb.flash(partition, it, image.size, { d, t -> setProgress("Flashing $partition", d, t) }) { line -> log.out(line) }
            }
            clearProgress()
            log.info("Flashed $partition.")
        }

    suspend fun fastbootBootImage(image: LibraryFile): Result<Unit> = operation("Boot ${image.name} (temporary)") {
        val head = image.file.readPrefix(8)
        if (String(head, Charsets.ISO_8859_1) != "ANDROID!") throw IOException("${image.name} is not an Android boot image.")
        log.command("fastboot boot ${image.name}")
        image.file.inputStream().buffered().use {
            requireFastboot().bootImage(it, image.size, { d, t -> setProgress("Sending ${image.name}", d, t) }) { line -> log.out(line) }
        }
        clearProgress()
        log.info("The image was sent; the device boots it once and nothing is written.")
    }

    suspend fun fastbootSetSlot(slot: String, source: String = "RootForge OS"): Result<Unit> = operation("Switch to slot $slot") {
        val fb = requireFastboot()
        val vars = fb.getvarAll()
        if ((vars["slot-count"]?.toIntOrNull() ?: 0) < 2) throw IOException("This device reports no A/B slots.")
        val ok = approvals.request(
            title = "Switch active slot to $slot",
            lines = listOf("Current slot: ${vars["current-slot"] ?: "unknown"}", "New slot: $slot", "If the other slot holds an older or incomplete build the device may not boot."),
            source = source,
            phrase = "SLOT $slot",
        )
        if (!ok) throw IOException("Not confirmed; slot unchanged.")
        log.command("fastboot set_active:$slot")
        fb.setActiveSlot(slot)
        val after = fb.getvarAll { logMasked(it) }
        val target = activeTarget
        if (target != null) {
            val identity = DeviceIdentityParser.fromFastboot(after, target)
            publishIdentity(identity)
            infoState.value = identity.toTargetInfo()
        }
    }

    suspend fun fastbootErase(partition: String): Result<Unit> = operation("Erase $partition") {
        FastbootClient.requirePartitionName(partition)
        val fb = captureFastboot(null)
        val ok = approvals.request(
            title = "Erase $partition",
            lines = listOf("Partition: $partition", "Erasing destroys its contents permanently.", if (partition == "userdata") "All user data on the target will be lost." else "Make sure you have a backup."),
            phrase = "ERASE $partition",
        )
        if (!ok) throw IOException("Not confirmed; nothing erased.")
        if (fastboot !== fb) throw IOException("The connected device changed after you confirmed; nothing was erased.")
        log.command("fastboot erase $partition")
        fb.erase(partition)
    }

    suspend fun fastbootUnlock(source: String = "RootForge OS"): Result<Unit> = operation("Unlock bootloader") {
        val fb = requireFastboot()
        val vars = fb.getvarAll()
        if (vars["unlocked"] == "yes") throw IOException("The bootloader is already unlocked.")
        val ok = approvals.request(
            title = "Unlock bootloader",
            lines = listOf(
                "Unlocking ERASES ALL DATA on the target (factory reset).",
                "It can trip tamper flags (Knox, Widevine L1, banking apps) and void warranty.",
                "The target will ask you to confirm with its volume and power keys.",
                "Product: ${vars["product"] ?: "unknown"}",
            ),
            source = source,
            phrase = "UNLOCK",
        )
        if (!ok) throw IOException("Not confirmed; the bootloader was not touched.")
        log.command("fastboot flashing unlock")
        when (val r = fb.command("flashing unlock", 60_000) { log.out(it) }) {
            is FastbootReply.Okay -> log.info("Accepted. Follow the prompt on the target screen.")
            is FastbootReply.Fail -> {
                log.warn("flashing unlock refused (${r.message}); trying oem unlock")
                fb.run("oem unlock", 60_000) { log.out(it) }
            }
            is FastbootReply.Data -> throw FastbootException("unexpected DATA reply")
        }
    }

    suspend fun fastbootLock(source: String = "RootForge OS"): Result<Unit> = operation("Lock bootloader") {
        val fb = requireFastboot()
        val vars = fb.getvarAll()
        val ok = approvals.request(
            title = "Lock bootloader",
            lines = listOf(
                "Locking ERASES ALL DATA on the target.",
                "Do NOT lock with a custom or patched boot, recovery or vendor image installed: with verified boot enforced the device will refuse to start (a hard brick on many models).",
                "Product: ${vars["product"] ?: "unknown"}",
            ),
            source = source,
            phrase = "LOCK",
        )
        if (!ok) throw IOException("Not confirmed; the bootloader was not touched.")
        log.command("fastboot flashing lock")
        fb.run("flashing lock", 60_000) { log.out(it) }
    }

    // ----- EDL ----------------------------------------------------------------------------------------

    suspend fun edlUploadProgrammer(programmer: LibraryFile, source: String = "RootForge OS"): Result<Unit> = operation("Upload programmer") {
        val (client, _) = sahara ?: throw IOException("Connect to an EDL device first.")
        val ok = approvals.request(
            title = "Send programmer to the EDL device",
            lines = listOf(
                "File: ${programmer.name} (${humanSize(programmer.size)})",
                "The programmer runs with full control of the storage. Use only the loader built for this exact model and OEM.",
                "On a Secure Boot device the chip will reject an unsigned or foreign loader.",
            ),
            source = source,
            phrase = "EDL",
        )
        if (!ok) throw IOException("Not confirmed; nothing was sent.")
        if (sahara?.first !== client) {
            throw IOException("The connected device changed after you confirmed; nothing was sent.")
        }
        log.command("sahara: upload ${programmer.name}")
        client.uploadProgrammer(programmer.file.readBytes()) { d, t -> setProgress("Uploading programmer", d, t) }
        clearProgress()
        log.info("Programmer accepted. Firehose operations are now available.")
    }

    suspend fun firehoseConfigure(memory: String): Result<Unit> = operation("Firehose configure") {
        val fh = firehose()
        fh.configure(memory) { log.out(it) }
        log.info("Configured (max payload ${fh.maxPayload} bytes).")
    }

    suspend fun firehoseStorageInfo(lun: Int): Result<Unit> = operation("Firehose storage info") {
        firehose().storageInfo(lun) { log.out(it) }
    }

    suspend fun firehoseProgram(lun: Int, startSector: Long, sectorSize: Int, image: LibraryFile): Result<Unit> = operation("Firehose program") {
        val fh = firehose()
        val transport = sahara?.second
        val ok = approvals.request(
            title = "Write raw sectors via Firehose",
            lines = listOf("LUN $lun, start sector $startSector, sector size $sectorSize", "File: ${image.name} (${humanSize(image.size)})", "This overwrites storage at that exact location with no partition awareness."),
            phrase = "WRITE LUN $lun SECTOR $startSector",
        )
        if (!ok) throw IOException("Not confirmed; nothing was written.")
        if (sahara?.second !== transport || firehoseClient !== fh) {
            throw IOException("The connected device changed after you confirmed; nothing was written.")
        }
        log.command("firehose program lun=$lun start=$startSector")
        image.file.inputStream().buffered().use {
            fh.programRaw(lun, startSector, sectorSize, it, image.size, { l -> log.out(l) }) { d, t -> setProgress("Writing", d, t) }
        }
        clearProgress()
    }

    suspend fun firehoseReset(): Result<Unit> = operation("Firehose reset") { firehose().reset { log.out(it) } }

    private var firehoseClient: FirehoseClient? = null
    private fun firehose(): FirehoseClient {
        val transport = sahara?.second ?: throw IOException("Connect to an EDL device first.")
        return firehoseClient ?: FirehoseClient(transport).also { firehoseClient = it }
    }

    // ----- root workflows -----------------------------------------------------------------------------

    fun inspectBootImage(file: LibraryFile): BootImageParser.Result {
        RandomAccessFile(file.file, "r").use { raf ->
            val head = ByteArray(minOf(4096L, raf.length()).toInt()).also { raf.readFully(it) }
            val tailLen = minOf(65536L, raf.length()).toInt()
            raf.seek(raf.length() - tailLen)
            val tail = ByteArray(tailLen).also { raf.readFully(it) }
            return BootImageParser.parse(head, tail, raf.length())
        }
    }

    fun bootImageInfoOrNull(file: LibraryFile): BootImageInfo? = (inspectBootImage(file) as? BootImageParser.Result.Ok)?.info

    private fun installedManagers(conn: AdbConnection): List<RootManager> {
        val out = conn.shell("pm list packages").output
        return RootManager.entries.filter { out.contains("package:${it.packageName}") }
    }

    suspend fun stageBootImage(image: LibraryFile): Result<Unit> = operation("Stage boot image on target") {
        val parsed = inspectBootImage(image)
        if (parsed is BootImageParser.Result.Invalid) throw IOException(parsed.reason)
        val path = RootPaths.stagedBootPath()
        log.command("adb push ${image.name} $path")
        image.file.inputStream().use { requireAdb().push(it, image.size, path) { d, t -> setProgress("Staging boot image", d, t) } }
        clearProgress()
        log.info("Staged at $path. Patch it with the manager app, then fetch the result.")
    }

    suspend fun launchManager(manager: RootManager): Result<Unit> = operation("Open ${manager.label} on target") {
        val conn = requireAdb()
        if (!installedManagers(conn).contains(manager)) throw IOException("${manager.label} is not installed on the target. Install its APK first.")
        log.command("adb shell monkey -p ${manager.packageName}")
        conn.shell("monkey -p ${manager.packageName} -c android.intent.category.LAUNCHER 1") { log.out(it) }
    }

    suspend fun findPatchedImage(manager: RootManager): Result<String?> = operation("Look for patched image") {
        val out = requireAdb().shell("ls -t ${RootPaths.DOWNLOAD_DIR}").output
        out.lines().map { it.trim() }.firstOrNull { it.startsWith(manager.patchedPrefix) && it.endsWith(".img") }
            .also { log.info(it?.let { n -> "Found $n" } ?: "No ${manager.patchedPrefix}*.img in Download yet.") }
    }

    suspend fun pullPatchedImage(remoteName: String): Result<LibraryFile> {
        require(Regex("[A-Za-z0-9._-]+\\.img").matches(remoteName)) { "unexpected file name" }
        return adbPull("${RootPaths.DOWNLOAD_DIR}/$remoteName", remoteName)
    }

    suspend fun oneTapRootProbe(): Result<Triple<ai.rootforge.os.root.RootDeviceProbe, ai.rootforge.os.root.RootRecommendation, ai.rootforge.os.root.RootBackupRecord?>> =
        operation("Check phone for One-Tap Root") { oneTapRootEngine().probe() }

    suspend fun oneTapRootReadStock(probe: ai.rootforge.os.root.RootDeviceProbe, partition: String): Result<LibraryFile> =
        operation("Read stock $partition image from phone") { oneTapRootEngine().readStockFromPhone(probe, partition) }

    suspend fun oneTapRootBackupAndStage(
        probe: ai.rootforge.os.root.RootDeviceProbe,
        stockImage: LibraryFile,
        manager: RootManager,
        partition: String,
    ): Result<ai.rootforge.os.root.RootBackupRecord> =
        operation("Back up stock image and stage for ${manager.label}") {
            oneTapRootEngine().backupAndStage(probe, stockImage, manager, partition)
        }

    suspend fun oneTapRootPullPatched(
        probe: ai.rootforge.os.root.RootDeviceProbe,
        manager: RootManager,
        backup: ai.rootforge.os.root.RootBackupRecord,
    ): Result<Pair<LibraryFile, ai.rootforge.os.root.RootBackupRecord>> =
        operation("Pull and verify patched ${manager.label} image") {
            oneTapRootEngine().pullAndVerifyPatched(probe, manager, backup)
        }

    suspend fun oneTapRootBootOnce(
        probe: ai.rootforge.os.root.RootDeviceProbe,
        patchedImage: LibraryFile,
        partition: String,
    ): Result<Unit> =
        operation("Boot ${patchedImage.name} once to test") {
            oneTapRootEngine().bootOnceToTest(probe, patchedImage, partition)
        }

    suspend fun oneTapRootFlash(
        probe: ai.rootforge.os.root.RootDeviceProbe,
        backup: ai.rootforge.os.root.RootBackupRecord,
        patchedImage: LibraryFile,
        partition: String,
        manager: RootManager,
    ): Result<Unit> =
        operation("One-Tap Root (${manager.label} on $partition)") {
            oneTapRootEngine().flashOneTap(probe, backup, patchedImage, partition, manager)
        }

    suspend fun oneTapRootVerify(manager: RootManager): Result<ai.rootforge.os.root.RootVerifyResult> =
        operation("Verify ${manager.label} root") {
            oneTapRootEngine().verifyRoot(manager)
        }

    suspend fun oneTapRootUndo(
        probe: ai.rootforge.os.root.RootDeviceProbe?,
        backup: ai.rootforge.os.root.RootBackupRecord,
    ): Result<Unit> =
        operation("One-Tap Undo (restore original ${backup.partition})") {
            oneTapRootEngine().undoOneTap(probe, backup)
        }


    // ----- Multi-phone check-up ----------------------------------------------------------------------------

    /**
     * Read-only check-up of every phone this phone sees over USB, the phone connected over Wireless
     * debugging, and optionally this phone itself. Reads only: getprop, pm list packages, dumpsys battery,
     * df, getenforce, fastboot getvar all. Phones that are not the connected one are opened, read and closed
     * again, like the read-only identify step; the connected phone stays connected.
     */
    suspend fun multiPhoneCheckup(includeThisPhone: Boolean): Result<ai.rootforge.os.checkup.MultiPhoneReport> =
        operationOn(null, "Multi-phone check-up") {
            usb.refresh()
            val probes = mutableListOf<ai.rootforge.os.checkup.CheckupProbe>()
            val all = usb.targets.value + wifiTargetState.value
            for (target in all) {
                probes += runCatching { androidCheckupProbe(target) }.getOrElse { e ->
                    ai.rootforge.os.checkup.CheckupProbe(
                        target,
                        ai.rootforge.os.checkup.MultiPhoneCheckup.modeFromAndroid(target, null, target.isWifi, e.message ?: "failed"),
                        identityState.value[target.rosterKey()],
                        problems = listOf("This phone could not be read: " + (e.message ?: e.javaClass.simpleName)),
                    )
                }
            }
            if (includeThisPhone) probes += thisPhoneProbe()
            val report = ai.rootforge.os.checkup.MultiPhoneCheckup.build(probes, checkupNow())
            log.command("multi-phone check-up (read-only)")
            report.summary.lines().forEach { log.out(it) }
            report
        }

    private fun androidCheckupProbe(target: AttachedTarget): ai.rootforge.os.checkup.CheckupProbe {
        val wifi = target.isWifi
        val key = target.rosterKey()
        val known = identityState.value[key]
        if (!target.hasPermission && !wifi) {
            return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.CheckupMode.NO_PERMISSION, known, problems = listOf("Allow USB access for this phone on the Devices screen, then check again."))
        }
        if (target.mode == TargetMode.EDL) {
            return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.CheckupMode.EDL, known, problems = listOf("In emergency download mode the phone cannot answer questions about battery, root or integrity."))
        }
        if (target.mode == TargetMode.UNKNOWN) return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.CheckupMode.UNKNOWN, known)
        val active = activeTarget?.rosterKey() == key
        if (wifi && !active) {
            return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.CheckupMode.OFFLINE, known, problems = listOf("Connect this phone over Wireless debugging first."))
        }
        var banner: String? = null
        var identity = known
        var health: String? = null
        var integrity: String? = null
        val problems = mutableListOf<String>()

        fun readAdb(conn: AdbConnection) {
            banner = conn.banner
            val kind = banner?.substringBefore("::")?.trim()?.lowercase()
            if (identity == null || DeviceRoster.isAccessStub(identity!!)) {
                val pkgs = runCatching { conn.shell("pm list packages", timeoutMs = 15_000).output }.getOrDefault("")
                identity = DeviceIdentityParser.fromAdb(conn.getprop(), pkgs, target)
            }
            if (kind == "recovery" || kind == "sideload") {
                problems += "Battery, storage and Play Integrity signs can only be read while Android is running."
                return
            }
            health = runCatching { conn.shell(ai.rootforge.os.health.PhoneHealth.COMMAND, timeoutMs = 30_000).output }.getOrNull()
            if (health == null) problems += "Battery and storage could not be read."
            integrity = runCatching { conn.shell(ai.rootforge.os.integrity.PlayIntegrityCheckup.COMMAND, timeoutMs = 30_000).output }.getOrNull()
            if (integrity == null) problems += "Play Integrity signs could not be read."
        }

        if (target.mode == TargetMode.ADB) {
            if (active) {
                val conn = adb?.takeIf { it.connected }
                    ?: return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.MultiPhoneCheckup.modeFromAndroid(target, null, wifi, "offline"), known, problems = listOf("The connected phone did not answer."))
                readAdb(conn)
            } else {
                val transport = openTransport(target)
                try {
                    val conn = AdbConnection(transport, keyStore.loadOrCreate())
                    try {
                        conn.connect(promptTimeoutMs = 4_000)
                    } catch (e: Exception) {
                        runCatching { conn.close() }
                        val mode = ai.rootforge.os.checkup.MultiPhoneCheckup.modeFromAndroid(target, null, wifi, e.message ?: "failed")
                        val note = if (mode == ai.rootforge.os.checkup.CheckupMode.UNAUTHORIZED) {
                            "Unlock this phone and tap Allow USB debugging, then check again."
                        } else {
                            "This phone did not answer over USB debugging."
                        }
                        return ai.rootforge.os.checkup.CheckupProbe(target, mode, known, problems = listOf(note))
                    }
                    readAdb(conn)
                    conn.close()
                } finally {
                    runCatching { transport.close() }
                }
            }
            return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.MultiPhoneCheckup.modeFromAndroid(target, banner, wifi), identity, health, integrity, problems)
        }

        // Fastboot
        if (active) {
            fastboot?.let { fb ->
                if (identity == null) identity = DeviceIdentityParser.fromFastboot(fb.getvarAll { }, target)
            }
        } else {
            val transport = openTransport(target)
            try {
                val fb = FastbootClient(transport)
                identity = DeviceIdentityParser.fromFastboot(fb.getvarAll { }, target)
                fb.close()
            } catch (e: Exception) {
                problems += "The bootloader did not answer."
            } finally {
                runCatching { transport.close() }
            }
        }
        return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.CheckupMode.FASTBOOT, identity, null, null, problems)
    }

    private fun thisPhoneProbe(): ai.rootforge.os.checkup.CheckupProbe {
        fun sh(cmd: String): String? = runCatching {
            ai.rootforge.os.recovery.ProcessCapture.run(listOf("sh", "-c", cmd), 30_000).output
        }.getOrNull()
        val props = localGetprop()
        val pkgs = sh("pm list packages").orEmpty()
        val identity = DeviceIdentityParser.fromAdb(props, pkgs, "this-phone", TargetMode.ADB)
        val health = sh(ai.rootforge.os.health.PhoneHealth.COMMAND)
        val integrity = sh(ai.rootforge.os.integrity.PlayIntegrityCheckup.COMMAND)
            ?.let { ai.rootforge.os.integrity.PlayIntegrityCheckup.dropUntrustedPackageList(it) }
        val problems = mutableListOf<String>()
        if (health == null) problems += "Battery and storage could not be read."
        if (integrity == null) problems += "Play Integrity signs could not be read."
        val target = AttachedTarget("this-phone", 0, 0, TargetMode.ADB, null, true, "this-phone", android.os.Build.MODEL, android.os.Build.MANUFACTURER)
        return ai.rootforge.os.checkup.CheckupProbe(target, ai.rootforge.os.checkup.CheckupMode.THIS_PHONE, identity, health, integrity, problems)
    }

    private fun checkupNow(): String =
        java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    /** Saves a finished report as Markdown (csv = false) or CSV (csv = true) in the library folder. */
    suspend fun saveCheckupReport(report: ai.rootforge.os.checkup.MultiPhoneReport, csv: Boolean): Result<LibraryFile> =
        operationOn(null, "Save check-up report") {
            val text = if (csv) ai.rootforge.os.checkup.MultiPhoneCheckup.toCsv(report, knownSerials())
            else ai.rootforge.os.checkup.MultiPhoneCheckup.toMarkdown(report, knownSerials())
            val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
            val name = ai.rootforge.os.checkup.MultiPhoneCheckup.fileName(stamp, if (csv) "csv" else "md")
            val dest = library.fileFor(name)
            dest.writeText(text)
            library.refresh()
            log.info("Saved the multi-phone check-up to the library as " + name + ".")
            LibraryFile(name, dest)
        }

    // ----- Factory image flash -----------------------------------------------------------------------------

    suspend fun factoryCheckPhone(): Result<ai.rootforge.os.factory.FactoryPhoneCheck> =
        operation("Factory image flash: check phone") { factoryEngine().checkPhone() }

    suspend fun factoryPrepare(zip: LibraryFile, sha256: String, expectedCodename: String?): Result<ai.rootforge.os.factory.FactoryPrepareResult> =
        operation("Factory image flash: verify & prepare ${zip.name}") { factoryEngine().prepare(zip.file, sha256, expectedCodename) }

    fun factoryPlan(
        image: ai.rootforge.os.factory.PreparedFactoryImage,
        phone: ai.rootforge.os.factory.FactoryPhoneCheck?,
        mode: ai.rootforge.os.factory.FactoryDataMode,
    ): ai.rootforge.os.factory.FactoryFlashPlan = factoryEngine().plan(image, phone, mode)

    suspend fun factoryFlash(
        image: ai.rootforge.os.factory.PreparedFactoryImage,
        mode: ai.rootforge.os.factory.FactoryDataMode,
    ): Result<ai.rootforge.os.factory.FactoryFlashOutcome> =
        operation("Factory image flash (${mode.label})") { factoryEngine().flash(image, mode) }

    private fun factoryEngine(): ai.rootforge.os.factory.FactoryFlashEngine =
        ai.rootforge.os.factory.FactoryFlashEngine(library, approvals, log, AndroidFactoryFlashBridge())

    private inner class AndroidFactoryFlashBridge : ai.rootforge.os.factory.FactoryFlashBridge {
        override val hasHostFastbootUpdate: Boolean = false
        override val singleDownloadLimit: Long = 0xFFFFFFFFL

        override suspend fun connectedMode(): TargetMode? = if (activeTarget != null || fastboot != null || adb?.connected == true) currentMode else null

        override suspend fun fastbootGetvarAll(): Map<String, String> = requireFastboot().getvarAll()

        override suspend fun flashPartition(partition: String, image: File) {
            val fb = requireFastboot()
            val max = fb.maxDownloadSize()
            if (max != null && image.length() > max) {
                throw IOException(
                    "${image.name} (${ai.rootforge.os.core.humanSize(image.length())}) is larger than the phone accepts in one piece " +
                        "(${ai.rootforge.os.core.humanSize(max)}). The phone app cannot split it; use the PC app for this factory image.",
                )
            }
            image.inputStream().buffered().use {
                fb.flash(partition, it, image.length(), { d, t -> setProgress("Writing $partition", d, t) }) { line -> log.out(line) }
            }
            clearProgress()
        }

        override suspend fun erasePartition(partition: String) = requireFastboot().erase(partition)

        override suspend fun downloadAndCommand(image: File, command: String) {
            image.inputStream().buffered().use { requireFastboot().downloadAndCommand(command, it, image.length()) { line -> log.out(line) } }
        }

        override suspend fun rebootBootloader() {
            rememberPhoneForRebootWait()
            runCatching { requireFastboot().reboot(RebootTarget.BOOTLOADER) }
        }

        override suspend fun rebootFastbootd() {
            rememberPhoneForRebootWait()
            runCatching { requireFastboot().reboot(RebootTarget.FASTBOOTD) }
        }

        override suspend fun rebootSystem() {
            runCatching { fastboot?.reboot(RebootTarget.SYSTEM) }
        }

        override suspend fun waitForFastboot(timeoutMs: Long): Boolean {
            kotlinx.coroutines.delay(3000)
            return waitForSamePhoneFastboot(timeoutMs)
        }

        override suspend fun hostFastbootUpdate(imageZip: File, wipe: Boolean, onLine: (String) -> Unit) {
            throw IOException("The phone app runs the update steps itself.")
        }
    }

    // ----- Bootloop rescue ---------------------------------------------------------------------------------

    suspend fun rescueCheck(): Result<Pair<ai.rootforge.os.rescue.RescueDetection, List<ai.rootforge.os.rescue.RescueBackup>>> =
        operation("Bootloop rescue: check phone") { rescueEngine().check() }

    suspend fun rescueFixModules(fix: ai.rootforge.os.rescue.ModuleFix): Result<Unit> =
        operation("Bootloop rescue: ${fix.label}") { rescueEngine().fixModules(fix) }

    suspend fun rescueRestore(fileName: String): Result<Unit> =
        operation("Bootloop rescue: put back $fileName") { rescueEngine().restoreStock(fileName) }

    suspend fun rescueSwitchSlot(): Result<String> =
        operation("Bootloop rescue: switch boot copy") { rescueEngine().switchSlot() }

    private fun rescueEngine(): ai.rootforge.os.rescue.BootloopRescueEngine =
        ai.rootforge.os.rescue.BootloopRescueEngine(library, approvals, log, AndroidBootloopRescueBridge())

    private inner class AndroidBootloopRescueBridge : ai.rootforge.os.rescue.BootloopRescueBridge {
        override suspend fun probe(): ai.rootforge.os.rescue.RescueProbeFacts {
            val mode = currentMode
            val connected = activeTarget != null || adb?.connected == true || fastboot != null
            if (mode == null || !connected) return ai.rootforge.os.rescue.RescueProbeFacts(connectedMode = null)
            if (mode == TargetMode.FASTBOOT) {
                val vars = requireFastboot().getvarAll()
                val fbTarget = activeTarget
                val identity = if (fbTarget != null) DeviceIdentityParser.fromFastboot(vars, fbTarget) else DeviceIdentityParser.fromFastboot(vars)
                return ai.rootforge.os.rescue.RescueProbeFacts(
                    connectedMode = TargetMode.FASTBOOT,
                    identity = identity.toTargetIdentity(),
                    fastbootVars = vars,
                )
            }
            if (mode != TargetMode.ADB) return ai.rootforge.os.rescue.RescueProbeFacts(connectedMode = mode)
            val conn = requireAdb()
            val banner = conn.banner
            fun sh(cmd: String): String = runCatching { conn.shell(cmd, timeoutMs = 10_000).output }.getOrDefault("")
            val props = DeviceIdentityParser.parseGetpropDump(sh("getprop"))
            val identity = DeviceIdentityParser.fromAdb(props, "")
            val idOut = sh("id")
            val shellRoot = idOut.contains("uid=0")
            val suOut = if (shellRoot) "" else sh("su -c id")
            val rooted = shellRoot || suOut.contains("uid=0")
            val listCmd = if (shellRoot) "ls -1 /data/adb/modules" else "su -c 'ls -1 /data/adb/modules'"
            val modules = if (rooted) ai.rootforge.os.rescue.RescueModeDetector.parseModuleList(sh(listCmd)) else emptyList()
            val magisk = if (rooted) {
                sh(if (shellRoot) "magisk -V" else "su -c 'magisk -V'").trim().let { it.isNotEmpty() && it.all(Char::isDigit) }
            } else false
            val bootanim = props["init.svc.bootanim"]?.trim()
            return ai.rootforge.os.rescue.RescueProbeFacts(
                connectedMode = TargetMode.ADB,
                adbBanner = banner,
                bootCompleted = props["sys.boot_completed"],
                bootAnimStopped = bootanim?.let { it == "stopped" },
                identity = identity.toTargetIdentity(),
                rootShell = rooted,
                shellIsRoot = shellRoot,
                moduleNames = modules,
                hasMagisk = magisk,
            )
        }

        override suspend fun adbShell(command: String): ai.rootforge.os.rescue.RescueShellResult {
            val r = requireAdb().shell(command, timeoutMs = 120_000)
            return ai.rootforge.os.rescue.RescueShellResult(r.output, r.exitCode == null || r.exitCode == 0)
        }

        override suspend fun adbRebootBootloader() {
            rememberPhoneForRebootWait()
            log.command("adb reboot bootloader")
            requireAdb().reboot("bootloader")
        }

        override suspend fun waitForFastboot(timeoutMs: Long): Boolean =
            waitForSamePhoneFastboot(timeoutMs)

        override suspend fun fastbootGetvarAll(): Map<String, String> = requireFastboot().getvarAll()

        override suspend fun fastbootFlash(partition: String, image: LibraryFile) {
            log.command("fastboot flash $partition ${image.name}")
            image.file.inputStream().buffered().use {
                requireFastboot().flash(partition, it, image.size, { d, t -> setProgress("Writing $partition", d, t) }) { line -> log.out(line) }
            }
            clearProgress()
        }

        override suspend fun fastbootSetActive(slot: String) {
            require(slot == "a" || slot == "b") { "bad slot" }
            requireFastboot().setActiveSlot(slot)
        }

        override suspend fun fastbootReboot() {
            log.command("fastboot reboot")
            requireFastboot().reboot(RebootTarget.SYSTEM)
        }
    }

    private fun oneTapRootEngine(): ai.rootforge.os.root.OneTapRootEngine =
        ai.rootforge.os.root.OneTapRootEngine(library, approvals, log, AndroidOneTapRootBridge())

    private inner class AndroidOneTapRootBridge : ai.rootforge.os.root.OneTapRootBridge {
        override suspend fun currentMode(): TargetMode? = currentMode

        override suspend fun readProbe(): ai.rootforge.os.root.RootDeviceProbe {
            val target = activeTarget
            if (currentMode == TargetMode.FASTBOOT) {
                val vars = requireFastboot().getvarAll()
                val identity = if (target != null) {
                    DeviceIdentityParser.fromFastboot(vars, target)
                } else {
                    DeviceIdentityParser.fromFastboot(vars)
                }
                publishIdentity(identity)
                val hasInitBoot = when {
                    vars.keys.any { it.startsWith("has-slot:init_boot") || it.startsWith("partition-size:init_boot") } -> true
                    vars.keys.any { it.startsWith("partition-size:boot") } -> false
                    else -> null
                }
                return ai.rootforge.os.root.RootDeviceProbe(identity = identity, hasInitBoot = hasInitBoot)
            }
            val conn = requireAdb()
            val props = DeviceIdentityParser.parseGetpropDump(conn.shell("getprop", timeoutMs = 20_000).output)
            val pkgs = conn.shell("pm list packages", timeoutMs = 30_000).output
            val identity = if (target != null) {
                DeviceIdentityParser.fromAdb(props, pkgs, target)
            } else {
                DeviceIdentityParser.fromAdb(props, pkgs)
            }
            publishIdentity(identity)
            val kernelRaw = conn.shell("uname -r", timeoutMs = 10_000).output.trim().ifBlank { null }
            val byName = conn.shell("ls /dev/block/by-name", timeoutMs = 10_000).output
            val hasInitBoot = when {
                byName.lines().any { it.trim().startsWith("init_boot") } -> true
                byName.lines().any { it.trim().startsWith("boot") } -> false
                else -> null
            }
            val batteryOut = conn.shell("dumpsys battery", timeoutMs = 15_000).output
            val battery = ai.rootforge.os.health.PhoneHealth.parseBattery(batteryOut)
            val charging = battery.power?.let { !it.equals("Battery", ignoreCase = true) }
            val suOut = runCatching { conn.shell("su -c id", timeoutMs = 10_000) }.getOrNull()
            val rooted = LocalModules.parseRooted(suOut?.output.orEmpty(), suOut?.exitCode)
            val firstApi = (props["ro.board.first_api_level"] ?: props["ro.product.first_api_level"])?.toIntOrNull()
            return ai.rootforge.os.root.RootDeviceProbe(
                identity = identity,
                kernelRaw = kernelRaw,
                cpuAbi = props["ro.product.cpu.abi"]?.trim()?.ifBlank { null },
                firstApiLevel = firstApi,
                hasInitBoot = hasInitBoot,
                currentRootActive = rooted,
                batteryPercent = battery.levelPercent,
                batteryCharging = charging,
            )
        }

        override suspend fun readStockPartitionViaSu(partition: String, slotSuffix: String, saveAsName: String): LibraryFile {
            require(partition == "boot" || partition == "init_boot") { "Unsupported partition: $partition" }
            require(slotSuffix == "" || slotSuffix == "_a" || slotSuffix == "_b") { "Unsupported slot suffix: $slotSuffix" }
            val conn = requireAdb()
            val remote = "/data/local/tmp/rf-stock-$partition.img"
            val block = "/dev/block/by-name/$partition$slotSuffix"
            runCatching { conn.shell("su -c 'rm -f $remote'", timeoutMs = 10_000) }
            val dd = conn.shell("su -c 'dd if=$block of=$remote bs=4096 && chmod 644 $remote'", timeoutMs = 120_000)
            if (!stockDumpFinished(dd.exitCode)) {
                throw IOException("Could not read $block as root: ${dd.output.ifBlank { "dd failed (exit ${dd.exitCode ?: "none"})" }}")
            }
            val sizeRun = conn.shell("su -c 'blockdev --getsize64 $block'", timeoutMs = 15_000)
            val partitionBytes = if (stockDumpFinished(sizeRun.exitCode)) {
                parsePartitionBytes(sizeRun.output)
            } else {
                null
            }
            return try {
                val pulled = pullToLibrary(remote, saveAsName)
                val mismatch = stockBackupSizeMismatch(pulled.size, partitionBytes)
                if (mismatch != null) {
                    pulled.file.delete()
                    library.refresh()
                    throw IOException(mismatch)
                }
                pulled
            } finally {
                runCatching { conn.shell("rm -f $remote", timeoutMs = 10_000) }
            }
        }

        override suspend fun stageBootImage(image: LibraryFile) {
            val remote = RootPaths.stagedBootPath()
            log.command("adb push ${image.name} $remote")
            image.file.inputStream().use { requireAdb().push(it, image.size, remote) { d, t -> setProgress("Pushing ${image.name}", d, t) } }
            clearProgress()
        }

        override suspend fun launchManager(manager: RootManager) {
            log.command("adb shell monkey -p ${manager.packageName}")
            val r = requireAdb().shell("monkey -p ${manager.packageName} -c android.intent.category.LAUNCHER 1", timeoutMs = 30_000)
            log.out(r.output)
        }

        override suspend fun findAndPullPatched(manager: RootManager): LibraryFile {
            val r = requireAdb().shell("ls -t ${RootPaths.DOWNLOAD_DIR}", timeoutMs = 15_000)
            val remoteName = r.output.lines().map { it.trim() }
                .firstOrNull { it.startsWith(manager.patchedPrefix) && it.endsWith(".img") }
                ?: throw IOException("No ${manager.patchedPrefix}*.img found in ${RootPaths.DOWNLOAD_DIR} yet. Finish patching in ${manager.label} first.")
            require(Regex("[A-Za-z0-9._-]+\\.img").matches(remoteName)) { "unexpected file name" }
            return pullToLibrary("${RootPaths.DOWNLOAD_DIR}/$remoteName", remoteName)
        }

        override suspend fun rebootToBootloader() {
            rememberPhoneForRebootWait()
            log.command("adb reboot bootloader")
            requireAdb().reboot("bootloader")
        }

        override suspend fun waitForFastboot(timeoutMs: Long): Boolean =
            waitForSamePhoneFastboot(timeoutMs)

        override suspend fun fastbootGetvarAll(): Map<String, String> = requireFastboot().getvarAll()

        override suspend fun fastbootFlash(partition: String, image: LibraryFile) {
            log.command("fastboot flash $partition ${image.name}")
            image.file.inputStream().buffered().use {
                requireFastboot().flash(partition, it, image.size, { d, t -> setProgress("Flashing $partition", d, t) }) { line -> log.out(line) }
            }
            clearProgress()
        }

        override suspend fun fastbootBoot(image: LibraryFile) {
            log.command("fastboot boot ${image.name}")
            image.file.inputStream().buffered().use {
                requireFastboot().bootImage(it, image.size, { d, t -> setProgress("Sending ${image.name}", d, t) }) { line -> log.out(line) }
            }
            clearProgress()
        }

        override suspend fun fastbootRebootSystem() {
            log.command("fastboot reboot")
            requireFastboot().reboot(RebootTarget.SYSTEM)
        }

        override suspend fun verifyRootStatus(manager: RootManager): ai.rootforge.os.root.RootVerifyResult {
            val conn = requireAdb()
            val pkgs = runCatching { conn.shell("pm list packages", timeoutMs = 20_000).output }.getOrDefault("")
            val installed = pkgs.contains("package:${manager.packageName}")
            val su = runCatching { conn.shell("su -c id", timeoutMs = 15_000) }.getOrNull()
            val out = su?.output?.trim().orEmpty()
            val rooted = (su?.exitCode == null || su.exitCode == 0) && out.contains("uid=0")
            val summary = when {
                rooted -> "Root is active (uid=0) with ${manager.label}."
                installed -> "${manager.label} is installed, but shell root did not answer uid=0 yet. Open ${manager.label} on the phone to finish setup or allow shell access."
                else -> "Root is not active yet and ${manager.label} was not found in installed packages."
            }
            return ai.rootforge.os.root.RootVerifyResult(rooted, out, installed, summary)
        }
    }

    // ----- modules ------------------------------------------------------------------------------------

    suspend fun buildModule(spec: ModuleSpec): Result<BuiltModule> = operation("Build module ${spec.id}") {
        val built = ModuleBuilder.build(spec)
        library.fileFor(built.fileName).writeBytes(built.zip)
        library.refresh()
        log.info("Built ${built.fileName} (${humanSize(built.zip.size.toLong())}, sha256 ${built.sha256})")
        built.entries.forEach { log.out("  $it") }
        built
    }

    suspend fun installModuleOnTarget(zip: LibraryFile, manager: RootManager): Result<String> = operation("Install ${zip.name} via ${manager.label}") {
        val conn = requireAdb()
        val check = checkModuleZip(zip)
        log.info("Reading installed module files on the target to check for clashes (read-only; the target may ask to allow root for the shell).")
        log.command("adb shell ${ModuleClash.ADB_SHELL_COMMAND}")
        val listing = conn.shell(ModuleClash.ADB_SHELL_COMMAND, timeoutMs = 30_000)
        val clashes = reportClashes(ModuleClash.fromListing(check, listing.output, listing.exitCode), listing.exitCode)
        val approved = approvals.request(
            title = "Install ${zip.name} as root",
            lines = ModuleClash.withClashes(
                listOf(
                    "Module zip: ${zip.name} (${humanSize(zip.size)})",
                    "SHA-256: ${check.sha256}",
                    "Installed through: ${manager.label}",
                ) + check.summaryLines() + listOf(
                    "A module runs scripts as root on the target at install and at every boot. The zip check does not review what they do.",
                    "Only continue for a module you built or trust. A bad module can cause a bootloop.",
                ),
                clashes,
            ),
            phrase = "INSTALL MODULE",
        )
        if (!approved) throw IOException("Install was not confirmed; nothing was pushed to the target.")
        val remote = "/data/local/tmp/rf-module.zip"
        zip.file.inputStream().use { conn.push(it, zip.size, remote) { d, t -> setProgress("Pushing module", d, t) } }
        clearProgress()
        val bin = manager.moduleBinary
        val cmd = "su -c '$bin ${manager.moduleInstallCommand.substringAfter(' ')} $remote'"
        log.warn("The target may show a Superuser prompt for the shell; allow it once. On Magisk 31.1 and later there is no prompt: allow Shell ahead of time in the Magisk app's Superuser tab.")
        log.command("adb shell $cmd")
        val r = conn.shell(cmd, timeoutMs = 180_000) { log.out(it) }
        conn.shell("rm -f $remote")
        if (r.exitCode != 0) throw IOException("Module install exited with ${r.exitCode}. Is ${manager.label} active and root granted to shell?")
        r.output
    }

    /**
     * Runs [ModuleArchiveCheck] on a library zip and refuses the install on any blocker,
     * before an approval dialog is shown or anything is copied or pushed.
     */
    private fun checkModuleZip(zip: LibraryFile): ModuleArchiveReport {
        val check = ModuleArchiveCheck.inspect(zip.file)
        if (!check.ok) {
            check.blockers.forEach { log.warn("Module zip check: $it") }
            throw IOException(check.refusal(zip.name))
        }
        log.info("Module zip check passed for ${zip.name}: ${check.entries} entries, sha256 ${check.sha256}")
        check.warnings.forEach { log.warn("Module zip check: $it") }
        return check
    }

    // ----- this-phone modules (su on the host phone) --------------------------------------------------

    fun refreshLocalRoot() {
        localRootState.value = localRootState.value.copy(detection = RootManager.detect(localPackages()))
    }

    suspend fun listLocalModules(): Result<List<InstalledModule>> = operation("List modules on this phone") {
        val session = requireLocalSu()
        val id = session.su("id", 8_000)
        if (!LocalModules.parseRooted(id.output, id.exitCode)) {
            throw IOException("su is not available on this phone (need Magisk, KernelSU or APatch, and grant RootForge). ${id.output.trim().take(120)}")
        }
        val listing = session.su(LocalModules.MARKERS_SCRIPT, 10_000)
        val markers = LocalModules.markersFromAdbLs(listing.output)
        val detection = RootManager.detect(localPackages(), markers)
        log.info(detection.reason)
        val dump = session.su(LocalModules.LIST_SCRIPT, 30_000)
        log.out(dump.output)
        val modules = LocalModules.parseList(dump.output)
        localRootState.value = LocalRootSnapshot(detection, modules, listed = true)
        log.info(if (modules.isEmpty()) "No modules in ${LocalModules.MODULES_DIR}." else "Listed ${modules.size} module(s) in ${LocalModules.MODULES_DIR}.")
        modules
    }

    suspend fun installModuleLocally(zip: LibraryFile, manager: RootManager, dryRun: Boolean): Result<String> =
        operation(if (dryRun) "Dry-run ${zip.name} on this phone" else "Install ${zip.name} on this phone via ${manager.label}") {
            if (!zip.file.isFile) throw IOException("${zip.name} is not in the library.")
            val check = checkModuleZip(zip)
            val plan = LocalModules.plan(zip.file.absolutePath, zip.name, zip.size, check.sha256, manager, check)
            plan.dryRunLines.forEach { log.info(it) }
            if (dryRun) {
                log.command(plan.displayCommand)
                log.info("Dry run finished. Nothing was installed and this phone was not rebooted.")
                return@operation plan.displayCommand
            }
            val session = requireLocalSu()
            val clashes = localModuleClashes(session, check)
            val approved = approvals.request(
                title = "Install ${zip.name} as root on this phone",
                lines = ModuleClash.withClashes(plan.approvalLines, clashes),
                phrase = "INSTALL MODULE",
            )
            if (!approved) throw IOException("Install was not confirmed; nothing was installed on this phone.")
            log.warn("This phone may show a Superuser prompt; allow it once. On Magisk 31.1 and later there is no prompt: allow RootForge ahead of time in the Magisk app's Superuser tab.")
            log.command(plan.displayCommand)
            val r = ProcessRootSession().su(plan.script, 180_000)
            log.out(r.output)
            if (!r.ok) {
                throw IOException(
                    "Module install exited with ${r.exitCode}. Is ${manager.label} active and root granted to RootForge?",
                )
            }
            log.info("Install finished. RootForge did not reboot; use Reboot this phone if the manager asks for it.")
            r.output
        }

    /**
     * Lists the files under each installed module's system/ (read-only, through su) and returns the
     * modules that replace any of the same paths as [check]'s zip. Null when the list could not be read.
     */
    private fun localModuleClashes(session: ProcessRootSession, check: ModuleArchiveReport): List<ModuleClashHit>? {
        val r = session.su(ModuleClash.FILES_SCRIPT, 30_000)
        return reportClashes(ModuleClash.fromListing(check, r.output, r.exitCode), r.exitCode)
    }

    private fun reportClashes(hits: List<ModuleClashHit>?, exitCode: Int?): List<ModuleClashHit>? {
        when {
            hits == null -> log.warn("${ModuleClash.NOT_CHECKED} (exit ${exitCode ?: "unknown"})")
            hits.isEmpty() -> log.info(ModuleClash.NONE)
            else -> hits.forEach { log.warn(it.line()) }
        }
        return hits
    }

    suspend fun rebootThisPhone(): Result<Unit> = operation("Reboot this phone") {
        val session = requireLocalSu()
        val approved = approvals.request(
            title = "Reboot this phone",
            lines = listOf(
                "This reboots the phone you are holding, not a USB target.",
                "Newly installed modules load after this reboot.",
                "RootForge does not reboot on its own after a module install.",
            ),
            phrase = null,
            destructive = true,
        )
        if (!approved) throw IOException("Reboot was not confirmed.")
        log.command(LocalModules.suShell(LocalModules.rebootInner()))
        session.su(LocalModules.rebootInner(), 10_000)
        log.info("Reboot requested.")
    }

    private fun requireLocalSu(): ProcessRootSession {
        if (!canRunLocalSu) throw IOException("Installing with su on this host is only in the Android APK.")
        return ProcessRootSession()
    }

    // ----- custom recovery (rooted su/dd) -------------------------------------------------------------

    private fun recoveryInstaller() = RecoveryInstaller(log, library, approvals)

    fun probeThisPhone(): RecoveryProbe {
        val installer = recoveryInstaller()
        val props = localGetprop()
        val id = runCatching { ai.rootforge.os.recovery.ProcessCapture.run(RecoveryCommands.suArgv(RecoveryCommands.rootId()), 8_000) }
        val listing = runCatching {
            ai.rootforge.os.recovery.ProcessCapture.run(RecoveryCommands.suArgv(RecoveryCommands.listPartitions()), 12_000)
        }.recoverCatching {
            ai.rootforge.os.recovery.ProcessCapture.run(listOf("sh", "-c", RecoveryCommands.listPartitions()), 12_000)
        }.getOrNull()?.output.orEmpty()
        return installer.probe(
            RecoverySource.THIS_PHONE,
            props,
            listing,
            id.getOrNull()?.output ?: (id.exceptionOrNull()?.message ?: "su not found"),
            id.getOrNull()?.exit,
        )
    }

    suspend fun probeAdbRecovery(): Result<RecoveryProbe> = operation("Probe recovery (USB target)") {
        val conn = requireAdb()
        val installer = recoveryInstaller()
        val props = conn.getprop()
        val id = conn.shell(RecoveryCommands.suShell(RecoveryCommands.rootId()), 15_000)
        val rooted = installer.parseRoot(id.output, id.exitCode)
        val listing = if (rooted) {
            conn.shell(RecoveryCommands.suShell(RecoveryCommands.listPartitions()), 15_000).output
        } else {
            conn.shell(RecoveryCommands.listPartitions(), 15_000).output
        }
        installer.probe(RecoverySource.ADB_TARGET, props, listing, id.output, id.exitCode).also {
            log.info("USB target ${it.identity.device ?: "unknown"}: rooted=${it.rooted}, ${it.layout.kind}, write=${it.layout.writePath ?: "none"}")
        }
    }

    suspend fun installCustomRecovery(
        probe: RecoveryProbe,
        image: LibraryFile,
        dryRun: Boolean,
        publishedMd5: String? = null,
        publishedSha256: String? = null,
    ): Result<RecoveryInstallResult> = operation(if (dryRun) "Recovery dry-run" else "Write recovery") {
        val session = sessionFor(probe.source)
        recoveryInstaller().install(session, probe, image, dryRun, publishedMd5, publishedSha256)
    }

    suspend fun rebootCustomRecovery(probe: RecoveryProbe): Result<Unit> = operation("Reboot to recovery") {
        recoveryInstaller().rebootToRecovery(sessionFor(probe.source))
    }

    private fun sessionFor(source: RecoverySource): RootSession = when (source) {
        RecoverySource.THIS_PHONE -> ProcessRootSession()
        RecoverySource.ADB_TARGET -> AdbRootSession(requireAdb())
    }

    private fun localGetprop(): Map<String, String> {
        // The live re-check is `su -c getprop`. An app's own getprop cannot read
        // ro.serialno on Android 8+, so Detect must use the same su dump.
        val suDump = runCatching {
            ai.rootforge.os.recovery.ProcessCapture.run(
                RecoveryCommands.suArgv(RecoveryCommands.getpropDump()),
                15_000,
            ).output
        }.getOrNull()
        val appDump = runCatching {
            ai.rootforge.os.recovery.ProcessCapture.run(listOf("getprop"), 8_000).output
        }.getOrNull()
        val parsed = ai.rootforge.os.recovery.RecoveryIdentity.thisPhoneProps(suDump, appDump)
        if (parsed.isNotEmpty()) return parsed
        return mapOf(
            "ro.product.device" to android.os.Build.DEVICE,
            "ro.build.product" to android.os.Build.DEVICE,
            "ro.product.name" to android.os.Build.PRODUCT,
            "ro.product.model" to android.os.Build.MODEL,
        )
    }

    // ----- plumbing -----------------------------------------------------------------------------------

    data class ShellOutcome(val output: String, val exitCode: Int?)

    private fun pullToLibrary(remotePath: String, saveAs: String): LibraryFile {
        require(remotePath.startsWith("/")) { "Remote path must be absolute" }
        val dest = library.fileFor(saveAs)
        log.command("adb pull $remotePath")
        dest.outputStream().use { out -> requireAdb().pull(remotePath, out) { setProgress("Pulling", it, 0) } }
        clearProgress()
        library.refresh()
        log.info("Saved ${humanSize(dest.length())} to library as ${dest.name}.")
        return LibraryFile(dest.name, dest)
    }

    private fun requireAdb(): AdbConnection = adb?.takeIf { it.connected } ?: throw IOException("The target is not connected over ADB (current mode: ${currentMode?.label ?: "none"}).")
    private fun requireFastboot(): FastbootClient = fastboot ?: throw IOException("The target is not in fastboot mode (current mode: ${currentMode?.label ?: "none"}). Use Reboot > Bootloader first.")

    /** Keep the serial of the phone that is about to reboot, before USB drops. */
    private fun rememberPhoneForRebootWait() {
        val key = activeTarget?.rosterKey()
        rebootWaitSerial = FastbootReconnect.serialOrNull(activeTarget?.serial)
            ?: key?.let { FastbootReconnect.serialOrNull(identityState.value[it]?.serial) }
            ?: FastbootReconnect.serialOrNull(rebootWaitSerial)
    }

    /**
     * After a reboot the USB device re-enumerates and [onTargetsChanged] closes
     * the old handle. Auto-connect cannot reopen it: this action still holds
     * [SerialOpLock], and [connect] refuses a new connection while that lock is
     * held. Open the same phone here, matching serial, without going through
     * [connect].
     */
    private suspend fun waitForSamePhoneFastboot(timeoutMs: Long): Boolean {
        val want = rebootWaitSerial
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            usb.refresh()
            if (currentMode == TargetMode.FASTBOOT && fastboot != null) {
                val live = runCatching { fastboot!!.getvar("serialno") }.getOrNull()
                if (live != null && FastbootReconnect.accepts(want, activeTarget?.serial, live)) return true
                disconnect()
            }
            val match = FastbootReconnect.candidates(usb.targets.value, want).singleOrNull()
            if (match != null && reopenFastbootAfterReboot(match, want)) return true
            kotlinx.coroutines.delay(1000)
        }
        return false
    }

    /** Opens [target] in fastboot while a flash or rescue is already holding the serial lock. */
    private fun reopenFastbootAfterReboot(target: AttachedTarget, wantSerial: String?): Boolean {
        val transport = try {
            openTransport(target)
        } catch (_: Exception) {
            return false
        }
        return try {
            synchronized(transportGate) {
                disconnectUnlocked()
                activeTarget = target
                transportEpochValue++
            }
            val fb = FastbootClient(transport)
            synchronized(transportGate) { fastboot = fb }
            linkState.value = LinkState.Connected(TargetMode.FASTBOOT, target.publicLabel())
            val vars = fb.getvarAll { logMasked(it) }
            val live = vars["serialno"]
            if (!FastbootReconnect.accepts(wantSerial, target.serial, live)) {
                log.warn("The phone that came back is not the one that was being written. Waiting for the original phone.")
                disconnect()
                return false
            }
            val identity = DeviceIdentityParser.fromFastboot(vars, target)
            publishIdentity(identity)
            infoState.value = identity.toTargetInfo()
            rebootWaitSerial = FastbootReconnect.serialOrNull(target.serial)
                ?: FastbootReconnect.serialOrNull(live)
                ?: rebootWaitSerial
            true
        } catch (_: Exception) {
            disconnect()
            false
        }
    }

    private fun captureAdb(boundEpoch: Long?): AdbConnection = synchronized(transportGate) {
        if (boundEpoch != null && boundEpoch != transportEpochValue) {
            throw IOException("The connected device changed while you were confirming; nothing was run.")
        }
        requireAdb()
    }

    private fun captureFastboot(boundEpoch: Long?): FastbootClient = synchronized(transportGate) {
        if (boundEpoch != null && boundEpoch != transportEpochValue) {
            throw IOException("The connected device changed while you were confirming; nothing was run.")
        }
        requireFastboot()
    }

    private fun setProgress(label: String, done: Long, total: Long) {
        progressState.value = Progress(label, done, total)
    }

    private fun clearProgress() {
        progressState.value = null
    }

    private suspend fun <T> operation(label: String, boundEpoch: Long? = null, block: suspend () -> T): Result<T> {
        val serial = try {
            synchronized(transportGate) {
                if (boundEpoch != null && boundEpoch != transportEpochValue) {
                    throw IOException("The connected device changed while you were confirming; nothing was run.")
                }
                activeTarget?.rosterKey()
            }
        } catch (e: IOException) {
            log.error(e.message ?: "device changed")
            return Result.failure(e)
        }
        return operationOn(serial, label, block)
    }

    private fun refreshBusy() {
        if (logcatState.value) {
            busyState.value = "Logcat"
            return
        }
        val activeKey = SerialOpLock.key(activeTarget?.rosterKey())
        busyState.value = serialLock.busyLabel(activeKey) ?: serialLock.busyMap.value.values.firstOrNull()
    }

    private suspend fun <T> operationOn(serial: String?, label: String, block: suspend () -> T): Result<T> {
        val logcatSerial = activeTarget?.rosterKey()
        if (logcatState.value && label != "Logcat" && (serial == null || serial == logcatSerial)) {
            val msg = "Stop logcat before running another action."
            log.error(msg)
            return Result.failure(IOException(msg))
        }
        return try {
            serialLock.withLock(serial, label) {
                busyState.value = label
                try {
                    Result.success(withContext(Dispatchers.IO) { block() })
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.error("$label failed: ${e.message ?: e.javaClass.simpleName}")
                    Result.failure(e)
                } finally {
                    clearProgress()
                }
            }
        } finally {
            refreshBusy()
        }
    }
}
