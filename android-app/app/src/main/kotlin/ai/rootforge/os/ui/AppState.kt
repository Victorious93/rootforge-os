package ai.rootforge.os.ui

import ai.rootforge.os.bridge.CallerIdentity
import ai.rootforge.os.bridge.PairedController
import ai.rootforge.os.catalog.LoadedCatalog
import ai.rootforge.os.core.ApprovalRequest
import ai.rootforge.os.debloat.DebloatPlan
import ai.rootforge.os.debloat.DebloatScan
import ai.rootforge.os.core.DigestCheck
import ai.rootforge.os.core.FileInspection
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.LinkState
import ai.rootforge.os.core.LogLine
import ai.rootforge.os.core.Progress
import ai.rootforge.os.core.TargetInfo
import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.fastboot.RebootTarget
import ai.rootforge.os.module.BuiltModule
import ai.rootforge.os.module.InstalledModule
import ai.rootforge.os.module.ModuleSpec
import ai.rootforge.os.recovery.RecoveryOffer
import ai.rootforge.os.recovery.RecoveryProbe
import ai.rootforge.os.recovery.RecoveryProject
import ai.rootforge.os.root.BootImageParser
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.desktopmode.DesktopModeOp
import ai.rootforge.os.desktopmode.DesktopModeView
import ai.rootforge.os.shizuku.ShizukuState
import ai.rootforge.os.theme.FleetThemeClient
import ai.rootforge.os.theme.FleetThemeState
import ai.rootforge.os.usb.AttachedTarget

/** Everything the screens render. Plain data so screens can be previewed and screenshot-tested. */
data class AppUiState(
    val targets: List<AttachedTarget> = emptyList(),
    val link: LinkState = LinkState.Disconnected,
    val info: TargetInfo? = null,
    val busy: String? = null,
    val progress: Progress? = null,
    val library: List<LibraryFile> = emptyList(),
    /** Custom RR build catalog, if the user downloaded or imported one. */
    val buildCatalog: LoadedCatalog? = null,
    val logcatRunning: Boolean = false,
    val log: List<LogLine> = emptyList(),
    val approvals: List<ApprovalRequest> = emptyList(),
    val bridgeEnabled: Boolean = false,
    val autoConnect: Boolean = true,
    /** Package of the terminal app RootForge hands off to; blank when not set. */
    val terminalApp: String = "",
    /** True where RootForge can launch another app (Android). Desktop has no hand-off. */
    val terminalHandoff: Boolean = false,
    /** Shows the Wireless debugging card: the desktop uses the host's adb, the phone app its own TLS client. */
    val wirelessAdb: Boolean = false,
    /** Wireless debugging services found by the last Find phones scan. */
    val wirelessFound: List<ai.rootforge.os.adbwifi.WirelessService> = emptyList(),
    /** True while a Find phones scan runs. */
    val wirelessScanning: Boolean = false,
    /** True on the desktop client, which can run the owner's mtkclient for MediaTek phones. */
    val mtkClient: Boolean = false,
    /** True on the desktop client, which can start scrcpy for live mirroring. */
    val screenMirror: Boolean = false,
    /** True on the desktop client, which can set up adb forward / reverse through the host's adb. */
    val portForward: Boolean = false,
    /**
     * VictorSuite Desktop mode. Null on the desktop client (hidden). On Android this is
     * always set, including the "not installed" hint, so a missing companion never crashes.
     */
    val desktopMode: DesktopModeView? = null,
    val nodeId: String = "",
    val paired: List<PairedController> = emptyList(),
    val pending: List<CallerIdentity> = emptyList(),
    val adbFingerprint: String = "",
    val appVersion: String = "",
    /** "this phone" on Android, "this computer" on desktop — used in empty-state copy. */
    val hostCaption: String = "this phone",
    val transportCaption: String = "Android USB Host API, pure Kotlin ADB, fastboot, Sahara",
    val emptyTargetsHint: String? = null,
    /** Desktop only: what the last host scan saw, for the "Why isn't my phone showing up?" helper. Null in the phone app. */
    val desktopScan: ai.rootforge.os.troubleshoot.DesktopScanFacts? = null,
    /** True on the desktop client running on Windows (driver step of the phone-not-found helper). */
    val hostWindows: Boolean = false,
    /** True on the desktop client running on macOS. */
    val hostMac: Boolean = false,
    /** Null on desktop: Shizuku is Android-only. */
    val shizuku: ShizukuState? = null,
    val shizukuBusy: Boolean = false,
    /** Last host-phone Shizuku readout. Never written to the shared command log. */
    val shizukuResult: String = "",
    /** True on the Android APK: this phone can run `su` for local module install. Desktop is false. */
    val localSu: Boolean = false,
    val localManagers: List<RootManager> = emptyList(),
    val localPreferred: RootManager? = null,
    val localRootNote: String = "",
    val localModules: List<InstalledModule> = emptyList(),
    /** True after a successful List on this phone (even if the list is empty). */
    val localListed: Boolean = false,
    /** Read-only identities keyed by serial (or USB device name). */
    val identities: Map<String, DeviceIdentity> = emptyMap(),
    /** Per-serial busy labels so two phones can work at once. */
    val serialBusy: Map<String, String> = emptyMap(),
    /**
     * VictorLaunch fleet palette, when the provider is present and pinned.
     * Default is the quiet "not available" state; desktop never queries.
     */
    val fleetTheme: FleetThemeState = FleetThemeClient.defaultState(),
)

