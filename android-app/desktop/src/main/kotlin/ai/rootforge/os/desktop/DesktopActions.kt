package ai.rootforge.os.desktop

import ai.rootforge.os.bridge.CallerIdentity
import ai.rootforge.os.catalog.BuildCatalogStore
import ai.rootforge.os.core.DigestCheck
import ai.rootforge.os.core.FileInspection
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.TerminalCommand
import ai.rootforge.os.desktopmode.DesktopModeOp
import ai.rootforge.os.fastboot.RebootTarget
import ai.rootforge.os.core.FileDigest
import ai.rootforge.os.core.Library
import ai.rootforge.os.module.BuiltModule
import ai.rootforge.os.module.ModuleSpec
import ai.rootforge.os.recovery.RecoveryCatalogClient
import ai.rootforge.os.recovery.RecoveryFetcher
import ai.rootforge.os.recovery.RecoveryOffer
import ai.rootforge.os.recovery.RecoveryProbe
import ai.rootforge.os.recovery.RecoveryProject
import ai.rootforge.os.root.BootImageParser
import ai.rootforge.os.root.RootManager
import ai.rootforge.os.ui.AppActions
import ai.rootforge.os.device.SerialMask
import ai.rootforge.os.device.publicLabel
import ai.rootforge.os.usb.AttachedTarget
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import ai.rootforge.os.module.KeptListing
import ai.rootforge.os.module.ModuleListing
import ai.rootforge.os.module.ModuleListingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DesktopActions(
    private val controller: HostController,
    private val settings: DesktopSettings,
    private val buildCatalog: BuildCatalogStore,
    private val scope: CoroutineScope,
    private val moduleListings: ModuleListingStore,
    private val onFingerprint: () -> String,
) : AppActions {
    private val log get() = controller.log

    override fun requestUsbPermission(target: AttachedTarget) = controller.requestPermission(target)
    override fun connect(target: AttachedTarget) { scope.launch { controller.connect(target) } }
    override fun disconnect() = controller.disconnect()
    override fun refreshInfo() { scope.launch { controller.refreshInfo() } }
    override fun identifyDevices() {
        controller.scan()
        scope.launch { controller.identifyAttached(force = true) }
    }

    override fun importFile(then: (LibraryFile) -> Unit) {
        scope.launch {
            val file = withContext(Dispatchers.IO) { pickFile() } ?: return@launch
            runCatching { withContext(Dispatchers.IO) { controller.library.importFile(file) } }
                .onSuccess { log.info("Imported ${it.name}"); then(it) }
                .onFailure { log.error("Import failed: ${it.message}") }
        }
    }

    override fun deleteFile(name: String) {
        if (controller.library.delete(name)) log.info("Removed $name") else log.error("Could not remove $name")
    }

    override fun downloadBuildCatalog() {
        scope.launch {
            log.info("Downloading the Custom RR catalog from raw.githubusercontent.com")
            withContext(Dispatchers.IO) { buildCatalog.download() }
                .onSuccess { log.info(it) }
                .onFailure { log.error("Catalog download failed: ${it.message}") }
        }
    }

    override fun importBuildCatalog() {
        scope.launch {
            val file = withContext(Dispatchers.IO) { pickFile() } ?: return@launch
            withContext(Dispatchers.IO) { buildCatalog.import(file) }
                .onSuccess { log.info(it) }
                .onFailure { log.error("Not imported as a catalog: ${it.message}") }
        }
    }

    override fun clearBuildCatalog() {
        buildCatalog.clear()
        log.info("Removed the stored build catalog")
    }

    override fun moduleListingsKept(then: (List<KeptListing>) -> Unit) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { moduleListings.kept() } }
                .onSuccess { then(it) }
                .onFailure { log.error("Could not read kept module listings: ${it.message}") }
        }
    }

    override fun moduleListingRefresh(url: String, then: (KeptListing) -> Unit) {
        scope.launch {
            log.info("Refreshing module listing from $url")
            runCatching { withContext(Dispatchers.IO) { moduleListings.refresh(url) } }
                .onSuccess {
                    log.info("Kept ${it.listing.repositoryName}: ${it.listing.modules.size} modules, ${it.listing.rejected.size} set aside (sha256 ${it.listing.sha256})")
                    then(it)
                }
                .onFailure { log.error("Listing refresh failed: ${it.message}") }
        }
    }

    override fun moduleListingDownload(listing: ModuleListing, moduleId: String, sha256: String, then: (LibraryFile) -> Unit) {
        scope.launch {
            val module = listing.find(moduleId)
            if (module == null) { log.error("$moduleId is not in ${listing.repositoryName}"); return@launch }
            val name = ModuleListingStore.libraryName(module)
            log.info("Downloading $name from ${java.net.URI(module.zipUrl).host}")
            runCatching {
                withContext(Dispatchers.IO) { moduleListings.download(listing, moduleId, sha256, controller.library.fileFor(name)) }
            }.onSuccess { report ->
                controller.library.refresh()
                log.info("Kept $name: SHA-256 matched and the zip check passed")
                report.summaryLines().forEach { log.info(it) }
                controller.library.get(name)?.let(then)
            }.onFailure { log.error("Module download failed: ${it.message}") }
        }
    }

    override fun adbShell(command: String) { scope.launch { controller.adbShell(command) } }
    override fun mirrorScreen() = controller.mirrorScreen()
    override fun adbScreenRecord(seconds: Int) { scope.launch { controller.adbScreenRecord(seconds) } }
    override fun debloatScan(then: (ai.rootforge.os.debloat.DebloatScan) -> Unit) { scope.launch { controller.debloatScan().onSuccess { then(it) } } }
    override fun debloatApply(plan: ai.rootforge.os.debloat.DebloatPlan.Ready, dryRun: Boolean, then: () -> Unit) {
        scope.launch { controller.debloatApply(plan, dryRun).onSuccess { then() } }
    }
    override fun adbReboot(target: String) { scope.launch { controller.adbReboot(target) } }
    override fun adbInstall(file: LibraryFile) { scope.launch { controller.adbInstall(file) } }
    override fun adbPush(file: LibraryFile, remotePath: String) { scope.launch { controller.adbPush(file, remotePath) } }
    override fun adbPull(remotePath: String, saveAs: String) { scope.launch { controller.adbPull(remotePath, saveAs) } }
    override fun adbListDir(path: String, then: (List<ai.rootforge.os.files.RemoteEntry>) -> Unit) {
        scope.launch { controller.adbListDir(path).onSuccess { then(it) } }
    }
    override fun adbBackupApk(packageName: String) { scope.launch { controller.adbBackupApk(packageName) } }
    override fun adbUserApps(then: (List<String>) -> Unit) {
        scope.launch { controller.adbListPackages(thirdPartyOnly = true).onSuccess { then(ai.rootforge.os.apps.UserApps.parse(it)) } }
    }
    override fun adbBackupAllApks(packages: List<String>) {
        scope.launch {
            // One app at a time on the same connection; a failed app is logged and the rest go on.
            var saved = 0
            val failed = mutableListOf<String>()
            for (pkg in packages) {
                controller.adbBackupApk(pkg).onSuccess { saved++ }.onFailure { failed += pkg }
            }
            log.info("Backed up $saved of ${packages.size} apps into the library.")
            if (failed.isNotEmpty()) log.warn("Not backed up: ${failed.joinToString(", ")}")
        }
    }
    override fun adbSideload(file: LibraryFile) { scope.launch { controller.adbSideload(file) } }
    override fun startLogcat(filter: String) = controller.startLogcat(filter)
    override fun stopLogcat() = controller.stopLogcat()

    override fun fastbootGetvar(name: String) {
        scope.launch { if (name == "all") controller.fastbootGetvar("all") else controller.fastbootGetvar(name) }
    }
    override fun fastbootFlash(partition: String, file: LibraryFile) { scope.launch { controller.fastbootFlash(partition, file) } }
    override fun fastbootBoot(file: LibraryFile) { scope.launch { controller.fastbootBootImage(file) } }
    override fun fastbootErase(partition: String) { scope.launch { controller.fastbootErase(partition) } }
    override fun fastbootUnlock() { scope.launch { controller.fastbootUnlock() } }
    override fun fastbootLock() { scope.launch { controller.fastbootLock() } }
    override fun fastbootSlot(slot: String) { scope.launch { controller.fastbootSetSlot(slot) } }
    override fun fastbootReboot(target: RebootTarget) { scope.launch { controller.fastbootReboot(target) } }

    override fun edlUpload(file: LibraryFile) { scope.launch { controller.edlUpload(file) } }
    override fun firehoseConfigure(memory: String) { scope.launch { controller.firehoseConfigure(memory) } }
    override fun firehoseInfo(lun: Int) { scope.launch { controller.firehoseInfo(lun) } }
    override fun firehoseProgram(lun: Int, startSector: Long, sectorSize: Int, file: LibraryFile) {
        scope.launch { controller.firehoseProgram(lun, startSector, sectorSize, file) }
    }
    override fun firehoseReset() { scope.launch { controller.firehoseReset() } }

    override fun inspectBoot(file: LibraryFile): BootImageParser.Result =
        runCatching { controller.inspectBootImage(file) }.getOrElse { BootImageParser.Result.Invalid("Could not read the file: ${it.message}") }

    override fun stageBoot(file: LibraryFile) { scope.launch { controller.stageBootImage(file) } }
    override fun launchManager(manager: RootManager) { scope.launch { controller.launchManager(manager) } }
    override fun fetchPatched(manager: RootManager, then: (LibraryFile) -> Unit) {
        scope.launch {
            val name = controller.findPatchedImage(manager).getOrNull() ?: return@launch
            controller.pullPatchedImage(name).onSuccess { then(it) }
        }
    }

    override fun oneTapRootProbe(then: (ai.rootforge.os.root.RootDeviceProbe, ai.rootforge.os.root.RootRecommendation, ai.rootforge.os.root.RootBackupRecord?) -> Unit) {
        scope.launch { controller.oneTapRootProbe().onSuccess { (p, r, b) -> then(p, r, b) } }
    }

    override fun oneTapRootReadStock(probe: ai.rootforge.os.root.RootDeviceProbe, partition: String, then: (LibraryFile) -> Unit) {
        scope.launch { controller.oneTapRootReadStock(probe, partition).onSuccess { then(it) } }
    }

    override fun oneTapRootBackupAndStage(probe: ai.rootforge.os.root.RootDeviceProbe, stockImage: LibraryFile, manager: RootManager, partition: String, then: (ai.rootforge.os.root.RootBackupRecord) -> Unit) {
        scope.launch { controller.oneTapRootBackupAndStage(probe, stockImage, manager, partition).onSuccess { then(it) } }
    }

    override fun oneTapRootPullPatched(probe: ai.rootforge.os.root.RootDeviceProbe, manager: RootManager, backup: ai.rootforge.os.root.RootBackupRecord, then: (LibraryFile, ai.rootforge.os.root.RootBackupRecord) -> Unit) {
        scope.launch { controller.oneTapRootPullPatched(probe, manager, backup).onSuccess { (f, b) -> then(f, b) } }
    }

    override fun oneTapRootBootOnce(probe: ai.rootforge.os.root.RootDeviceProbe, patchedImage: LibraryFile, partition: String) {
        scope.launch { controller.oneTapRootBootOnce(probe, patchedImage, partition) }
    }

    override fun oneTapRootFlash(probe: ai.rootforge.os.root.RootDeviceProbe, backup: ai.rootforge.os.root.RootBackupRecord, patchedImage: LibraryFile, partition: String, manager: RootManager) {
        scope.launch { controller.oneTapRootFlash(probe, backup, patchedImage, partition, manager) }
    }

    override fun oneTapRootVerify(manager: RootManager, then: (ai.rootforge.os.root.RootVerifyResult) -> Unit) {
        scope.launch { controller.oneTapRootVerify(manager).onSuccess { then(it) } }
    }

    override fun oneTapRootUndo(probe: ai.rootforge.os.root.RootDeviceProbe?, backup: ai.rootforge.os.root.RootBackupRecord) {
        scope.launch { controller.oneTapRootUndo(probe, backup) }
    }
    override fun rescueCheck(then: (ai.rootforge.os.rescue.RescueDetection, List<ai.rootforge.os.rescue.RescueBackup>) -> Unit) {
        scope.launch { controller.rescueCheck().onSuccess { (d, b) -> then(d, b) } }
    }

    override fun rescueFixModules(fix: ai.rootforge.os.rescue.ModuleFix) {
        scope.launch { controller.rescueFixModules(fix) }
    }

    override fun rescueRestore(fileName: String) {
        scope.launch { controller.rescueRestore(fileName) }
    }

    override fun rescueSwitchSlot() {
        scope.launch { controller.rescueSwitchSlot() }
    }

    override fun factoryCheckPhone(then: (ai.rootforge.os.factory.FactoryPhoneCheck) -> Unit) {
        scope.launch { controller.factoryCheckPhone().onSuccess { then(it) } }
    }

    override fun factoryPrepare(zip: LibraryFile, sha256: String, expectedCodename: String?, then: (ai.rootforge.os.factory.FactoryPrepareResult) -> Unit) {
        scope.launch { controller.factoryPrepare(zip, sha256, expectedCodename).onSuccess { then(it) }.onFailure { then(ai.rootforge.os.factory.FactoryPrepareResult.Failed(it.message ?: "Could not check the factory image.")) } }
    }

    override fun factoryPlan(
        image: ai.rootforge.os.factory.PreparedFactoryImage,
        phone: ai.rootforge.os.factory.FactoryPhoneCheck?,
        mode: ai.rootforge.os.factory.FactoryDataMode,
    ): ai.rootforge.os.factory.FactoryFlashPlan = controller.factoryPlan(image, phone, mode)

    override fun factoryFlash(
        image: ai.rootforge.os.factory.PreparedFactoryImage,
        mode: ai.rootforge.os.factory.FactoryDataMode,
        then: (ai.rootforge.os.factory.FactoryFlashOutcome) -> Unit,
    ) {
        scope.launch {
            controller.factoryFlash(image, mode)
                .onSuccess { then(it) }
                .onFailure { then(ai.rootforge.os.factory.FactoryFlashOutcome.Refused(it.message ?: "Factory image flash failed.")) }
        }
    }

    override val factoryUsesHostFastboot: Boolean get() = true


    override fun pixelVerifyFactoryZip(zip: LibraryFile, sha256: String, then: (ai.rootforge.os.core.DigestCheck) -> Unit) {
        scope.launch {
            val check = withContext(Dispatchers.IO) { ai.rootforge.os.root.PixelFirmwareHelper.verifyFactoryZip(zip.file, sha256) }
            if (check.ok) log.info("Pixel factory image ${zip.name}: ${check.message}") else log.error("Pixel factory image ${zip.name}: ${check.message}")
            then(check)
        }
    }

    override fun pixelExtractStock(
        zip: LibraryFile,
        sha256: String,
        partition: String,
        expectedCodename: String?,
        expectedBuildId: String?,
        then: (ai.rootforge.os.root.PixelExtractResult) -> Unit,
    ) {
        scope.launch {
            val libDir = zip.file.parentFile ?: controller.library.fileFor("x").parentFile!!
            val result = withContext(Dispatchers.IO) {
                ai.rootforge.os.root.PixelFirmwareHelper.extractStockImage(zip.file, sha256, libDir, partition, expectedCodename, expectedBuildId)
            }
            when (result) {
                is ai.rootforge.os.root.PixelExtractResult.Ok -> {
                    controller.library.refresh()
                    log.info("Pixel helper: took ${result.partition}.img (build ${result.buildId}) from ${zip.name}; saved as ${result.image.name}, SHA-256 ${result.sha256.take(16)}...")
                    result.warnings.forEach { log.warn(it) }
                }
                is ai.rootforge.os.root.PixelExtractResult.Failed -> log.error("Pixel helper: ${result.reason}")
            }
            then(result)
        }
    }

    override fun buildModule(spec: ModuleSpec, then: (BuiltModule) -> Unit) {
        scope.launch { controller.buildModule(spec).onSuccess { then(it) } }
    }
    override fun installModule(file: LibraryFile, manager: RootManager) { scope.launch { controller.installModuleOnTarget(file, manager) } }
    override fun refreshLocalRoot() = Unit
    override fun listLocalModules() = log.info("Listing modules with su is only in the Android APK (this phone).")
    override fun installModuleLocally(file: LibraryFile, manager: RootManager, dryRun: Boolean) =
        log.info("Installing with su on this computer is not supported. Use Push and install on target.")
    override fun rebootThisPhone() = log.info("Reboot this phone is only in the Android APK.")

    override fun probeCustomRecovery(then: (List<RecoveryProbe>) -> Unit) {
        scope.launch {
            controller.probeAdbRecovery()
                .onSuccess { then(listOf(it)) }
                .onFailure { log.error("USB target probe failed: ${it.message}"); then(emptyList()) }
        }
    }

    override fun lookupOfficialRecoveries(codenames: List<String>, project: RecoveryProject?, then: (List<RecoveryOffer>) -> Unit) {
        scope.launch {
            val which = project?.name ?: "TWRP and PitchBlack"
            log.info("Looking up $which for ${codenames.joinToString()}")
            runCatching {
                withContext(Dispatchers.IO) { RecoveryCatalogClient().lookup(codenames, project) }
            }.onSuccess {
                log.info("Found ${it.size} official recovery file(s).")
                then(it)
            }.onFailure { log.error("Recovery lookup failed: ${it.message}") }
        }
    }

    override fun downloadOfficialRecovery(offer: RecoveryOffer, then: (LibraryFile, RecoveryOffer) -> Unit) {
        val url = offer.safeDownloadUrl() ?: run {
            log.error("Refusing a non-https or off-host download: ${offer.downloadUrl}")
            return
        }
        scope.launch {
            log.info("Downloading ${offer.filename} from ${java.net.URI(url).host}")
            runCatching {
                withContext(Dispatchers.IO) {
                    val checked = RecoveryCatalogClient().withPublishedChecksums(offer)
                    logPublishedChecksums(checked)
                    val dest = controller.library.fileFor(Library.sanitize(offer.filename))
                    RecoveryFetcher.downloadChecked(
                        url,
                        dest,
                        referer = checked.referer,
                        md5 = checked.md5,
                        sha256 = checked.sha256,
                        label = checked.filename,
                    )
                    controller.library.refresh()
                    val stored = controller.library.get(dest.name) ?: error("Download was not stored.")
                    log.info("Saved ${stored.name} (SHA-256 ${FileDigest.sha256Hex(stored.file)})")
                    stored to checked
                }
            }.onSuccess { (stored, checked) -> then(stored, checked) }.onFailure { log.error("Download failed: ${it.message}") }
        }
    }

    private fun logPublishedChecksums(offer: RecoveryOffer) {
        val found = listOfNotNull(offer.md5?.let { "MD5" }, offer.sha256?.let { "SHA-256" })
        if (found.isEmpty()) {
            log.info("No published checksum found for ${offer.filename}; it is still checked for being an image or zip.")
        } else {
            log.info("Checking ${offer.filename} against its published ${found.joinToString(" and ")}.")
        }
    }

    override fun installCustomRecovery(probe: RecoveryProbe, file: LibraryFile, dryRun: Boolean, publishedMd5: String?, publishedSha256: String?) {
        scope.launch { controller.installCustomRecovery(probe, file, dryRun, publishedMd5, publishedSha256) }
    }

    override fun rebootCustomRecovery(probe: RecoveryProbe) {
        scope.launch { controller.rebootCustomRecovery(probe) }
    }

    override fun answerApproval(id: Long, approve: Boolean, typed: String) {
        controller.approvals.answer(id, approve, typed)
    }

    override fun wirelessPair(address: String, code: String) { scope.launch { controller.wirelessPair(address, code) } }
    override fun wirelessConnect(address: String) { scope.launch { controller.wirelessConnect(address) } }
    override fun wirelessScan() { scope.launch { controller.wirelessScan() } }
    override fun portForwardAdd(reverse: Boolean, local: String, remote: String, then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit) {
        scope.launch { controller.portForwardAdd(reverse, local, remote); controller.portForwardList().onSuccess { then(it) } }
    }
    override fun portForwardList(then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit) { scope.launch { controller.portForwardList().onSuccess { then(it) } } }
    override fun portForwardRemove(rule: ai.rootforge.os.forward.ForwardRule, then: (List<ai.rootforge.os.forward.ForwardRule>) -> Unit) {
        scope.launch { controller.portForwardRemove(rule); controller.portForwardList().onSuccess { then(it) } }
    }
    override fun mtkPrintGpt(then: (List<String>) -> Unit) { scope.launch { controller.mtkPrintGpt().onSuccess { then(it) } } }
    override fun mtkBackupPartition(partition: String) { scope.launch { controller.mtkBackupPartition(partition) } }
    override fun scanUsb() = controller.scanUsb()
    override fun adbDeviceCheck() { scope.launch { controller.adbDeviceCheck() } }
    override fun adbListPackages(thirdPartyOnly: Boolean) { scope.launch { controller.adbListPackages(thirdPartyOnly) } }
    override fun adbScreenInfo() { scope.launch { controller.adbScreenInfo() } }
    override fun multiPhoneCheckup(includeThisPhone: Boolean, then: (ai.rootforge.os.checkup.MultiPhoneReport) -> Unit) {
        scope.launch { controller.multiPhoneCheckup().onSuccess { then(it) } }
    }

    override fun saveCheckupReport(report: ai.rootforge.os.checkup.MultiPhoneReport, csv: Boolean, then: (LibraryFile) -> Unit) {
        scope.launch { controller.saveCheckupReport(report, csv).onSuccess { then(it) } }
    }

    override fun adbHealth(then: (ai.rootforge.os.health.HealthReport) -> Unit) { scope.launch { controller.adbHealth().onSuccess { then(it) } } }
    override fun adbAppDetails(packageName: String, then: (ai.rootforge.os.apps.AppDetails?) -> Unit) {
        scope.launch { controller.adbAppDetails(packageName).onSuccess { then(it) } }
    }
    override fun adbNetwork(then: (ai.rootforge.os.network.NetworkReport) -> Unit) {
        scope.launch { controller.adbNetwork().onSuccess { then(it) } }
    }
    override fun adbStorage(then: (ai.rootforge.os.storage.StorageReport) -> Unit) {
        scope.launch { controller.adbStorage().onSuccess { then(it) } }
    }
    override fun adbDisplay(then: (ai.rootforge.os.display.DisplayState) -> Unit) {
        scope.launch { controller.adbDisplay().onSuccess { then(it) } }
    }
    override fun adbDisplayAction(action: ai.rootforge.os.display.DisplayAction, then: (ai.rootforge.os.display.DisplayState) -> Unit) {
        scope.launch { controller.adbDisplayAction(action).onSuccess { then(it) } }
    }
    override fun adbCrashes(then: (List<ai.rootforge.os.crash.CrashGroup>) -> Unit) {
        scope.launch { controller.adbCrashes().onSuccess { then(it) } }
    }
    override fun adbPermissionAudit(then: (ai.rootforge.os.privacy.PermissionReport) -> Unit) {
        scope.launch { controller.adbPermissionAudit().onSuccess { then(it) } }
    }
    override fun adbExportApps(then: (ai.rootforge.os.core.LibraryFile) -> Unit) {
        scope.launch { controller.adbExportApps().onSuccess { then(it) } }
    }
    override fun adbKey(key: ai.rootforge.os.remote.RemoteKey) { scope.launch { controller.adbKey(key) } }
    override fun adbTypeText(text: String) { scope.launch { controller.adbTypeText(text) } }
    override fun adbProperties(then: (List<ai.rootforge.os.props.PhoneProperty>) -> Unit) {
        scope.launch { controller.adbProperties().onSuccess { then(it) } }
    }
    override fun adbProcesses(then: (List<ai.rootforge.os.processes.RunningProcess>) -> Unit) {
        scope.launch { controller.adbProcesses().onSuccess { then(it) } }
    }
    override fun adbAppAction(action: ai.rootforge.os.apps.AppAction, then: (Boolean) -> Unit) {
        scope.launch { controller.adbAppAction(action).onSuccess { then(it) } }
    }
    override fun integrityCheckup(thisPhone: Boolean, then: (ai.rootforge.os.integrity.IntegrityCheckup) -> Unit) {
        if (thisPhone) {
            log.info("On the computer, connect the phone over ADB and use Check connected phone.")
            return
        }
        scope.launch { controller.adbIntegrityCheckup().onSuccess { then(it) } }
    }
    override fun adbScreenshot() { scope.launch { controller.adbScreenshot() } }
    override fun fastbootPartitionInfo() { scope.launch { controller.fastbootPartitionInfo() } }
    override fun inspectLibraryFile(file: LibraryFile): FileInspection = controller.inspectLibraryFile(file)
    override fun verifySha256(file: LibraryFile, expectedHex: String): DigestCheck = controller.verifyLibrarySha256(file, expectedHex)

    override fun runTerminal(line: String) {
        val cmd = TerminalCommand.parse(line) ?: return
        if (cmd is TerminalCommand.Help || cmd is TerminalCommand.Devices || cmd is TerminalCommand.Refused) log.command(line.trim())
        when (cmd) {
            TerminalCommand.Help -> log.out(TerminalCommand.HELP)
            TerminalCommand.Clear -> log.clear()
            TerminalCommand.Devices -> {
                val t = controller.targets.value
                if (t.isEmpty()) log.out("No devices (adb/fastboot/edl).") else t.forEach {
                    log.out("${SerialMask.mask(it.serial)}  ${it.mode.label}  ${it.publicLabel()}")
                }
            }
            is TerminalCommand.Refused -> log.warn(cmd.reason)
            is TerminalCommand.AdbShell -> adbShell(cmd.command)
            is TerminalCommand.AdbReboot -> adbReboot(cmd.target)
            is TerminalCommand.FastbootGetvar -> fastbootGetvar(cmd.name)
            is TerminalCommand.FastbootReboot -> fastbootReboot(cmd.target)
            is TerminalCommand.FastbootErase -> fastbootErase(cmd.partition)
            is TerminalCommand.FastbootSlot -> fastbootSlot(cmd.slot)
            TerminalCommand.FastbootUnlock -> fastbootUnlock()
            TerminalCommand.FastbootLock -> fastbootLock()
        }
    }

    override fun clearLog() = log.clear()

    override fun shareLog() {
        val sel = StringSelection(log.asText())
        Toolkit.getDefaultToolkit().systemClipboard.setContents(sel, sel)
        log.info("Log copied to the clipboard.")
    }

    override fun setBridgeEnabled(enabled: Boolean) { settings.bridgeEnabled = enabled }
    override fun setAutoConnect(enabled: Boolean) { settings.autoConnect = enabled }
    override fun setTerminalApp(packageName: String) = Unit
    override fun openTerminalApp() = log.info("Opening another app is an Android-only feature.")
    override fun pinVictorSuite() = Unit
    override fun launchDesktopMode(op: DesktopModeOp, edition: ai.rootforge.os.desktopmode.DesktopEdition?) =
        log.info("Desktop mode is an Android + VictorSuite feature. This computer already is the desktop client.")

    override fun resetAdbKey() {
        log.warn("Desktop uses the host adb key (~/.android/adbkey). Remove that file yourself if you want a new identity; this app will not delete it.")
        log.info("Current identity: ${onFingerprint()}")
    }

    override fun approveController(caller: CallerIdentity) {
        log.info("Paired ${caller.packageName} (desktop pairing is the API token; see Settings).")
    }
    override fun dismissController(caller: CallerIdentity) = Unit
    override fun revokeController(packageName: String) = log.info("Revoked $packageName")

    override fun openUrl(url: String) {
        if (!url.startsWith("https://")) return
        runCatching { Desktop.getDesktop().browse(URI(url)) }
            .onFailure { log.warn("Could not open $url: ${it.message}") }
    }

    override fun requestShizukuPermission() = Unit
    override fun refreshShizuku() = Unit
    override fun openShizukuApp() = log.info("Shizuku is an Android-only feature.")
    override fun shizukuListPackages(thirdPartyOnly: Boolean) = Unit
    override fun shizukuPackageInfo(packageName: String) = Unit
    override fun shizukuSettingsGet(namespace: String, key: String) = Unit
    override fun shizukuGetprop(key: String) = Unit
    override fun shizukuListBlockDevices() = Unit
    override fun shizukuDeviceInfo() = Unit

    private fun pickFile(): File? {
        val dlg = FileDialog(null as Frame?, "Import into RootForge library", FileDialog.LOAD)
        dlg.isVisible = true
        val dir = dlg.directory ?: return null
        val name = dlg.file ?: return null
        return File(dir, name)
    }
}
