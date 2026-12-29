package ai.rootforge.os.desktop

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.DigestCheck
import ai.rootforge.os.core.FileDigest
import ai.rootforge.os.core.FileInspection
import ai.rootforge.os.core.FileInspector
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.LinkState
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.core.Progress
import ai.rootforge.os.core.TargetInfo
import ai.rootforge.os.core.humanSize
import ai.rootforge.os.core.readPrefix
import ai.rootforge.os.device.DeviceIdentityParser
import ai.rootforge.os.device.DeviceRoster
import ai.rootforge.os.device.SerialMask
import ai.rootforge.os.device.SerialOpLock
import ai.rootforge.os.device.publicLabel
import ai.rootforge.os.device.rosterKey
import ai.rootforge.os.fastboot.FlashPlanner
import ai.rootforge.os.fastboot.FlashSafety
import ai.rootforge.os.fastboot.RebootTarget
import ai.rootforge.os.fastboot.TargetIdentity
import ai.rootforge.os.usb.UsbScanFilter
import ai.rootforge.os.host.HostDevices
import ai.rootforge.os.module.BuiltModule
import ai.rootforge.os.recovery.RecoveryCommands
import ai.rootforge.os.recovery.RecoveryInstallResult
import ai.rootforge.os.recovery.RecoveryInstaller
import ai.rootforge.os.recovery.RecoveryProbe
import ai.rootforge.os.recovery.RecoverySource
import ai.rootforge.os.recovery.RootSession
import ai.rootforge.os.recovery.RootShellResult
import ai.rootforge.os.module.ModuleArchiveCheck
import ai.rootforge.os.module.ModuleClash
import ai.rootforge.os.module.ModuleBuilder
import ai.rootforge.os.module.ModuleSpec
import ai.rootforge.os.root.BootImageInfo
import ai.rootforge.os.root.BootImageParser
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.root.RootPaths
import ai.rootforge.os.root.parsePartitionBytes
import ai.rootforge.os.root.stockBackupSizeMismatch
import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Desktop controller: same plan / typed-confirmation contract as the Android
 * [ai.rootforge.os.core.TargetController], but the transport is the host
 * `adb` / `fastboot` / `edl` binaries rather than USB Host bulk endpoints.
 *
 * A Raspberry Pi running Raspberry Pi OS is this same Linux host path
 * ([ai.rootforge.os.device.BoardHelpers.RASPBERRY_PI], [HostToolset]).
 * There is no second USB stack and no FRP / screen-lock helper.
 */