/** Every user-triggerable action. The real implementation talks to the target; the preview one does nothing. */
interface AppActions {
    fun requestUsbPermission(target: AttachedTarget)
    fun connect(target: AttachedTarget)
    fun disconnect()
    fun refreshInfo()
    /** USB refresh + read-only identify of every attached phone. */
    fun identifyDevices()

    /** Opens the system file picker and copies the choice into the app library. */
    fun importFile(then: (LibraryFile) -> Unit = {})
    fun deleteFile(name: String)

    /** Fetches the Custom RR catalog over https. Only on an explicit tap. */
    fun downloadBuildCatalog()
    /** Picks a catalog.json / freshness.json and stores it as the build catalog. */
    fun importBuildCatalog()
    fun clearBuildCatalog()

    /** Reads the module listings kept on this device; [then] gets them. */
    fun moduleListingsKept(then: (List<ai.rootforge.os.module.KeptListing>) -> Unit)
    /** Fetches a repository's modules.json over https and keeps it if valid. Only on an explicit tap. */
    fun moduleListingRefresh(url: String, then: (ai.rootforge.os.module.KeptListing) -> Unit)
    /** Downloads a listed module into the library, only with the user's SHA-256 and a passing zip check. */
    fun moduleListingDownload(
        listing: ai.rootforge.os.module.ModuleListing,
        moduleId: String,
        sha256: String,
        then: (LibraryFile) -> Unit,
    )

    fun adbShell(command: String)
    fun adbReboot(target: String)
    fun adbInstall(file: LibraryFile)
    fun adbPush(file: LibraryFile, remotePath: String)
    fun adbPull(remotePath: String, saveAs: String)
    /** Lists one directory on the target for the file browser. [then] gets the entries. */
    fun adbListDir(path: String, then: (List<ai.rootforge.os.files.RemoteEntry>) -> Unit)
    /** Copies an installed app's APK files (base and splits) from the target into the library. */
    fun adbBackupApk(packageName: String)
    fun adbUserApps(then: (List<String>) -> Unit)
    fun adbBackupAllApks(packages: List<String>)
    fun adbSideload(file: LibraryFile)
    fun startLogcat(filter: String)
    fun stopLogcat()

    fun fastbootGetvar(name: String)
    fun fastbootFlash(partition: String, file: LibraryFile)
    fun fastbootBoot(file: LibraryFile)
    fun fastbootErase(partition: String)
    fun fastbootUnlock()
    fun fastbootLock()
    fun fastbootSlot(slot: String)
    fun fastbootReboot(target: RebootTarget)

    fun edlUpload(file: LibraryFile)
    fun firehoseConfigure(memory: String)
    fun firehoseInfo(lun: Int)
    fun firehoseProgram(lun: Int, startSector: Long, sectorSize: Int, file: LibraryFile)
    fun firehoseReset()

    fun inspectBoot(file: LibraryFile): BootImageParser.Result
    fun stageBoot(file: LibraryFile)
    fun launchManager(manager: RootManager)
    fun fetchPatched(manager: RootManager, then: (LibraryFile) -> Unit)

    fun oneTapRootProbe(then: (ai.rootforge.os.root.RootDeviceProbe, ai.rootforge.os.root.RootRecommendation, ai.rootforge.os.root.RootBackupRecord?) -> Unit)
    fun oneTapRootReadStock(probe: ai.rootforge.os.root.RootDeviceProbe, partition: String, then: (LibraryFile) -> Unit)
    fun oneTapRootBackupAndStage(probe: ai.rootforge.os.root.RootDeviceProbe, stockImage: LibraryFile, manager: RootManager, partition: String, then: (ai.rootforge.os.root.RootBackupRecord) -> Unit)
    fun oneTapRootPullPatched(probe: ai.rootforge.os.root.RootDeviceProbe, manager: RootManager, backup: ai.rootforge.os.root.RootBackupRecord, then: (LibraryFile, ai.rootforge.os.root.RootBackupRecord) -> Unit)
    fun oneTapRootBootOnce(probe: ai.rootforge.os.root.RootDeviceProbe, patchedImage: LibraryFile, partition: String)
    fun oneTapRootFlash(probe: ai.rootforge.os.root.RootDeviceProbe, backup: ai.rootforge.os.root.RootBackupRecord, patchedImage: LibraryFile, partition: String, manager: RootManager)
    fun oneTapRootVerify(manager: RootManager, then: (ai.rootforge.os.root.RootVerifyResult) -> Unit)
    fun oneTapRootUndo(probe: ai.rootforge.os.root.RootDeviceProbe?, backup: ai.rootforge.os.root.RootBackupRecord)
    fun rescueCheck(then: (ai.rootforge.os.rescue.RescueDetection, List<ai.rootforge.os.rescue.RescueBackup>) -> Unit)
    fun rescueFixModules(fix: ai.rootforge.os.rescue.ModuleFix)
    fun rescueRestore(fileName: String)
    fun rescueSwitchSlot()

    /** Factory image flash: reads the phone in fastboot (read-only). */
    fun factoryCheckPhone(then: (ai.rootforge.os.factory.FactoryPhoneCheck) -> Unit) = Unit

    /** Factory image flash: checks the factory zip against Google's SHA-256, unpacks it safely, writes safety files. Library only. */
    fun factoryPrepare(zip: LibraryFile, sha256: String, expectedCodename: String?, then: (ai.rootforge.os.factory.FactoryPrepareResult) -> Unit) = Unit

    /** Factory image flash: the numbered plan preview. Read-only. */
    fun factoryPlan(
        image: ai.rootforge.os.factory.PreparedFactoryImage,
        phone: ai.rootforge.os.factory.FactoryPhoneCheck?,
        mode: ai.rootforge.os.factory.FactoryDataMode,
    ): ai.rootforge.os.factory.FactoryFlashPlan? = null

    /** Factory image flash: runs the plan after the typed confirmation. Writes to the phone. */
    fun factoryFlash(
        image: ai.rootforge.os.factory.PreparedFactoryImage,
        mode: ai.rootforge.os.factory.FactoryDataMode,
        then: (ai.rootforge.os.factory.FactoryFlashOutcome) -> Unit,
    ) = Unit

    /** True on the PC app, which uses Google's fastboot tool for the update step. */
    val factoryUsesHostFastboot: Boolean get() = false

    /** Pixel helper: checks an imported factory image zip against the SHA-256 copied from Google's page. Runs off the phone. */
    fun pixelVerifyFactoryZip(zip: LibraryFile, sha256: String, then: (ai.rootforge.os.core.DigestCheck) -> Unit) = Unit

    /** Pixel helper: checks the factory image zip, then takes boot.img or init_boot.img out for One-Tap Root. Writes only to the library. */
    fun pixelExtractStock(
        zip: LibraryFile,
        sha256: String,
        partition: String,
        expectedCodename: String?,
        expectedBuildId: String?,
        then: (ai.rootforge.os.root.PixelExtractResult) -> Unit,
    ) = Unit

    fun buildModule(spec: ModuleSpec, then: (BuiltModule) -> Unit)
    fun installModule(file: LibraryFile, manager: RootManager)
    /** Package scan only (no su). Android APK; no-op on desktop. */
    fun refreshLocalRoot()
    /** Read `/data/adb/modules` via su on this phone. */
    fun listLocalModules()
    /** Install [file] on this phone through [manager]. Dry-run logs the command and does not call su. */
    fun installModuleLocally(file: LibraryFile, manager: RootManager, dryRun: Boolean)
    /** `su -c reboot` on this phone. Never called from install. */
    fun rebootThisPhone()