class HostController(
    private val tools: HostToolset,
    private val runner: ProcessRunner,
    val log: OutputLog,
    val library: Library,
    val approvals: ApprovalCenter,
    private val scope: CoroutineScope,
) {
    private val targetState = MutableStateFlow<List<AttachedTarget>>(emptyList())
    val targets: StateFlow<List<AttachedTarget>> = targetState.asStateFlow()
    private val scanFactsState = MutableStateFlow(ai.rootforge.os.troubleshoot.DesktopScanFacts())
    /** What the last scan saw, for the "Why isn't my phone showing up?" helper. */
    val scanFacts: StateFlow<ai.rootforge.os.troubleshoot.DesktopScanFacts> = scanFactsState.asStateFlow()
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
    private val identityState = MutableStateFlow<Map<String, ai.rootforge.os.device.DeviceIdentity>>(emptyMap())
    val identities: StateFlow<Map<String, ai.rootforge.os.device.DeviceIdentity>> = identityState.asStateFlow()
    private val wirelessFoundState = MutableStateFlow<List<ai.rootforge.os.adbwifi.WirelessService>>(emptyList())
    val wirelessFound: StateFlow<List<ai.rootforge.os.adbwifi.WirelessService>> = wirelessFoundState.asStateFlow()
    private val wirelessScanningState = MutableStateFlow(false)
    val wirelessScanning: StateFlow<Boolean> = wirelessScanningState.asStateFlow()
    private val serialLock = SerialOpLock()
    val serialBusy: StateFlow<Map<String, String>> = serialLock.busyMap
    private val transportGate = Any()
    @Volatile private var transportEpochValue = 0L

    /** Bumps when the connected phone changes. Fleet confirm dialogs compare this before and after Allow. */
    fun transportEpoch(): Long = transportEpochValue

    @Volatile private var active: AttachedTarget? = null
    private var logcatJob: Job? = null
    @Volatile private var logcatStop = false

    val currentMode: TargetMode? get() = (linkState.value as? LinkState.Connected)?.mode

    fun scan() {
        val adbOut = tools.adb?.let { runner.run(it, listOf("devices", "-l"), 15_000) }?.output.orEmpty()
        val fbOut = tools.fastboot?.let { runner.run(it, listOf("devices"), 15_000) }?.output.orEmpty()
        val lsusb = if (HostToolset.isWindows()) "" else runCatching {
            runner.run(File("/usr/bin/lsusb").takeIf { it.isFile } ?: File("/bin/lsusb"), emptyList(), 5_000).output
        }.getOrDefault("")
        scanFactsState.value = ai.rootforge.os.troubleshoot.DesktopScanFacts(
            adbStates = ai.rootforge.os.troubleshoot.DesktopScanFacts.adbStatesOf(adbOut),
            adbFound = tools.adb != null,
            fastbootFound = tools.fastboot != null,
            usbSeen = ai.rootforge.os.troubleshoot.DesktopScanFacts.phoneLinesOf(lsusb),
        )
        targetState.value = HostDevices.merge(
            HostDevices.parseAdb(adbOut),
            HostDevices.parseFastboot(fbOut),
            HostDevices.parseLsusbEdl(lsusb),
        )
        val current = targetState.value
        val act = active
        if (act != null && current.none { it.serial == act.serial && it.mode == act.mode }) {
            log.warn("The target disconnected (or changed mode).")
            disconnect()
        }
        identityState.value = DeviceRoster.prune(identityState.value, current)
    }

    fun scanUsb() {
        scan()
        val result = UsbScanFilter.partition(targetState.value)
        log.command("usb scan")
        val serials = knownSerials()
        UsbScanFilter.describe(result).forEach { line ->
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

    internal fun currentIdentity(fastbootVars: Map<String, String>? = null): TargetIdentity =
        TargetIdentity.merge(
            fastbootVars?.let { TargetIdentity.fromFastboot(it) },
            infoState.value?.let { TargetIdentity.fromTargetInfo(it) },
        )

    fun requestPermission(target: AttachedTarget) {
        if (!target.hasPermission) {
            log.warn("adb reports ${target.publicLabel()} as unauthorized. Unlock the target and allow this computer.")
        }
    }

    fun disconnect() {
        synchronized(transportGate) { disconnectUnlocked() }
    }

    private fun disconnectUnlocked() {
        val live = active != null
        logcatStop = true
        active = null
        infoState.value = null
        linkState.value = LinkState.Disconnected
        if (live) transportEpochValue++
    }

    suspend fun connect(target: AttachedTarget): Result<Unit> {
        if (!target.hasPermission) {
            requestPermission(target)
            return Result.failure(IOException("Target ${target.publicLabel()} is unauthorized or offline."))
        }
        val key = target.rosterKey()
        val blocked = serialLock.connectRefusal(key)
        if (blocked != null) {
            val msg = "Finish the current action ($blocked) before connecting another device."
            log.error(msg)
            return Result.failure(IOException(msg))
        }
        return operationOn(key, "Connecting to ${target.publicLabel()}") {
            synchronized(transportGate) {
                val other = serialLock.otherBusyAction(key)
                if (other != null) {
                    throw IOException("Finish the current action ($other) before connecting another device.")
                }
                disconnectUnlocked()
                active = target
                transportEpochValue++
            }
            linkState.value = LinkState.Connecting("Talking to ${target.publicLabel()}")
            try {
                when (target.mode) {
                    TargetMode.ADB -> {
                        requireAdb()
                        loadAdbInfo(target)
                        linkState.value = LinkState.Connected(TargetMode.ADB, target.publicLabel())
                    }
                    TargetMode.FASTBOOT -> {
                        val vars = getvarAll(target.serial ?: target.deviceName)
                        val identity = DeviceIdentityParser.fromFastboot(vars, target)
                        publishIdentity(identity)
                        infoState.value = identity.toTargetInfo()
                        linkState.value = LinkState.Connected(TargetMode.FASTBOOT, target.publicLabel())
                    }
                    TargetMode.EDL -> {
                        val identity = DeviceIdentityParser.fromEdl(target, previous = identityState.value[target.rosterKey()])
                        publishIdentity(identity)
                        infoState.value = identity.toTargetInfo()
                        linkState.value = LinkState.Connected(TargetMode.EDL, target.publicLabel())
                        log.info("EDL on desktop is identify-only here. The host `edl` binary is not invoked from Devices. MSM / EDL guide is explain-and-link only.")
                    }
                    TargetMode.UNKNOWN -> throw IOException("${target.publicLabel()} is not an ADB, fastboot or EDL device.")
                }
            } catch (e: Exception) {
                disconnect()
                linkState.value = LinkState.Failed(e.message ?: e.javaClass.simpleName)
                throw e
            }
        }
    }

    suspend fun refreshInfo(): Result<Unit> = operation("Refreshing device info") {
        val target = active ?: return@operation
        when (currentMode) {
            TargetMode.ADB -> loadAdbInfo(target)
            TargetMode.FASTBOOT -> {
                val identity = DeviceIdentityParser.fromFastboot(getvarAll(), target)
                publishIdentity(identity)
                infoState.value = identity.toTargetInfo()
            }
            else -> Unit
        }
    }

    suspend fun adbShell(command: String, boundEpoch: Long? = null): Result<Pair<String, Int?>> = operation("adb shell", boundEpoch) {
        log.command("adb shell $command")
        val r = adb(listOf("shell", command), 120_000)
        log.out(r.output.take(64 * 1024))
        if (!r.ok) log.warn("exit status ${r.exit}")
        r.output to r.exit
    }

    suspend fun adbReboot(target: String, boundEpoch: Long? = null): Result<Unit> = operation("Reboot ${target.ifBlank { "system" }}", boundEpoch) {
        val args = if (target.isBlank()) listOf("reboot") else listOf("reboot", target)
        log.command("adb ${args.joinToString(" ")}")
        adb(args, 30_000)
        log.info("Reboot requested; the target will reappear in a moment.")
    }

    suspend fun adbInstall(apk: LibraryFile): Result<String> = operation("Install ${apk.name}") {
        val splitNames = ai.rootforge.os.apk.SplitInstall.splitsFor(apk.name, library.files.value.map { it.name })
        val r = if (splitNames.isEmpty()) {
            log.command("adb install -r ${apk.name}")
            adb(listOf("install", "-r", apk.file.absolutePath), 300_000)
        } else {
            log.info("${apk.name} has ${splitNames.size} split file${if (splitNames.size == 1) "" else "s"} in the library; installing all ${splitNames.size + 1} together.")
            log.command("adb install-multiple -r ${apk.name} ${splitNames.joinToString(" ")}")
            adb(listOf("install-multiple", "-r", apk.file.absolutePath) + splitNames.map { library.fileFor(it).absolutePath }, 300_000)
        }
        log.out(r.output)
        if (!r.output.contains("Success") && !r.ok) throw IOException("adb install failed")
        r.output.trim()
    }

    suspend fun adbPush(file: LibraryFile, remotePath: String): Result<Unit> = operation("Push ${file.name}") {
        require(remotePath.startsWith("/")) { "Remote path must be absolute" }
        log.command("adb push ${file.name} $remotePath")
        val r = adb(listOf("push", file.file.absolutePath, remotePath), 300_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "adb push failed" })
    }

    suspend fun adbPull(remotePath: String, saveAs: String): Result<LibraryFile> = operation("Pull $remotePath") {
        pullToLibrary(remotePath, saveAs)
    }

    /** Copies an installed app's APK files (base and splits) into the library. Read-only on the target. */
    suspend fun adbBackupApk(packageName: String): Result<List<LibraryFile>> = operation("Back up $packageName") {
        if (!ai.rootforge.os.apk.ApkBackup.isValidPackage(packageName)) throw IOException("Type a package name such as com.example.app.")
        log.command("adb shell ${ai.rootforge.os.apk.ApkBackup.pmPathCommand(packageName)}")
        val r = adb(listOf("shell", "pm", "path", packageName), 30_000)
        val paths = ai.rootforge.os.apk.ApkBackup.parsePmPath(r.output)
        if (paths.isEmpty()) throw IOException("$packageName is not installed on the target (or pm path gave no APK).")
        val saved = ai.rootforge.os.apk.ApkBackup.parts(packageName, paths).map { pullToLibrary(it.remotePath, it.saveAs) }
        if (saved.size > 1) log.info("$packageName is a split app: keep all ${saved.size} files together to install it again.")
        saved
    }

    /** Lists one directory on the target (`ls -la`), read-only. */
    suspend fun adbListDir(path: String): Result<List<ai.rootforge.os.files.RemoteEntry>> = operation("List $path") {
        val cmd = ai.rootforge.os.files.RemoteFiles.listCommand(path)
        log.command("adb shell $cmd")
        val r = adb(listOf("shell", cmd), 30_000)
        val entries = ai.rootforge.os.files.RemoteFiles.parse(r.output)
        if (entries.isEmpty() && !r.ok) throw IOException(r.output.trim().ifBlank { "ls failed" }.take(300))
        entries
    }

    // ----- port forwarding (adb forward / reverse) --------------------------------------------------

    suspend fun portForwardAdd(reverse: Boolean, local: String, remote: String): Result<Unit> =
        operation(if (reverse) "adb reverse" else "adb forward") {
            val args = ai.rootforge.os.forward.PortForward.addArgs(reverse, local, remote)
            log.command("adb ${args.joinToString(" ")}")
            val r = adb(args, 15_000)
            if (!r.ok) throw IOException(r.output.trim().ifBlank { "adb ${args[0]} failed" })
            log.info(
                if (reverse) "The phone's $local now reaches this computer's $remote."
                else "This computer's $local now reaches the phone's $remote.",
            )
        }

    suspend fun portForwardList(): Result<List<ai.rootforge.os.forward.ForwardRule>> = operation("List port forwards") {
        val serial = activeSerial()
        val fwd = adb(ai.rootforge.os.forward.PortForward.listArgs(false), 15_000)
        val rev = adb(ai.rootforge.os.forward.PortForward.listArgs(true), 15_000)
        ai.rootforge.os.forward.PortForward.parseList(fwd.output, false, serial) +
            ai.rootforge.os.forward.PortForward.parseList(rev.output, true, serial)
    }

    suspend fun portForwardRemove(rule: ai.rootforge.os.forward.ForwardRule): Result<Unit> = operation("Remove port forward") {
        val args = ai.rootforge.os.forward.PortForward.removeArgs(rule)
        log.command("adb ${args.joinToString(" ")}")
        val r = adb(args, 15_000)
        if (!r.ok) throw IOException(r.output.trim().ifBlank { "adb ${args[0]} --remove failed" })
    }

    suspend fun adbDeviceCheck(): Result<Unit> = operation("Device check") {
        loadAdbInfo(active ?: throw IOException("Not connected."))
        log.command("adb device check")
        infoState.value?.rows?.forEach { (k, v) -> log.out("$k: $v") }
    }

    suspend fun debloatScan(): Result<ai.rootforge.os.debloat.DebloatScan> = operation("Debloat scan") {
        ai.rootforge.os.debloat.DebloatRunner(log, approvals).scan { adb(listOf("shell", it), 60_000).output }
    }

    /** `adb` stays pinned to the serial captured when this operation started, across the confirm dialog. */
    suspend fun debloatApply(plan: ai.rootforge.os.debloat.DebloatPlan.Ready, dryRun: Boolean): Result<ai.rootforge.os.debloat.DebloatResult> =
        operation("${plan.action.verb} apps") {
            ai.rootforge.os.debloat.DebloatRunner(log, approvals).apply(plan, dryRun) { cmd ->
                val r = adb(listOf("shell", cmd), 60_000)
                r.output to r.exit
            }
        }

    suspend fun adbListPackages(thirdPartyOnly: Boolean = false): Result<String> = operation("List packages") {
        val args = if (thirdPartyOnly) listOf("shell", "pm", "list", "packages", "-3") else listOf("shell", "pm", "list", "packages")
        log.command("adb ${args.drop(1).joinToString(" ")}")
        val r = adb(args, 60_000)
        log.out(r.output)
        r.output
    }

    /** What `dumpsys package` says about one app on the phone, read-only. Null when it is not installed. */
    suspend fun adbAppDetails(packageName: String): Result<ai.rootforge.os.apps.AppDetails?> = operation("App details") {
        ai.rootforge.os.apps.AppManagerRunner(log, approvals).details(packageName) { cmd ->
            val r = adb(listOf("shell", cmd), 30_000)
            r.output to r.exit
        }
    }

    /** `adb` stays pinned to the serial captured when this operation started, across the confirm dialog. */
    suspend fun adbAppAction(action: ai.rootforge.os.apps.AppAction): Result<Boolean> = operation("${action.verb} app") {
        ai.rootforge.os.apps.AppManagerRunner(log, approvals).act(action) { cmd ->
            val r = adb(listOf("shell", cmd), 30_000)
            r.output to r.exit
        }
    }

    /** Presses one key on the phone (`input keyevent`). */
    suspend fun adbKey(key: ai.rootforge.os.remote.RemoteKey): Result<Unit> = operation("Press ${key.label}") {
        log.command("adb shell ${key.command}")
        val r = adb(listOf("shell", key.command), 15_000)
        if (!r.ok) throw IOException(r.output.trim().ifBlank { "input keyevent failed" }.take(300))
    }

    /** Types text on the phone (`input text`). The text is not logged: it may be a password. */
    suspend fun adbTypeText(text: String): Result<Unit> = operation("Type text") {
        val cmd = ai.rootforge.os.remote.RemoteText.command(text)
            ?: throw IOException(ai.rootforge.os.remote.RemoteText.problem(text) ?: "This text cannot be typed.")
        log.command("adb shell input text (${text.length} characters, not logged)")
        val r = adb(listOf("shell", cmd), 30_000)
        if (!r.ok) throw IOException(r.output.trim().ifBlank { "input text failed" }.take(300))
        log.info("Typed ${text.length} characters on the phone.")
    }

        /** The phone's system properties (`getprop`), read-only. Serial and IMEI values come back masked. */
    suspend fun adbProperties(): Result<List<ai.rootforge.os.props.PhoneProperty>> = operation("Phone properties") {
        log.command("adb shell getprop")
        val props = ai.rootforge.os.props.PhoneProperties.parse(adb(listOf("shell", ai.rootforge.os.props.PhoneProperties.COMMAND), 30_000).output)
        log.info("${props.size} properties read (serial and IMEI values masked).")
        props
    }

    /** The phone's running processes (`ps`), read-only. */
    suspend fun adbProcesses(): Result<List<ai.rootforge.os.processes.RunningProcess>> = operation("Running processes") {
        log.command("adb shell ${ai.rootforge.os.processes.ProcessList.COMMAND}")
        val list = ai.rootforge.os.processes.ProcessList.parse(adb(listOf("shell", ai.rootforge.os.processes.ProcessList.COMMAND), 30_000).output)
        if (list.isEmpty()) log.warn("The phone's ps gave no process list RootForge could read.")
        else log.info("${list.size} processes running.")
        list
    }

    /** Which apps take the most room, from `dumpsys diskstats` (sizes can be up to a day old). Read-only. */
    suspend fun adbStorage(): Result<ai.rootforge.os.storage.StorageReport> = operation("Storage by app") {
        log.command("adb shell ${ai.rootforge.os.storage.StorageByApp.COMMAND}")
        val report = ai.rootforge.os.storage.StorageByApp.parse(adb(listOf("shell", ai.rootforge.os.storage.StorageByApp.COMMAND), 60_000).output)
        report.rows().forEach { (k, v) -> log.out("$k: $v") }
        report.biggest().forEach { log.out("${it.packageName}: ${it.label}") }
        if (report.apps.isEmpty()) log.info("The phone has no per-app sizes yet. Android measures them about once a day.")
        report
    }

    /** Crashes still held in the phone's crash log buffer, grouped by app, newest first. Read-only. */
    suspend fun adbCrashes(): Result<List<ai.rootforge.os.crash.CrashGroup>> = operation("Crash reports") {
        log.command("adb shell ${ai.rootforge.os.crash.CrashReports.COMMAND}")
        val groups = ai.rootforge.os.crash.CrashReports.group(
            ai.rootforge.os.crash.CrashReports.parse(adb(listOf("shell", ai.rootforge.os.crash.CrashReports.COMMAND), 30_000).output),
        )
        if (groups.isEmpty()) log.info("No crashes in the phone's crash log since it last restarted.")
        groups.forEach { log.out(ai.rootforge.os.crash.CrashReports.describe(it)) }
        groups
    }

    /** Which apps the user installed hold camera, microphone, location and other guarded permissions. Read-only. */
    suspend fun adbPermissionAudit(): Result<ai.rootforge.os.privacy.PermissionReport> = operation("Permission audit") {
        log.command("adb shell pm list packages -3; dumpsys package <each> | grep granted=true")
        log.info("Reading every app you installed. This can take a minute on a phone with many apps.")
        val report = ai.rootforge.os.privacy.PermissionAudit.parse(adb(listOf("shell", ai.rootforge.os.privacy.PermissionAudit.COMMAND), 240_000).output)
        log.info("${report.apps.size} apps you installed were checked.")
        report.byGroup().forEach { (g, apps) -> log.out("${g.label} (${apps.size}): ${apps.joinToString(", ")}") }
        report.backgroundLocation().takeIf { it.isNotEmpty() }?.let { log.warn("Location all the time: ${it.joinToString(", ")}") }
        report
    }

    /** Writes every package on the phone (user or maker, enabled, version, installer) to a CSV in the library. Read-only on the phone. */
    suspend fun adbExportApps(): Result<LibraryFile> = operation("Export app list") {
        log.command("adb shell pm list packages -f -i -U --show-versioncode; pm list packages -3; pm list packages -d")
        val apps = ai.rootforge.os.apps.AppInventory.parse(adb(listOf("shell", ai.rootforge.os.apps.AppInventory.COMMAND), 60_000).output)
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
        val s = ai.rootforge.os.display.DisplayTweaks.parse(adb(listOf("shell", ai.rootforge.os.display.DisplayTweaks.COMMAND), 30_000).output)
        s.rows().forEach { (k, v) -> log.out("$k: $v") }
        s
    }

    /** Applies one display tweak, then reads the settings back. Each tweak can be reset from the same card. */
    suspend fun adbDisplayAction(action: ai.rootforge.os.display.DisplayAction): Result<ai.rootforge.os.display.DisplayState> = operation(action.label) {
        val cmd = action.command() ?: throw IOException("That value is outside what RootForge allows (density ${ai.rootforge.os.display.DisplayTweaks.DENSITY_RANGE.first}-${ai.rootforge.os.display.DisplayTweaks.DENSITY_RANGE.last} dpi).")
        log.command("adb shell $cmd")
        val r = adb(listOf("shell", cmd), 30_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.trim().ifBlank { "the phone refused the change" }.take(300))
        val s = ai.rootforge.os.display.DisplayTweaks.parse(adb(listOf("shell", ai.rootforge.os.display.DisplayTweaks.COMMAND), 30_000).output)
        s.rows().forEach { (k, v) -> log.out("$k: $v") }
        s
    }

    /** Addresses, Wi-Fi link and an internet and name-lookup test, run on the phone. Read-only. */
    suspend fun adbNetwork(): Result<ai.rootforge.os.network.NetworkReport> = operation("Network check-up") {
        log.command("adb shell ip -o addr; dumpsys wifi | grep mWifiInfo; ping -c 3 1.1.1.1; ping -c 1 dns.google")
        val report = ai.rootforge.os.network.NetworkCheckup.parse(adb(listOf("shell", ai.rootforge.os.network.NetworkCheckup.COMMAND), 30_000).output)
        report.rows().forEach { (k, v) -> log.out("$k: $v") }
        report.warnings().forEach { log.warn(it) }
        report
    }

        /** Battery and storage of the connected phone, read-only. */
    suspend fun adbHealth(): Result<ai.rootforge.os.health.HealthReport> = operation("Phone health") {
        log.command("adb shell dumpsys battery; df -k /data /sdcard")
        val report = ai.rootforge.os.health.PhoneHealth.parse(adb(listOf("shell", ai.rootforge.os.health.PhoneHealth.COMMAND), 30_000).output)
        report.rows().forEach { (k, v) -> log.out("$k: $v") }
        report.warnings().forEach { log.warn(it) }
        report
    }

    /** Play Integrity check-up of the connected phone. Read-only: getprop, getenforce, pm list packages. */
    suspend fun adbIntegrityCheckup(): Result<ai.rootforge.os.integrity.IntegrityCheckup> = operation("Play Integrity check-up") {
        log.command("adb shell getprop; getenforce; pm list packages")
        val report = ai.rootforge.os.integrity.PlayIntegrityCheckup.parse(
            adb(listOf("shell", ai.rootforge.os.integrity.PlayIntegrityCheckup.COMMAND), 30_000).output,
        )
        report.logLines().forEach { log.out(it) }
        log.info(ai.rootforge.os.integrity.PlayIntegrityCheckup.ESTIMATE_NOTE)
        report
    }

    suspend fun adbScreenInfo(): Result<Unit> = operation("Screen info") {
        log.command("adb shell wm size")
        log.out(adb(listOf("shell", "wm", "size"), 15_000).output)
        log.command("adb shell wm density")
        log.out(adb(listOf("shell", "wm", "density"), 15_000).output)
    }

    suspend fun adbScreenshot(): Result<LibraryFile> = operation("Screenshot") {
        val remote = "/sdcard/Download/rf-screencap.png"
        log.command("adb shell screencap -p $remote")
        val cap = adb(listOf("shell", "screencap", "-p", remote), 30_000)
        log.out(cap.output)
        if (!cap.ok) throw IOException(cap.output.ifBlank { "screencap failed" })
        pullToLibrary(remote, "rf-screencap.png")
    }

    suspend fun adbScreenRecord(seconds: Int): Result<LibraryFile> = operation("Screen record") {
        val cmd = ai.rootforge.os.screen.ScreenRecord.command(seconds)
        log.command("adb shell $cmd")
        log.info("Recording the target's screen for $seconds s.")
        val r = adb(listOf("shell") + cmd.split(' '), ai.rootforge.os.screen.ScreenRecord.timeoutMs(seconds))
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "screenrecord failed" })
        val saved = pullToLibrary(ai.rootforge.os.screen.ScreenRecord.REMOTE_PATH, ai.rootforge.os.screen.ScreenRecord.libraryName(System.currentTimeMillis()))
        adb(listOf("shell", "rm", "-f", ai.rootforge.os.screen.ScreenRecord.REMOTE_PATH), 15_000)
        saved
    }

    suspend fun adbSideload(zip: LibraryFile): Result<Unit> = operation("Sideload ${zip.name}") {
        log.command("adb sideload ${zip.name}")
        val r = adb(listOf("sideload", zip.file.absolutePath), 600_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "adb sideload failed" })
    }

    private fun requireMtk(): File =
        HostToolset.exeNames("mtk").firstNotNullOfOrNull { HostToolset.which(it) }
            ?: throw IOException(ai.rootforge.os.mtk.MtkClient.installHint(HostToolset.isWindows()))

    /** Read-only: lists the MediaTek phone's partitions through the owner's mtkclient. */
    suspend fun mtkPrintGpt(): Result<List<String>> = operation("mtkclient: partition table") {
        val exe = requireMtk()
        log.info(ai.rootforge.os.mtk.MtkClient.HOW_TO_CONNECT)
        log.command("mtk printgpt")
        val r = runner.run(exe, ai.rootforge.os.mtk.MtkClient.printGptArgs(), ai.rootforge.os.mtk.MtkClient.TIMEOUT_MS)
        r.output.lines().filter { it.isNotBlank() }.forEach { logMasked(it) }
        if (!r.ok) throw IOException("mtk printgpt exited with ${r.exit}")
        val names = ai.rootforge.os.mtk.MtkClient.parseGpt(r.output)
        log.info("mtkclient listed ${names.size} partitions.")
        names
    }

    /** Read-only on the phone: copies one partition into the library with a new name. */
    suspend fun mtkBackupPartition(partition: String): Result<LibraryFile> = operation("mtkclient: back up $partition") {
        if (!ai.rootforge.os.mtk.MtkClient.isValidPartition(partition)) throw IOException("Not a partition name: $partition")
        val exe = requireMtk()
        val dest = library.fileFor(ai.rootforge.os.mtk.MtkClient.backupName(partition, System.currentTimeMillis()))
        log.info(ai.rootforge.os.mtk.MtkClient.HOW_TO_CONNECT)
        log.command("mtk r $partition ${dest.name}")
        val r = runner.run(exe, ai.rootforge.os.mtk.MtkClient.readPartitionArgs(partition, dest.absolutePath), ai.rootforge.os.mtk.MtkClient.TIMEOUT_MS)
        r.output.lines().filter { it.isNotBlank() }.forEach { logMasked(it) }
        if (!r.ok || !dest.isFile || dest.length() == 0L) {
            dest.delete()
            throw IOException("mtk r $partition did not produce a backup (exit ${r.exit}).")
        }
        library.refresh()
        log.info("Saved ${humanSize(dest.length())} to library as ${dest.name}.")
        LibraryFile(dest.name, dest)
    }

    @Volatile private var mirrorProc: Process? = null

    /**
     * Starts scrcpy for the connected adb serial. scrcpy runs on its own (it pushes its
     * server to /data/local/tmp and streams the screen); closing its window ends it.
     * It does not hold this device's operation lock, so other actions still run.
     */
    fun mirrorScreen() {
        val running = mirrorProc
        if (running != null && running.isAlive) {
            log.info("The mirror window is already open.")
            return
        }
        val serial = activeSerial() ?: run { log.error("Connect to a target over ADB first."); return }
        if (!ai.rootforge.os.screen.ScreenMirror.isValidSerial(serial)) { log.error("This target's serial cannot be passed to scrcpy."); return }
        val exe = HostToolset.exeNames("scrcpy").firstNotNullOfOrNull { HostToolset.which(it) }
        if (exe == null) {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            log.warn(ai.rootforge.os.screen.ScreenMirror.installHint(HostToolset.isWindows(), os.contains("mac")))
            return
        }
        val args = ai.rootforge.os.screen.ScreenMirror.args(serial)
        log.command("scrcpy ${args.joinToString(" ") { if (it == serial) SerialMask.mask(serial) else it }}")
        try {
            val pb = ProcessBuilder(listOf(exe.absolutePath) + args).redirectErrorStream(true)
            tools.adb?.let { pb.environment()["ADB"] = it.absolutePath }
            val proc = pb.start()
            proc.outputStream.close()
            mirrorProc = proc
            scope.launch(Dispatchers.IO) {
                try {
                    proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { logMasked(it) } }
                    log.info("Mirror window closed (exit ${proc.waitFor()}).")
                } catch (e: Exception) {
                    log.warn("Mirror ended: ${e.message}")
                }
            }
        } catch (e: Exception) {
            log.error("Could not start scrcpy: ${e.message}")
        }
    }

    /** `adb pair`: not tied to a device serial, so it runs outside the per-device lock. The code is masked in the log. */
    suspend fun wirelessPair(address: String, code: String): Result<Unit> = runCatching {
        val exe = tools.adb ?: throw IOException("adb not found on PATH / ANDROID_HOME.")
        val args = ai.rootforge.os.adbwifi.WirelessAdb.pairArgs(address, code)
        log.command(ai.rootforge.os.adbwifi.WirelessAdb.maskedPairLine(address))
        val r = withContext(Dispatchers.IO) { runner.run(exe, args, 60_000) }
        val out = r.output.replace(code, "******")
        if (out.isNotBlank()) log.out(out.trim())
        if (!r.ok || !ai.rootforge.os.adbwifi.WirelessAdb.pairSucceeded(r.output)) throw IOException("Pairing did not succeed. Check the address and the six-digit code on the phone; the code changes each time.")
        log.info("Paired. Now connect to the address shown under Wireless debugging (not the pairing port).")
    }.onFailure { log.error(it.message ?: "pair failed") }

    /** `adb mdns services`: phones advertising Wireless debugging on this network. */
    suspend fun wirelessScan(): Result<Unit> = runCatching {
        val exe = tools.adb ?: throw IOException("adb not found on PATH / ANDROID_HOME.")
        if (wirelessScanningState.value) return@runCatching
        wirelessScanningState.value = true
        try {
            log.command("adb mdns services")
            val r = withContext(Dispatchers.IO) { runner.run(exe, listOf("mdns", "services"), 15_000) }
            val found = ai.rootforge.os.adbwifi.WirelessDiscovery.parseAdbMdnsServices(r.output)
            wirelessFoundState.value = found
            log.info(
                if (found.isEmpty()) "No Wireless debugging phones found. Turn on Wireless debugging on the phone, on the same network as this computer; " +
                    "for pairing, keep its Pair device with pairing code screen open. Older adb versions may not support mdns."
                else "Found ${found.size} Wireless debugging service${if (found.size == 1) "" else "s"}. Tap Use to fill in the address.",
            )
        } finally {
            wirelessScanningState.value = false
        }
    }.onFailure { log.error(it.message ?: "mdns scan failed") }

    suspend fun wirelessConnect(address: String): Result<Unit> = runCatching {
        val exe = tools.adb ?: throw IOException("adb not found on PATH / ANDROID_HOME.")
        val args = ai.rootforge.os.adbwifi.WirelessAdb.connectArgs(address)
        log.command("adb ${args.joinToString(" ")}")
        val r = withContext(Dispatchers.IO) { runner.run(exe, args, 30_000) }
        if (r.output.isNotBlank()) log.out(r.output.trim())
        if (!ai.rootforge.os.adbwifi.WirelessAdb.connectSucceeded(r.output)) throw IOException("adb could not connect to $address.")
        log.info("Connected over Wi-Fi. The phone now shows on Devices as $address.")
        scanUsb()
    }.onFailure { log.error(it.message ?: "connect failed") }

    fun startLogcat(filter: String) {
        val exe = tools.adb ?: run { log.error("adb not found on PATH / ANDROID_HOME."); return }
        val serial = activeSerial() ?: run { log.error("Connect to a target over ADB first."); return }
        if (logcatState.value) return
        logcatStop = false
        logcatState.value = true
        logcatJob = scope.launch(Dispatchers.IO) {
            try {
                serialLock.withLock(serial, "Logcat") {
                    busyState.value = "Logcat"
                    val args = listOf("-s", serial, "logcat", "-v", "threadtime") + filter.split(" ").filter { it.isNotBlank() }
                    log.command("adb ${args.joinToString(" ")}")
                    try {
                        val proc = ProcessBuilder(listOf(exe.absolutePath) + args).start()
                        proc.outputStream.close()
                        proc.inputStream.bufferedReader().useLines { lines ->
                            for (line in lines) {
                                if (logcatStop) break
                                logMasked(line)
                            }
                        }
                        proc.destroyForcibly()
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

    suspend fun fastbootGetvar(name: String): Result<String> = operation("fastboot getvar $name") {
        log.command("fastboot getvar $name")
        val r = fastboot(listOf("getvar", name), 30_000)
        logMasked(r.output)
        r.output
    }

    suspend fun fastbootPartitionInfo(): Result<Unit> = operation("Partition info") {
        log.command("fastboot getvar all")
        val vars = getvarAll()
        vars.filterKeys { it.startsWith("partition-") || it in setOf("product", "current-slot", "slot-count") }
            .toSortedMap()
            .forEach { (k, v) -> logMasked("$k: $v") }
        val target = active
        if (target != null) {
            val identity = DeviceIdentityParser.fromFastboot(vars, target)
            publishIdentity(identity)
            infoState.value = identity.toTargetInfo()
        }
    }

    suspend fun fastbootReboot(target: RebootTarget, boundEpoch: Long? = null): Result<Unit> = operation("Reboot ${target.label}", boundEpoch) {
        log.command("fastboot ${target.command}")
        val args = when (target) {
            RebootTarget.SYSTEM -> listOf("reboot")
            RebootTarget.BOOTLOADER -> listOf("reboot-bootloader")
            RebootTarget.RECOVERY -> listOf("reboot-recovery")
            RebootTarget.FASTBOOTD -> listOf("reboot-fastboot")
        }
        fastboot(args, 30_000)
        log.info("Reboot requested.")
    }

    suspend fun fastbootFlash(partition: String, image: LibraryFile, source: String = "RootForge OS"): Result<Unit> =
        operation("Flash $partition") {
            val vars = getvarAll()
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
                maxDownload = FlashPlanner.parseNumber(vars["max-download-size"]),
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
            val after = getvarAll()
            if (after["unlocked"] != vars["unlocked"] || after["current-slot"] != vars["current-slot"] || after["serialno"] != vars["serialno"]) {
                throw IOException("The device state changed after you confirmed; nothing was written. Start again.")
            }
            FlashSafety.refuse(log, FlashSafety.evaluateLibrary(library, image, currentIdentity(after)))
            log.command("fastboot flash $partition ${image.name}")
            val r = fastboot(listOf("flash", partition, image.file.absolutePath), 600_000)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot flash failed" })
            log.info("Flashed $partition.")
        }

    suspend fun fastbootBootImage(image: LibraryFile): Result<Unit> = operation("Boot ${image.name} (temporary)") {
        val head = image.file.readPrefix(8)
        if (String(head, Charsets.ISO_8859_1) != "ANDROID!") throw IOException("${image.name} is not an Android boot image.")
        log.command("fastboot boot ${image.name}")
        val r = fastboot(listOf("boot", image.file.absolutePath), 180_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "fastboot boot failed" })
        log.info("The image was sent; the device boots it once and nothing is written.")
    }

    suspend fun fastbootSetSlot(slot: String, source: String = "RootForge OS"): Result<Unit> = operation("Switch to slot $slot") {
        val vars = getvarAll()
        if ((vars["slot-count"]?.toIntOrNull() ?: 0) < 2) throw IOException("This device reports no A/B slots.")
        val ok = approvals.request(
            title = "Switch active slot to $slot",
            lines = listOf("Current slot: ${vars["current-slot"] ?: "unknown"}", "New slot: $slot", "If the other slot holds an older or incomplete build the device may not boot."),
            source = source,
            phrase = "SLOT $slot",
        )
        if (!ok) throw IOException("Not confirmed; slot unchanged.")
        log.command("fastboot set_active $slot")
        val r = fastboot(listOf("set_active", slot), 30_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "set_active failed" })
        val after = getvarAll()
        val target = active
        if (target != null) {
            val identity = DeviceIdentityParser.fromFastboot(after, target)
            publishIdentity(identity)
            infoState.value = identity.toTargetInfo()
        }
    }

    suspend fun fastbootErase(partition: String): Result<Unit> = operation("Erase $partition") {
        if (!Regex("[A-Za-z0-9_.-]{1,40}").matches(partition)) throw IOException("Not a plausible partition name.")
        val ok = approvals.request(
            title = "Erase $partition",
            lines = listOf("Partition: $partition", "Erasing destroys its contents permanently.", if (partition == "userdata") "All user data on the target will be lost." else "Make sure you have a backup."),
            phrase = "ERASE $partition",
        )
        if (!ok) throw IOException("Not confirmed; nothing was erased.")
        log.command("fastboot erase $partition")
        val r = fastboot(listOf("erase", partition), 120_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "fastboot erase failed" })
    }

    suspend fun fastbootUnlock(source: String = "RootForge OS"): Result<Unit> = operation("Unlock bootloader") {
        val vars = getvarAll()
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
        var r = fastboot(listOf("flashing", "unlock"), 60_000)
        log.out(r.output)
        if (!r.ok) {
            log.warn("flashing unlock refused; trying oem unlock")
            r = fastboot(listOf("oem", "unlock"), 60_000)
            log.out(r.output)
        }
    }

    suspend fun fastbootLock(source: String = "RootForge OS"): Result<Unit> = operation("Lock bootloader") {
        val vars = getvarAll()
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
        val r = fastboot(listOf("flashing", "lock"), 60_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "flashing lock failed" })
    }

    suspend fun edlUpload(file: LibraryFile): Result<Unit> = operation("EDL upload programmer") {
        val edl = tools.edl ?: throw IOException("No `edl` binary on PATH. Desktop EDL uses bkerler's edl (Linux) or a vendor tool; this app ships none.")
        requireSoloEdl()
        val ok = approvals.request(
            title = "Send programmer to the EDL device",
            lines = listOf(
                "File: ${file.name} (${humanSize(file.size)})",
                "Binary: ${edl.absolutePath}",
                "Use only the loader built for this exact model and OEM.",
            ),
            phrase = "EDL",
        )
        if (!ok) throw IOException("Not confirmed; nothing was sent.")
        requireSoloEdl()
        log.command("edl --loader ${file.name} printgpt")
        val r = runner.run(edl, listOf("--loader", file.file.absolutePath, "printgpt"), 180_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "edl failed" })
    }

    suspend fun firehoseConfigure(memory: String): Result<Unit> = operation("Firehose configure") {
        log.warn("Desktop Firehose configure is not implemented as a raw Sahara client; use `edl` (bkerler) for $memory, or the Android USB-Host app.")
    }

    suspend fun firehoseInfo(lun: Int): Result<Unit> = operation("Firehose storage info") {
        val edl = tools.edl ?: throw IOException("No `edl` binary on PATH.")
        log.command("edl printgpt --lun $lun")
        val r = runner.run(edl, listOf("printgpt", "--lun", lun.toString()), 60_000)
        log.out(r.output)
    }

    suspend fun firehoseProgram(lun: Int, startSector: Long, sectorSize: Int, file: LibraryFile): Result<Unit> =
        operation("Firehose program") {
            val edl = tools.edl ?: throw IOException("No `edl` binary on PATH.")
            requireSoloEdl()
            val ok = approvals.request(
                title = "Write raw sectors via edl",
                lines = listOf("LUN $lun, start sector $startSector, sector size $sectorSize", "File: ${file.name} (${humanSize(file.size)})", "This overwrites storage at that exact location."),
                phrase = "WRITE LUN $lun SECTOR $startSector",
            )
            if (!ok) throw IOException("Not confirmed; nothing was written.")
            requireSoloEdl()
            log.command("edl w ...")
            val r = runner.run(
                edl,
                listOf("w", "--lun", lun.toString(), "--startsector", startSector.toString(), "--sectorsize", sectorSize.toString(), file.file.absolutePath),
                600_000,
            )
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "edl write failed" })
        }

    suspend fun firehoseReset(): Result<Unit> = operation("Firehose reset") {
        val edl = tools.edl ?: throw IOException("No `edl` binary on PATH.")
        requireSoloEdl()
        val r = runner.run(edl, listOf("reset"), 30_000)
        log.out(r.output)
    }

    fun inspectBootImage(file: LibraryFile): BootImageParser.Result {
        RandomAccessFile(file.file, "r").use { raf ->
            val head = ByteArray(minOf(4096L, raf.length()).toInt()).also { raf.readFully(it) }
            val tailLen = minOf(65536L, raf.length()).toInt()
            raf.seek(raf.length() - tailLen)
            val tail = ByteArray(tailLen).also { raf.readFully(it) }
            return BootImageParser.parse(head, tail, raf.length())
        }
    }

    fun bootImageInfoOrNull(file: LibraryFile): BootImageInfo? =
        (inspectBootImage(file) as? BootImageParser.Result.Ok)?.info

    suspend fun stageBootImage(image: LibraryFile): Result<Unit> = operation("Stage boot image on target") {
        val parsed = inspectBootImage(image)
        if (parsed is BootImageParser.Result.Invalid) throw IOException(parsed.reason)
        adbPush(image, RootPaths.stagedBootPath()).getOrThrow()
        log.info("Staged at ${RootPaths.stagedBootPath()}. Patch it with the manager app, then fetch the result.")
    }

    suspend fun launchManager(manager: RootManager): Result<Unit> = operation("Open ${manager.label} on target") {
        log.command("adb shell monkey -p ${manager.packageName}")
        val r = adb(listOf("shell", "monkey", "-p", manager.packageName, "-c", "android.intent.category.LAUNCHER", "1"), 30_000)
        log.out(r.output)
    }

    suspend fun findPatchedImage(manager: RootManager): Result<String?> = operation("Look for patched image") {
        val r = adb(listOf("shell", "ls", "-t", RootPaths.DOWNLOAD_DIR), 15_000)
        r.output.lines().map { it.trim() }.firstOrNull { it.startsWith(manager.patchedPrefix) && it.endsWith(".img") }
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
     * Read-only check-up of every phone the computer sees (USB, Wireless debugging, fastboot, 9008).
     * Only lists devices and reads: getprop, pm list packages, dumpsys battery, df, getenforce, fastboot getvar all.
     * The connected phone stays connected; every command names its own phone with -s.
     */
    suspend fun multiPhoneCheckup(): Result<ai.rootforge.os.checkup.MultiPhoneReport> =
        checkupOperation("Multi-phone check-up") {
            scan()
            val states = tools.adb?.let { runCatching { runner.run(it, listOf("devices", "-l"), 15_000).output }.getOrNull() }
                .orEmpty().let { ai.rootforge.os.checkup.MultiPhoneCheckup.adbStates(it) }
            val probes = targetState.value.map { target -> checkupProbe(target, states) }
            val report = ai.rootforge.os.checkup.MultiPhoneCheckup.build(probes, checkupNow())
            log.command("multi-phone check-up (read-only)")
            report.summary.lines().forEach { log.out(it) }
            report.phones.forEach { p -> log.out("Phone " + p.number + ": " + p.name + " · " + p.mode.label + " · " + p.rootLine) }
            report
        }

    private fun checkupProbe(
        target: AttachedTarget,
        states: Map<String, String>,
    ): ai.rootforge.os.checkup.CheckupProbe {
        val serial = target.serial ?: target.deviceName
        val mode = ai.rootforge.os.checkup.MultiPhoneCheckup.modeFromHostAdbState(states[serial], target)
        val problems = mutableListOf<String>()
        var identity = identityState.value[target.rosterKey()]
        var health: String? = null
        var integrity: String? = null
        fun read(args: List<String>): String? = runCatching { adb(args, 30_000, serial) }.getOrNull()?.takeIf { it.ok }?.output
        when {
            mode == ai.rootforge.os.checkup.CheckupMode.FASTBOOT -> {
                if (identity == null || identity.mode != TargetMode.FASTBOOT) {
                    identity = runCatching {
                        DeviceIdentityParser.fromFastboot(getvarAll(serial), target)
                    }.getOrElse { problems += "The bootloader did not answer."; identity }
                }
            }
            mode.runsAndroid || mode == ai.rootforge.os.checkup.CheckupMode.RECOVERY || mode == ai.rootforge.os.checkup.CheckupMode.SIDELOAD -> {
                if (identity == null || DeviceRoster.isAccessStub(identity)) {
                    identity = read(listOf("shell", "getprop"))?.let { dump ->
                        val pkgs = read(listOf("shell", "pm", "list", "packages")).orEmpty()
                        DeviceIdentityParser.fromAdb(DeviceIdentityParser.parseGetpropDump(dump), pkgs, target)
                    } ?: identity
                }
                if (mode.runsAndroid) {
                    health = read(listOf("shell", ai.rootforge.os.health.PhoneHealth.COMMAND))
                    if (health == null) problems += "Battery and storage could not be read."
                    integrity = read(listOf("shell", ai.rootforge.os.integrity.PlayIntegrityCheckup.COMMAND))
                    if (integrity == null) problems += "Play Integrity signs could not be read."
                } else {
                    problems += "Battery, storage and Play Integrity signs can only be read while Android is running."
                }
            }
            mode == ai.rootforge.os.checkup.CheckupMode.UNAUTHORIZED -> problems += "Unlock this phone and tap Allow USB debugging, then check again."
            mode == ai.rootforge.os.checkup.CheckupMode.OFFLINE -> problems += "The phone is offline. Unplug it and plug it in again."
            mode == ai.rootforge.os.checkup.CheckupMode.NO_PERMISSION -> problems += "This computer is not allowed to talk to the phone over USB (Linux USB permission)."
            mode == ai.rootforge.os.checkup.CheckupMode.EDL -> problems += "In emergency download mode the phone cannot answer questions about battery, root or integrity."
            else -> Unit
        }
        return ai.rootforge.os.checkup.CheckupProbe(target, mode, identity, health, integrity, problems)
    }

    /**
     * Like [operationOn], but without pinning adb to one serial: the check-up names each phone
     * itself with an explicit -s, and nothing here writes to a phone.
     */
    private suspend fun <T> checkupOperation(label: String, block: suspend () -> T): Result<T> = try {
        serialLock.withLock(null, label) {
            busyState.value = label
            try {
                Result.success(withContext(Dispatchers.IO) { block() })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("$label failed: ${e.message ?: e.javaClass.simpleName}")
                Result.failure(e)
            }
        }
    } finally {
        refreshBusy()
    }

    private fun checkupNow(): String =
        java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    /** Saves a finished report as Markdown (csv = false) or CSV (csv = true) in the library folder. */
    suspend fun saveCheckupReport(report: ai.rootforge.os.checkup.MultiPhoneReport, csv: Boolean): Result<LibraryFile> =
        checkupOperation("Save check-up report") {
            val serials = knownSerials()
            val text = if (csv) ai.rootforge.os.checkup.MultiPhoneCheckup.toCsv(report, serials)
            else ai.rootforge.os.checkup.MultiPhoneCheckup.toMarkdown(report, serials)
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
        ai.rootforge.os.factory.FactoryFlashEngine(library, approvals, log, DesktopFactoryFlashBridge())

    private inner class DesktopFactoryFlashBridge : ai.rootforge.os.factory.FactoryFlashBridge {
        override val hasHostFastbootUpdate: Boolean = true
        override val singleDownloadLimit: Long? = null

        override suspend fun connectedMode(): TargetMode? = active?.mode

        override suspend fun fastbootGetvarAll(): Map<String, String> = getvarAll()

        private fun runFb(args: List<String>, timeoutMs: Long) {
            val r = fastboot(args, timeoutMs)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot ${args.first()} failed" })
        }

        override suspend fun flashPartition(partition: String, image: File) =
            runFb(listOf("flash", partition, image.absolutePath), 30 * 60_000L)

        override suspend fun erasePartition(partition: String) = runFb(listOf("erase", partition), 10 * 60_000L)

        override suspend fun downloadAndCommand(image: File, command: String) {
            throw IOException("The PC app uses Google's fastboot tool for the update step.")
        }

        override suspend fun rebootBootloader() {
            runCatching { fastboot(listOf("reboot-bootloader"), 30_000) }
        }

        override suspend fun rebootFastbootd() {
            runCatching { fastboot(listOf("reboot-fastboot"), 30_000) }
        }

        override suspend fun rebootSystem() {
            runCatching { fastboot(listOf("reboot"), 30_000) }
        }

        override suspend fun waitForFastboot(timeoutMs: Long): Boolean {
            kotlinx.coroutines.delay(3000)
            val wantSerial = active?.serial?.takeIf { it.isNotBlank() && !it.contains(':') }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val fbExe = tools.fastboot ?: return false
                val found = HostDevices.parseFastboot(runner.run(fbExe, listOf("devices"), 5_000).output)
                val match = if (wantSerial != null) found.firstOrNull { it.serial == wantSerial } else found.firstOrNull()
                if (match != null) {
                    active = match
                    linkState.value = LinkState.Connected(TargetMode.FASTBOOT, match.publicLabel())
                    return true
                }
                kotlinx.coroutines.delay(1500)
            }
            return false
        }

        override suspend fun hostFastbootUpdate(imageZip: File, wipe: Boolean, onLine: (String) -> Unit) {
            val args = (if (wipe) listOf("-w") else emptyList()) + listOf("update", imageZip.absolutePath)
            val r = fastboot(args, 90 * 60_000L)
            r.output.lines().filter { it.isNotBlank() }.forEach(onLine)
            if (!r.ok) throw IOException(r.output.lines().lastOrNull { it.isNotBlank() } ?: "fastboot update failed")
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
        ai.rootforge.os.rescue.BootloopRescueEngine(library, approvals, log, DesktopBootloopRescueBridge())

    private inner class DesktopBootloopRescueBridge : ai.rootforge.os.rescue.BootloopRescueBridge {
        private fun adbStateOfActive(): String? {
            val exe = tools.adb ?: return null
            val out = runner.run(exe, listOf("devices", "-l"), 15_000).output
            val serial = active?.serial
            val lines = out.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("List of devices") }
            val line = if (serial != null) lines.firstOrNull { it.substringBefore(' ') == serial } else lines.firstOrNull()
            return line?.split(Regex("\\s+"))?.getOrNull(1)
        }

        override suspend fun probe(): ai.rootforge.os.rescue.RescueProbeFacts {
            val target = active ?: return ai.rootforge.os.rescue.RescueProbeFacts(connectedMode = null)
            if (target.mode == TargetMode.FASTBOOT) {
                val vars = getvarAll()
                return ai.rootforge.os.rescue.RescueProbeFacts(
                    connectedMode = TargetMode.FASTBOOT,
                    identity = DeviceIdentityParser.fromFastboot(vars, target).toTargetIdentity(),
                    fastbootVars = vars,
                )
            }
            if (target.mode != TargetMode.ADB) return ai.rootforge.os.rescue.RescueProbeFacts(connectedMode = target.mode)
            val state = adbStateOfActive()
            if (state != null && state != "device" && state != "recovery" && state != "sideload") {
                return ai.rootforge.os.rescue.RescueProbeFacts(connectedMode = TargetMode.ADB, adbState = state)
            }
            fun sh(vararg cmd: String): String = runCatching { adb(listOf("shell") + cmd, 15_000).output }.getOrDefault("")
            val props = DeviceIdentityParser.parseGetpropDump(sh("getprop"))
            val identity = DeviceIdentityParser.fromAdb(props, "", target)
            val shellRoot = sh("id").contains("uid=0")
            val rooted = shellRoot || sh("su", "-c", "id").contains("uid=0")
            val modules = if (rooted) {
                val out = if (shellRoot) sh("ls", "-1", "/data/adb/modules") else sh("su", "-c", "'ls -1 /data/adb/modules'")
                ai.rootforge.os.rescue.RescueModeDetector.parseModuleList(out)
            } else emptyList()
            val magisk = if (rooted) {
                (if (shellRoot) sh("magisk", "-V") else sh("su", "-c", "'magisk -V'")).trim().let { it.isNotEmpty() && it.all(Char::isDigit) }
            } else false
            return ai.rootforge.os.rescue.RescueProbeFacts(
                connectedMode = TargetMode.ADB,
                adbState = state,
                bootCompleted = props["sys.boot_completed"],
                bootAnimStopped = props["init.svc.bootanim"]?.trim()?.let { it == "stopped" },
                identity = identity.toTargetIdentity(),
                rootShell = rooted,
                shellIsRoot = shellRoot,
                moduleNames = modules,
                hasMagisk = magisk,
            )
        }

        override suspend fun adbShell(command: String): ai.rootforge.os.rescue.RescueShellResult {
            val r = adb(listOf("shell", command), 120_000)
            return ai.rootforge.os.rescue.RescueShellResult(r.output, r.ok)
        }

        override suspend fun adbRebootBootloader() {
            log.command("adb reboot bootloader")
            val r = adb(listOf("reboot", "bootloader"), 30_000)
            if (!r.ok) throw IOException(r.output.ifBlank { "adb reboot bootloader failed" })
        }

        override suspend fun waitForFastboot(timeoutMs: Long): Boolean {
            val wantSerial = active?.serial?.takeIf { it.isNotBlank() && !it.contains(':') }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val fbExe = tools.fastboot ?: return false
                val found = HostDevices.parseFastboot(runner.run(fbExe, listOf("devices"), 5_000).output)
                val match = if (wantSerial != null) found.firstOrNull { it.serial == wantSerial } else found.firstOrNull()
                if (match != null) {
                    active = match
                    linkState.value = LinkState.Connected(TargetMode.FASTBOOT, match.publicLabel())
                    return true
                }
                kotlinx.coroutines.delay(1500)
            }
            return false
        }

        override suspend fun fastbootGetvarAll(): Map<String, String> = getvarAll()

        override suspend fun fastbootFlash(partition: String, image: LibraryFile) {
            log.command("fastboot flash $partition ${image.name}")
            val r = fastboot(listOf("flash", partition, image.file.absolutePath), 600_000)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot flash failed" })
        }

        override suspend fun fastbootSetActive(slot: String) {
            require(slot == "a" || slot == "b") { "bad slot" }
            val r = fastboot(listOf("set_active", slot), 30_000)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot set_active failed" })
        }

        override suspend fun fastbootReboot() {
            log.command("fastboot reboot")
            val r = fastboot(listOf("reboot"), 30_000)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot reboot failed" })
        }
    }

    private fun oneTapRootEngine(): ai.rootforge.os.root.OneTapRootEngine =
        ai.rootforge.os.root.OneTapRootEngine(library, approvals, log, DesktopOneTapRootBridge())

    private inner class DesktopOneTapRootBridge : ai.rootforge.os.root.OneTapRootBridge {
        override suspend fun currentMode(): TargetMode? = active?.mode

        override suspend fun readProbe(): ai.rootforge.os.root.RootDeviceProbe {
            val target = active
            if (target?.mode == TargetMode.FASTBOOT) {
                val vars = getvarAll()
                val identity = DeviceIdentityParser.fromFastboot(vars, target)
                publishIdentity(identity)
                val hasInitBoot = when {
                    vars.keys.any { it.startsWith("has-slot:init_boot") || it.startsWith("partition-size:init_boot") } -> true
                    vars.keys.any { it.startsWith("partition-size:boot") } -> false
                    else -> null
                }
                return ai.rootforge.os.root.RootDeviceProbe(
                    identity = identity,
                    hasInitBoot = hasInitBoot,
                )
            }
            val propsRaw = adb(listOf("shell", "getprop"), 20_000).output
            val props = DeviceIdentityParser.parseGetpropDump(propsRaw)
            val pkgs = adb(listOf("shell", "pm", "list", "packages"), 30_000).output
            val identity = if (target != null) {
                DeviceIdentityParser.fromAdb(props, pkgs, target)
            } else {
                DeviceIdentityParser.fromAdb(props, pkgs)
            }
            publishIdentity(identity)
            val kernelRaw = adb(listOf("shell", "uname", "-r"), 10_000).output.trim().ifBlank { null }
            val byName = adb(listOf("shell", "ls", "/dev/block/by-name"), 10_000).output
            val hasInitBoot = when {
                byName.lines().any { it.trim().startsWith("init_boot") } -> true
                byName.lines().any { it.trim().startsWith("boot") } -> false
                else -> null
            }
            val batteryOut = adb(listOf("shell", "dumpsys", "battery"), 15_000).output
            val battery = ai.rootforge.os.health.PhoneHealth.parseBattery(batteryOut)
            val charging = battery.power?.let { !it.equals("Battery", ignoreCase = true) }
            val suOut = runCatching { adb(listOf("shell", "su", "-c", "id"), 10_000) }.getOrNull()
            val rooted = suOut?.ok == true && suOut.output.contains("uid=0")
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
            val remote = "/data/local/tmp/rf-stock-$partition.img"
            val block = "/dev/block/by-name/$partition$slotSuffix"
            runCatching { adb(listOf("shell", "su", "-c", "rm -f $remote"), 10_000) }
            val dd = adb(listOf("shell", "su -c 'dd if=$block of=$remote bs=4096 && chmod 644 $remote'"), 120_000)
            if (!dd.ok) throw IOException("Could not read $block as root: ${dd.output.ifBlank { "dd exited ${dd.exit}" }}")
            val sizeRun = adb(listOf("shell", "su -c 'blockdev --getsize64 $block'"), 15_000)
            val partitionBytes = if (sizeRun.ok) parsePartitionBytes(sizeRun.output) else null
            val dest = library.fileFor(saveAsName)
            try {
                val pull = adb(listOf("pull", remote, dest.absolutePath), 180_000)
                if (!pull.ok) throw IOException("Could not pull $remote: ${pull.output}")
                val mismatch = stockBackupSizeMismatch(dest.length(), partitionBytes)
                if (mismatch != null) {
                    dest.delete()
                    throw IOException(mismatch)
                }
                library.refresh()
                return LibraryFile(dest.name, dest)
            } finally {
                runCatching { adb(listOf("shell", "rm", "-f", remote), 10_000) }
            }
        }

        override suspend fun stageBootImage(image: LibraryFile) {
            val remote = RootPaths.stagedBootPath()
            log.command("adb push ${image.name} $remote")
            val r = adb(listOf("push", image.file.absolutePath, remote), 120_000)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "adb push failed" })
        }

        override suspend fun launchManager(manager: RootManager) {
            log.command("adb shell monkey -p ${manager.packageName}")
            val r = adb(listOf("shell", "monkey", "-p", manager.packageName, "-c", "android.intent.category.LAUNCHER", "1"), 30_000)
            log.out(r.output)
        }

        override suspend fun findAndPullPatched(manager: RootManager): LibraryFile {
            val r = adb(listOf("shell", "ls", "-t", RootPaths.DOWNLOAD_DIR), 15_000)
            val remoteName = r.output.lines().map { it.trim() }
                .firstOrNull { it.startsWith(manager.patchedPrefix) && it.endsWith(".img") }
                ?: throw IOException("No ${manager.patchedPrefix}*.img found in ${RootPaths.DOWNLOAD_DIR} yet. Finish patching in ${manager.label} first.")
            require(Regex("[A-Za-z0-9._-]+\\.img").matches(remoteName)) { "unexpected file name" }
            val dest = library.fileFor(remoteName)
            val pull = adb(listOf("pull", "${RootPaths.DOWNLOAD_DIR}/$remoteName", dest.absolutePath), 180_000)
            if (!pull.ok) throw IOException(pull.output.ifBlank { "adb pull failed" })
            library.refresh()
            return LibraryFile(dest.name, dest)
        }

        override suspend fun rebootToBootloader() {
            log.command("adb reboot bootloader")
            val r = adb(listOf("reboot", "bootloader"), 30_000)
            if (!r.ok) throw IOException(r.output.ifBlank { "adb reboot bootloader failed" })
        }

        override suspend fun waitForFastboot(timeoutMs: Long): Boolean {
            val wantSerial = active?.serial?.takeIf { it.isNotBlank() && !it.contains(':') }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val fbExe = tools.fastboot ?: return false
                val r = runner.run(fbExe, listOf("devices"), 5_000)
                val found = HostDevices.parseFastboot(r.output)
                val match = if (wantSerial != null) found.firstOrNull { it.serial == wantSerial } else found.firstOrNull()
                if (match != null) {
                    active = match
                    linkState.value = LinkState.Connected(TargetMode.FASTBOOT, match.publicLabel())
                    return true
                }
                kotlinx.coroutines.delay(1500)
            }
            return false
        }

        override suspend fun fastbootGetvarAll(): Map<String, String> = getvarAll()

        override suspend fun fastbootFlash(partition: String, image: LibraryFile) {
            log.command("fastboot flash $partition ${image.name}")
            val r = fastboot(listOf("flash", partition, image.file.absolutePath), 600_000)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot flash failed" })
        }

        override suspend fun fastbootBoot(image: LibraryFile) {
            log.command("fastboot boot ${image.name}")
            val r = fastboot(listOf("boot", image.file.absolutePath), 180_000)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot boot failed" })
        }

        override suspend fun fastbootRebootSystem() {
            log.command("fastboot reboot")
            val r = fastboot(listOf("reboot"), 30_000)
            log.out(r.output)
            if (!r.ok) throw IOException(r.output.ifBlank { "fastboot reboot failed" })
        }

        override suspend fun verifyRootStatus(manager: RootManager): ai.rootforge.os.root.RootVerifyResult {
            val pkgs = runCatching { adb(listOf("shell", "pm", "list", "packages"), 20_000).output }.getOrDefault("")
            val installed = pkgs.contains("package:${manager.packageName}")
            val su = runCatching { adb(listOf("shell", "su", "-c", "id"), 15_000) }.getOrNull()
            val out = su?.output?.trim().orEmpty()
            val rooted = su?.ok == true && out.contains("uid=0")
            val summary = when {
                rooted -> "Root is active (uid=0) with ${manager.label}."
                installed -> "${manager.label} is installed, but shell root did not answer uid=0 yet. Open ${manager.label} on the phone to finish setup or allow shell access."
                else -> "Root is not active yet and ${manager.label} was not found in installed packages."
            }
            return ai.rootforge.os.root.RootVerifyResult(rooted, out, installed, summary)
        }
    }

    suspend fun buildModule(spec: ModuleSpec): Result<BuiltModule> = operation("Build module ${spec.id}") {
        val built = ModuleBuilder.build(spec)
        library.fileFor(built.fileName).writeBytes(built.zip)
        library.refresh()
        log.info("Built ${built.fileName} (${humanSize(built.zip.size.toLong())}, sha256 ${built.sha256})")
        built.entries.forEach { log.out("  $it") }
        built
    }

    suspend fun installModuleOnTarget(zip: LibraryFile, manager: RootManager): Result<String> =
        operation("Install ${zip.name} via ${manager.label}") {
            val check = ModuleArchiveCheck.inspect(zip.file)
            if (!check.ok) {
                check.blockers.forEach { log.warn("Module zip check: $it") }
                throw IOException(check.refusal(zip.name))
            }
            log.info("Module zip check passed for ${zip.name}: ${check.entries} entries, sha256 ${check.sha256}")
            check.warnings.forEach { log.warn("Module zip check: $it") }
            log.info("Reading installed module files on the target to check for clashes (read-only; the target may ask to allow root for the shell).")
            log.command("adb shell ${ModuleClash.ADB_SHELL_COMMAND}")
            val listing = adb(listOf("shell", ModuleClash.ADB_SHELL_COMMAND), 30_000)
            val clashes = ModuleClash.fromListing(check, listing.stdout, listing.exit)
            when {
                clashes == null -> log.warn("${ModuleClash.NOT_CHECKED} (exit ${listing.exit})")
                clashes.isEmpty() -> log.info(ModuleClash.NONE)
                else -> clashes.forEach { log.warn(it.line()) }
            }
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
            adb(listOf("push", zip.file.absolutePath, remote), 120_000)
            val bin = manager.moduleBinary
            val cmd = "su -c '$bin ${manager.moduleInstallCommand.substringAfter(' ')} $remote'"
            log.warn("The target may show a Superuser prompt for the shell; allow it once. On Magisk 31.1 and later there is no prompt: allow Shell ahead of time in the Magisk app's Superuser tab.")
            log.command("adb shell $cmd")
            val r = adb(listOf("shell", cmd), 180_000)
            log.out(r.output)
            adb(listOf("shell", "rm", "-f", remote), 15_000)
            if (!r.ok) throw IOException("Module install exited with ${r.exit}. Is ${manager.label} active and root granted to shell?")
            r.output
        }

    suspend fun probeAdbRecovery(): Result<RecoveryProbe> = operation("Probe recovery (USB target)") {
        val installer = RecoveryInstaller(log, library, approvals)
        val props = recoveryProps()
        val id = adb(listOf("shell", RecoveryCommands.suShell(RecoveryCommands.rootId())), 15_000)
        val rooted = installer.parseRoot(id.output, id.exit)
        val listing = if (rooted) {
            adb(listOf("shell", RecoveryCommands.suShell(RecoveryCommands.listPartitions())), 15_000).output
        } else {
            adb(listOf("shell", RecoveryCommands.listPartitions()), 15_000).output
        }
        installer.probe(RecoverySource.ADB_TARGET, props, listing, id.output, id.exit).also {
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
        if (probe.source != RecoverySource.ADB_TARGET) {
            throw IOException("Desktop writes recovery only on a USB-connected rooted target, not on this computer.")
        }
        RecoveryInstaller(log, library, approvals).install(HostAdbRootSession(), probe, image, dryRun, publishedMd5, publishedSha256)
    }

    suspend fun rebootCustomRecovery(probe: RecoveryProbe): Result<Unit> = operation("Reboot to recovery") {
        if (probe.source != RecoverySource.ADB_TARGET) throw IOException("Connect the target over ADB first.")
        RecoveryInstaller(log, library, approvals).rebootToRecovery(HostAdbRootSession())
    }

    private fun recoveryProps(): Map<String, String> {
        // `samePhone` compares serial, device and slot against a later full
        // `getprop` dump. A key left off this list is null on the probe and
        // does not match the live phone, so dry-run and write are refused.
        val keys = listOf(
            "ro.product.device", "ro.build.product", "ro.product.name", "ro.product.model",
            "ro.boot.slot_suffix", "ro.build.ab_update",
            "ro.serialno", "ro.boot.serialno",
        )
        val p = mutableMapOf<String, String>()
        for (k in keys) p[k] = adb(listOf("shell", "getprop", k), 10_000).stdout.trim()
        return p
    }

    private inner class HostAdbRootSession : RootSession {
        override fun su(command: String, timeoutMs: Long): RootShellResult {
            val r = adb(listOf("shell", RecoveryCommands.suShell(command)), timeoutMs)
            return RootShellResult(r.output, r.exit)
        }

        override fun push(local: File, remote: String) {
            require(remote == RecoveryCommands.IMAGE_REMOTE)
            val r = adb(listOf("push", local.absolutePath, remote), 300_000)
            if (!r.ok) throw IOException(r.output.ifBlank { "adb push failed" })
        }

        override fun pull(remote: String, local: File) {
            require(remote == RecoveryCommands.BACKUP_REMOTE || remote == RecoveryCommands.IMAGE_REMOTE)
            local.parentFile?.mkdirs()
            val r = adb(listOf("pull", remote, local.absolutePath), 300_000)
            if (!r.ok) throw IOException(r.output.ifBlank { "adb pull failed" })
        }

        override fun rebootRecovery() {
            adb(listOf("reboot", "recovery"), 30_000)
        }
    }

    private fun loadAdbInfo(target: AttachedTarget) {
        val serial = target.serial ?: target.deviceName
        val dump = adb(listOf("shell", "getprop"), 20_000, serial).output
        val parsed = DeviceIdentityParser.parseGetpropDump(dump)
        val props = parsed.ifEmpty {
            val keys = listOf(
                "ro.product.brand", "ro.product.manufacturer", "ro.product.model", "ro.product.name",
                "ro.product.device", "ro.board.platform", "ro.soc.model", "ro.soc.manufacturer",
                "ro.build.version.release", "ro.build.version.sdk", "ro.build.version.security_patch",
                "ro.build.fingerprint", "ro.serialno", "ro.boot.verifiedbootstate",
                "ro.boot.flash.locked", "ro.boot.vbmeta.device_state", "ro.boot.slot_suffix",
            )
            keys.associateWith { k -> adb(listOf("shell", "getprop", k), 10_000, serial).stdout.trim() }
        }
        val pkgs = adb(listOf("shell", "pm", "list", "packages"), 15_000, serial).output
        val identity = DeviceIdentityParser.fromAdb(props, pkgs, target)
        publishIdentity(identity)
        if (active?.rosterKey() == target.rosterKey()) infoState.value = identity.toTargetInfo()
    }

    private fun getvarAll(serial: String? = null): Map<String, String> {
        val r = fastboot(listOf("getvar", "all"), 30_000, serial)
        return DeviceIdentityParser.parseGetvarDump(r.output)
    }

    suspend fun identifyAttached(force: Boolean = false) {
        val current = targetState.value
        identityState.value = DeviceRoster.prune(identityState.value, current)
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
            publishIdentity(DeviceIdentityParser.stub(target, DeviceRoster.NOTE_HOST_UNAUTHORIZED))
            return
        }
        val key = target.rosterKey()
        serialLock.withLock(key, SerialOpLock.IDENTIFY_LABEL) {
            when (target.mode) {
                TargetMode.ADB -> loadAdbInfo(target)
                TargetMode.FASTBOOT -> {
                    val identity = DeviceIdentityParser.fromFastboot(getvarAll(target.serial ?: target.deviceName), target)
                    publishIdentity(identity)
                    if (active?.rosterKey() == key) infoState.value = identity.toTargetInfo()
                }
                TargetMode.EDL -> {
                    val identity = DeviceIdentityParser.fromEdl(target, previous = identityState.value[key])
                    publishIdentity(identity)
                    if (active?.rosterKey() == key) infoState.value = identity.toTargetInfo()
                }
                TargetMode.UNKNOWN -> Unit
            }
        }
    }

    private fun publishIdentity(identity: ai.rootforge.os.device.DeviceIdentity) {
        val key = identity.rosterKey().ifEmpty { return }
        identityState.update { it + (key to identity) }
        log.info("Identified ${identity.brand ?: "unknown"} ${identity.model ?: ""} (${identity.codename ?: "no codename"}) · ${identity.mode.label} · serial ${identity.maskedSerial}".replace("  ", " "))
    }

    private fun knownSerials(): List<String> =
        (targetState.value.mapNotNull { it.serial } + identityState.value.values.mapNotNull { it.serial } + listOfNotNull(active?.serial)).distinct()

    private fun logMasked(text: String) {
        log.out(SerialMask.replaceKnown(text, knownSerials()))
    }

    fun activeSerial(): String? = active?.serial ?: active?.deviceName

    /**
     * Host `edl` has no serial argument in this app. Refuse unless the connected
     * phone is the only 9008 device, re-checked after the confirmation dialog.
     */
    private fun requireSoloEdl() {
        val current = active
        if (current?.mode != TargetMode.EDL) {
            throw IOException("Connect the Qualcomm 9008 device before using the host edl tool. Nothing was sent.")
        }
        val attached = targetState.value.filter { it.mode == TargetMode.EDL }
        if (attached.size != 1 || attached.single().rosterKey() != current.rosterKey()) {
            throw IOException("The host edl tool cannot choose a serial. Refusing while ${attached.size} EDL devices are attached. Nothing was sent.")
        }
    }

    private fun pullToLibrary(remotePath: String, saveAs: String): LibraryFile {
        require(remotePath.startsWith("/")) { "Remote path must be absolute" }
        val dest = library.fileFor(saveAs)
        log.command("adb pull $remotePath")
        val r = adb(listOf("pull", remotePath, dest.absolutePath), 300_000)
        log.out(r.output)
        if (!r.ok) throw IOException(r.output.ifBlank { "adb pull failed" })
        library.refresh()
        log.info("Saved ${humanSize(dest.length())} to library as ${dest.name}.")
        return LibraryFile(dest.name, dest)
    }

    private fun requireAdb(): File = tools.adb ?: throw IOException("adb not found. Install Android platform-tools and put them on PATH, or set ANDROID_HOME.")
    private fun requireFastboot(): File = tools.fastboot ?: throw IOException("fastboot not found. Install Android platform-tools and put them on PATH, or set ANDROID_HOME.")

    private fun resolveBoundSerial(explicit: String?): String? {
        val pin = DeviceSerialPin.current()
        if (pin != null) {
            val bound = pin.serial?.takeIf { it.isNotEmpty() }
                ?: throw IOException("This action is not tied to a device serial; nothing was run.")
            if (explicit != null && explicit != bound) {
                throw IOException(
                    "This action is pinned to ${SerialMask.mask(bound)}; refusing to target ${SerialMask.mask(explicit)}.",
                )
            }
            return bound
        }
        return explicit ?: activeSerial()
    }

    private fun adb(args: List<String>, timeoutMs: Long, serial: String? = null): CmdResult {
        val exe = requireAdb()
        val chosen = resolveBoundSerial(serial)
        val full = if (chosen != null) listOf("-s", chosen) + args else args
        val r = runner.run(exe, full, timeoutMs)
        if (!r.ok && r.output.contains("no devices", ignoreCase = true)) throw IOException("No adb device (current mode: ${currentMode?.label ?: "none"}).")
        return r
    }

    private fun fastboot(args: List<String>, timeoutMs: Long, serial: String? = null): CmdResult {
        val exe = requireFastboot()
        val chosen = resolveBoundSerial(serial)
        val full = if (chosen != null) listOf("-s", chosen) + args else args
        return runner.run(exe, full, timeoutMs)
    }

    private suspend fun <T> operation(label: String, boundEpoch: Long? = null, block: suspend () -> T): Result<T> {
        val serial = try {
            synchronized(transportGate) {
                if (boundEpoch != null && boundEpoch != transportEpochValue) {
                    throw IOException("The connected device changed while you were confirming; nothing was run.")
                }
                active?.rosterKey()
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
        val activeKey = SerialOpLock.key(active?.rosterKey())
        busyState.value = serialLock.busyLabel(activeKey) ?: serialLock.busyMap.value.values.firstOrNull()
    }

    private suspend fun <T> operationOn(serial: String?, label: String, block: suspend () -> T): Result<T> {
        val logcatSerial = active?.rosterKey()
        if (logcatState.value && label != "Logcat" && (serial == null || serial == logcatSerial)) {
            val msg = "Stop logcat before running another action."
            log.error(msg)
            return Result.failure(IOException(msg))
        }
        return try {
            serialLock.withLock(serial, label) {
                busyState.value = label
                try {
                    Result.success(withContext(Dispatchers.IO + DeviceSerialPin(serial)) { block() })
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.error("$label failed: ${e.message ?: e.javaClass.simpleName}")
                    Result.failure(e)
                } finally {
                    progressState.value = null
                }
            }
        } finally {
            refreshBusy()
        }
    }
}