    /** Probe this phone (Android) and/or the USB ADB target for root and recovery partitions. */
    fun probeCustomRecovery(then: (List<RecoveryProbe>) -> Unit)
    /** Official TWRP + PitchBlack listings for these codenames. Network, only on tap. [project] limits the lookup. */
    fun lookupOfficialRecoveries(codenames: List<String>, project: RecoveryProject? = null, then: (List<RecoveryOffer>) -> Unit)
    fun downloadOfficialRecovery(offer: RecoveryOffer, then: (LibraryFile, RecoveryOffer) -> Unit)
    fun installCustomRecovery(probe: RecoveryProbe, file: LibraryFile, dryRun: Boolean, publishedMd5: String?, publishedSha256: String?)
    fun rebootCustomRecovery(probe: RecoveryProbe)

    fun answerApproval(id: Long, approve: Boolean, typed: String)

    /** Pairs with a phone's "Pair device with pairing code" screen. The code is never logged. */
    fun wirelessPair(address: String, code: String)

    /** Connects to a paired phone's Wireless debugging address (`host:port`). */
    fun wirelessConnect(address: String)

    /** Looks for Wireless debugging phones on the local network (mDNS). Fills [AppUiState.wirelessFound]. */
    fun wirelessScan()
    /** Desktop: `mtk printgpt` (read-only). [then] gets the partition names. Android: logs that it is desktop-only. */
    fun mtkPrintGpt(then: (List<String>) -> Unit)

    /** Desktop: `adb forward` (or `adb reverse`) for the connected target. [then] gets the rules now in place. */
    fun portForwardAdd(reverse: Boolean, local: String, remote: String, then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit)
    fun portForwardList(then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit)
    fun portForwardRemove(rule: ai.rootforge.os.forward.ForwardRule, then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit)

    /** Desktop: `mtk r <partition>` into the library (read-only on the phone). */
    fun mtkBackupPartition(partition: String)

    fun scanUsb()
    fun adbDeviceCheck()
    fun adbListPackages(thirdPartyOnly: Boolean)

    /** Reads the target's package lists for the Debloat screen. */
    fun debloatScan(then: (DebloatScan) -> Unit)

    /** Runs a checked debloat plan (dry run, or live after the typed phrase). [then] runs when it finishes. */
    fun debloatApply(plan: DebloatPlan.Ready, dryRun: Boolean, then: () -> Unit)
    fun adbScreenInfo()
    /** Reads the connected phone's battery and storage. */
    fun adbHealth(then: (ai.rootforge.os.health.HealthReport) -> Unit)
    fun adbNetwork(then: (ai.rootforge.os.network.NetworkReport) -> Unit)
    /** Reads screen size, density, animation speed and stay-awake on the connected phone. */
    fun adbDisplay(then: (ai.rootforge.os.display.DisplayState) -> Unit)
    /** Applies one display tweak (animations, density, size reset, stay awake) and reads the settings back. */
    fun adbDisplayAction(action: ai.rootforge.os.display.DisplayAction, then: (ai.rootforge.os.display.DisplayState) -> Unit)
    /** Saves a CSV of every package on the connected phone into the library. */
    fun adbExportApps(then: (ai.rootforge.os.core.LibraryFile) -> Unit)
    /** Lists which installed apps hold camera, microphone, location and other guarded permissions. Read-only. */
    fun adbPermissionAudit(then: (ai.rootforge.os.privacy.PermissionReport) -> Unit)
    /** Reads which apps use the most storage on the connected phone. Read-only. */
    fun adbStorage(then: (ai.rootforge.os.storage.StorageReport) -> Unit)
    /** Reads the connected phone's crash log buffer, grouped by app. Read-only. */
    fun adbCrashes(then: (List<ai.rootforge.os.crash.CrashGroup>) -> Unit)
    fun adbAppDetails(packageName: String, then: (ai.rootforge.os.apps.AppDetails?) -> Unit)
    fun adbProcesses(then: (List<ai.rootforge.os.processes.RunningProcess>) -> Unit)
    fun adbProperties(then: (List<ai.rootforge.os.props.PhoneProperty>) -> Unit)
    fun adbKey(key: ai.rootforge.os.remote.RemoteKey)
    fun adbTypeText(text: String)
    fun adbAppAction(action: ai.rootforge.os.apps.AppAction, then: (Boolean) -> Unit)

    /** Read-only Play Integrity check-up. [thisPhone] reads this phone itself (phone app only); otherwise the connected phone. */
    fun integrityCheckup(thisPhone: Boolean, then: (ai.rootforge.os.integrity.IntegrityCheckup) -> Unit) = Unit

    /** Multi-phone check-up: reads every connected phone (and this phone when asked). Read-only. */
    fun multiPhoneCheckup(includeThisPhone: Boolean, then: (ai.rootforge.os.checkup.MultiPhoneReport) -> Unit) = Unit

    /** Saves a multi-phone check-up as Markdown or CSV in the library folder. Writes only that file. */
    fun saveCheckupReport(report: ai.rootforge.os.checkup.MultiPhoneReport, csv: Boolean, then: (LibraryFile) -> Unit) = Unit

    /** True in the phone app, where "Check this phone" can read the phone RootForge runs on. */
    val canCheckThisPhone: Boolean get() = false
    fun adbScreenshot()

    /** Desktop: opens a live scrcpy window for the connected target. Android: logs that it is desktop-only. */
    fun mirrorScreen()
    /** Records the target's screen for [seconds] (1 to 180) and pulls the MP4 into the library. */
    fun adbScreenRecord(seconds: Int)
    fun fastbootPartitionInfo()
    fun inspectLibraryFile(file: LibraryFile): FileInspection
    fun verifySha256(file: LibraryFile, expectedHex: String): DigestCheck

    fun runTerminal(line: String)
    fun clearLog()
    fun shareLog()

    fun setBridgeEnabled(enabled: Boolean)
    fun setAutoConnect(enabled: Boolean)

    /** Saves the terminal app package. Callers validate with `TerminalApp.isValidPackage` first. */
    fun setTerminalApp(packageName: String)

    /** Opens the configured terminal app. Launch only: no command, serial or file is passed. */
    fun openTerminalApp()

    /** Pins the currently installed VictorSuite package + signing certificate. */
    fun pinVictorSuite()

    /** Sends the documented Desktop-mode intent. No-op when the companion is not ready. */
    fun launchDesktopMode(op: DesktopModeOp, edition: ai.rootforge.os.desktopmode.DesktopEdition? = null)

    fun resetAdbKey()
    fun approveController(caller: CallerIdentity)
    fun dismissController(caller: CallerIdentity)
    fun revokeController(packageName: String)
    fun openUrl(url: String)

    fun requestShizukuPermission()
    fun refreshShizuku()
    fun openShizukuApp()
    fun shizukuListPackages(thirdPartyOnly: Boolean)
    fun shizukuPackageInfo(packageName: String)
    fun shizukuSettingsGet(namespace: String, key: String)
    fun shizukuGetprop(key: String)
    fun shizukuListBlockDevices()
    fun shizukuDeviceInfo()
}

object NoopActions : AppActions {
    override fun requestUsbPermission(target: AttachedTarget) = Unit
    override fun connect(target: AttachedTarget) = Unit
    override fun disconnect() = Unit
    override fun refreshInfo() = Unit
    override fun identifyDevices() = Unit
    override fun importFile(then: (LibraryFile) -> Unit) = Unit
    override fun deleteFile(name: String) = Unit
    override fun downloadBuildCatalog() = Unit
    override fun importBuildCatalog() = Unit
    override fun clearBuildCatalog() = Unit
    override fun moduleListingsKept(then: (List<ai.rootforge.os.module.KeptListing>) -> Unit) = Unit
    override fun moduleListingRefresh(url: String, then: (ai.rootforge.os.module.KeptListing) -> Unit) = Unit
    override fun moduleListingDownload(
        listing: ai.rootforge.os.module.ModuleListing,
        moduleId: String,
        sha256: String,
        then: (LibraryFile) -> Unit,
    ) = Unit
    override fun adbShell(command: String) = Unit
    override fun adbReboot(target: String) = Unit
    override fun adbInstall(file: LibraryFile) = Unit
    override fun adbPush(file: LibraryFile, remotePath: String) = Unit
    override fun adbPull(remotePath: String, saveAs: String) = Unit
    override fun adbListDir(path: String, then: (List<ai.rootforge.os.files.RemoteEntry>) -> Unit) = Unit
    override fun adbBackupApk(packageName: String) = Unit
    override fun adbUserApps(then: (List<String>) -> Unit) = Unit
    override fun adbBackupAllApks(packages: List<String>) = Unit
    override fun adbSideload(file: LibraryFile) = Unit
    override fun startLogcat(filter: String) = Unit
    override fun stopLogcat() = Unit
    override fun fastbootGetvar(name: String) = Unit
    override fun fastbootFlash(partition: String, file: LibraryFile) = Unit
    override fun fastbootBoot(file: LibraryFile) = Unit
    override fun fastbootErase(partition: String) = Unit
    override fun fastbootUnlock() = Unit
    override fun fastbootLock() = Unit
    override fun fastbootSlot(slot: String) = Unit
    override fun fastbootReboot(target: RebootTarget) = Unit
    override fun edlUpload(file: LibraryFile) = Unit
    override fun firehoseConfigure(memory: String) = Unit
    override fun firehoseInfo(lun: Int) = Unit
    override fun firehoseProgram(lun: Int, startSector: Long, sectorSize: Int, file: LibraryFile) = Unit
    override fun firehoseReset() = Unit
    override fun inspectBoot(file: LibraryFile) = BootImageParser.Result.Invalid("preview")
    override fun stageBoot(file: LibraryFile) = Unit
    override fun launchManager(manager: RootManager) = Unit
    override fun fetchPatched(manager: RootManager, then: (LibraryFile) -> Unit) = Unit
    override fun oneTapRootProbe(then: (ai.rootforge.os.root.RootDeviceProbe, ai.rootforge.os.root.RootRecommendation, ai.rootforge.os.root.RootBackupRecord?) -> Unit) = Unit
    override fun oneTapRootReadStock(probe: ai.rootforge.os.root.RootDeviceProbe, partition: String, then: (LibraryFile) -> Unit) = Unit
    override fun oneTapRootBackupAndStage(probe: ai.rootforge.os.root.RootDeviceProbe, stockImage: LibraryFile, manager: RootManager, partition: String, then: (ai.rootforge.os.root.RootBackupRecord) -> Unit) = Unit
    override fun oneTapRootPullPatched(probe: ai.rootforge.os.root.RootDeviceProbe, manager: RootManager, backup: ai.rootforge.os.root.RootBackupRecord, then: (LibraryFile, ai.rootforge.os.root.RootBackupRecord) -> Unit) = Unit
    override fun oneTapRootBootOnce(probe: ai.rootforge.os.root.RootDeviceProbe, patchedImage: LibraryFile, partition: String) = Unit
    override fun oneTapRootFlash(probe: ai.rootforge.os.root.RootDeviceProbe, backup: ai.rootforge.os.root.RootBackupRecord, patchedImage: LibraryFile, partition: String, manager: RootManager) = Unit
    override fun oneTapRootVerify(manager: RootManager, then: (ai.rootforge.os.root.RootVerifyResult) -> Unit) = Unit
    override fun oneTapRootUndo(probe: ai.rootforge.os.root.RootDeviceProbe?, backup: ai.rootforge.os.root.RootBackupRecord) = Unit

    override fun rescueCheck(then: (ai.rootforge.os.rescue.RescueDetection, List<ai.rootforge.os.rescue.RescueBackup>) -> Unit) = Unit
    override fun rescueFixModules(fix: ai.rootforge.os.rescue.ModuleFix) = Unit
    override fun rescueRestore(fileName: String) = Unit
    override fun rescueSwitchSlot() = Unit
    override fun buildModule(spec: ModuleSpec, then: (BuiltModule) -> Unit) = Unit
    override fun installModule(file: LibraryFile, manager: RootManager) = Unit
    override fun refreshLocalRoot() = Unit
    override fun listLocalModules() = Unit
    override fun installModuleLocally(file: LibraryFile, manager: RootManager, dryRun: Boolean) = Unit
    override fun rebootThisPhone() = Unit
    override fun probeCustomRecovery(then: (List<RecoveryProbe>) -> Unit) = Unit
    override fun lookupOfficialRecoveries(codenames: List<String>, project: RecoveryProject?, then: (List<RecoveryOffer>) -> Unit) = Unit
    override fun downloadOfficialRecovery(offer: RecoveryOffer, then: (LibraryFile, RecoveryOffer) -> Unit) = Unit
    override fun installCustomRecovery(probe: RecoveryProbe, file: LibraryFile, dryRun: Boolean, publishedMd5: String?, publishedSha256: String?) = Unit
    override fun rebootCustomRecovery(probe: RecoveryProbe) = Unit
    override fun answerApproval(id: Long, approve: Boolean, typed: String) = Unit
    override fun wirelessPair(address: String, code: String) = Unit
    override fun wirelessScan() = Unit
    override fun wirelessConnect(address: String) = Unit
    override fun mtkPrintGpt(then: (List<String>) -> Unit) = Unit
    override fun portForwardAdd(reverse: Boolean, local: String, remote: String, then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit) = Unit
    override fun portForwardList(then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit) = Unit
    override fun portForwardRemove(rule: ai.rootforge.os.forward.ForwardRule, then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit) = Unit
    override fun mtkBackupPartition(partition: String) = Unit
    override fun scanUsb() = Unit
    override fun adbDeviceCheck() = Unit
    override fun adbDisplay(then: (ai.rootforge.os.display.DisplayState) -> Unit) = Unit
    override fun adbDisplayAction(action: ai.rootforge.os.display.DisplayAction, then: (ai.rootforge.os.display.DisplayState) -> Unit) = Unit
    override fun adbExportApps(then: (ai.rootforge.os.core.LibraryFile) -> Unit) = Unit
    override fun adbListPackages(thirdPartyOnly: Boolean) = Unit
    override fun debloatScan(then: (DebloatScan) -> Unit) = Unit
    override fun adbPermissionAudit(then: (ai.rootforge.os.privacy.PermissionReport) -> Unit) = Unit
    override fun debloatApply(plan: DebloatPlan.Ready, dryRun: Boolean, then: () -> Unit) = Unit
    override fun adbScreenInfo() = Unit
    override fun adbHealth(then: (ai.rootforge.os.health.HealthReport) -> Unit) = Unit
    override fun adbNetwork(then: (ai.rootforge.os.network.NetworkReport) -> Unit) = Unit
    override fun adbStorage(then: (ai.rootforge.os.storage.StorageReport) -> Unit) = Unit
    override fun adbCrashes(then: (List<ai.rootforge.os.crash.CrashGroup>) -> Unit) = Unit
    override fun adbAppDetails(packageName: String, then: (ai.rootforge.os.apps.AppDetails?) -> Unit) = Unit
    override fun adbProcesses(then: (List<ai.rootforge.os.processes.RunningProcess>) -> Unit) = Unit
    override fun adbProperties(then: (List<ai.rootforge.os.props.PhoneProperty>) -> Unit) = Unit
    override fun adbKey(key: ai.rootforge.os.remote.RemoteKey) = Unit
    override fun adbTypeText(text: String) = Unit
    override fun adbAppAction(action: ai.rootforge.os.apps.AppAction, then: (Boolean) -> Unit) = Unit
    override fun adbScreenshot() = Unit
    override fun mirrorScreen() = Unit
    override fun adbScreenRecord(seconds: Int) = Unit
    override fun fastbootPartitionInfo() = Unit
    override fun inspectLibraryFile(file: LibraryFile) = ai.rootforge.os.core.FileInspector.inspect(file.name, file.size, ByteArray(0), "")
    override fun verifySha256(file: LibraryFile, expectedHex: String) = ai.rootforge.os.core.DigestCheck(false, expectedHex, "", "preview")
    override fun runTerminal(line: String) = Unit
    override fun clearLog() = Unit
    override fun shareLog() = Unit
    override fun setBridgeEnabled(enabled: Boolean) = Unit
    override fun setAutoConnect(enabled: Boolean) = Unit
    override fun setTerminalApp(packageName: String) = Unit
    override fun openTerminalApp() = Unit
    override fun pinVictorSuite() = Unit
    override fun launchDesktopMode(op: DesktopModeOp, edition: ai.rootforge.os.desktopmode.DesktopEdition?) = Unit
    override fun resetAdbKey() = Unit
    override fun approveController(caller: CallerIdentity) = Unit
    override fun dismissController(caller: CallerIdentity) = Unit
    override fun revokeController(packageName: String) = Unit
    override fun openUrl(url: String) = Unit
    override fun requestShizukuPermission() = Unit
    override fun refreshShizuku() = Unit
    override fun openShizukuApp() = Unit
    override fun shizukuListPackages(thirdPartyOnly: Boolean) = Unit
    override fun shizukuPackageInfo(packageName: String) = Unit
    override fun shizukuSettingsGet(namespace: String, key: String) = Unit
    override fun shizukuGetprop(key: String) = Unit
    override fun shizukuListBlockDevices() = Unit
    override fun shizukuDeviceInfo() = Unit
}
