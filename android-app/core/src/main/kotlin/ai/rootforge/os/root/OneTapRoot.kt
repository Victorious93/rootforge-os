// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.root

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.FileDigest
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.core.humanSize
import ai.rootforge.os.device.BootloaderLock
import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.fastboot.FlashManifest
import ai.rootforge.os.fastboot.FlashPlanner
import ai.rootforge.os.fastboot.FlashSafety
import ai.rootforge.os.fastboot.FlashSafetyResult
import ai.rootforge.os.fastboot.ImageClaim
import ai.rootforge.os.fastboot.TargetIdentity
import ai.rootforge.os.usb.TargetMode
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Parsed facts from uname -r on an Android phone. */
data class KernelReleaseInfo(
    val raw: String,
    val major: Int,
    val minor: Int,
    val patch: Int,
    val androidRelease: Int?,
    val kmiGeneration: Int?,
    val kmi: String?,
) {
    /**
     * Official GKI 2.0 kernels start at Linux 5.10 with an android<N>-<kmi>
     * release tag (for example 5.15.148-android14-11-...).
     */
    val isGki2: Boolean
        get() = (major > 5 || (major == 5 && minor >= 10)) && androidRelease != null && kmi != null

    /** APatch upstream supports ARM64 Android kernels from 3.18 through 6.12. */
    val supportsApatchKernelRange: Boolean
        get() {
            val atLeast318 = major > 3 || (major == 3 && minor >= 18)
            val atMost612 = major < 6 || (major == 6 && minor <= 12)
            return atLeast318 && atMost612
        }

    fun shortLabel(): String = buildString {
        append("$major.$minor.$patch")
        if (isGki2 && kmi != null) {
            append(" (GKI 2.0, KMI $kmi)")
        } else {
            append(" (non-GKI)")
        }
    }
}

object KernelReleaseParser {
    private val VERSION_RE = Regex("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?(.*)$")
    private val GKI_TAG_RE = Regex("-android(\\d+)-(\\d+)(?:$|[^0-9])", RegexOption.IGNORE_CASE)

    fun parse(raw: String?): KernelReleaseInfo? {
        val text = raw?.trim()?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        if (text.isEmpty()) return null
        val m = VERSION_RE.matchEntire(text) ?: return null
        val major = m.groupValues[1].toIntOrNull() ?: return null
        val minor = m.groupValues[2].toIntOrNull() ?: return null
        val patch = m.groupValues[3].toIntOrNull() ?: 0
        val tail = m.groupValues[4]
        val gkiMatch = GKI_TAG_RE.find(tail)
        val androidRel = gkiMatch?.groupValues?.get(1)?.toIntOrNull()
        val kmiGen = gkiMatch?.groupValues?.get(2)?.toIntOrNull()
        val kmi = if (androidRel != null && kmiGen != null) "$major.$minor-android$androidRel-$kmiGen" else null
        return KernelReleaseInfo(
            raw = text,
            major = major,
            minor = minor,
            patch = patch,
            androidRelease = androidRel,
            kmiGeneration = kmiGen,
            kmi = kmi,
        )
    }
}

/** Read-only snapshot of a phone gathered before recommending or running One-Tap Root. */
data class RootDeviceProbe(
    val identity: DeviceIdentity,
    val kernelRaw: String? = null,
    val kernel: KernelReleaseInfo? = KernelReleaseParser.parse(kernelRaw),
    val cpuAbi: String? = null,
    val firstApiLevel: Int? = null,
    val hasInitBoot: Boolean? = null,
    val currentRootActive: Boolean = false,
    val batteryPercent: Int? = null,
    val batteryCharging: Boolean? = null,
) {
    val isArm64: Boolean
        get() = cpuAbi?.lowercase()?.let { it.contains("arm64") || it.contains("aarch64") } ?: false

    val isSamsung: Boolean
        get() = "samsung" in identity.brandTokens()

    val slotSuffix: String
        get() = identity.slot?.takeIf { it == "a" || it == "b" }?.let { "_$it" } ?: ""

    /**
     * Which partition to patch and flash for [manager]:
     * - APatch always patches boot (it patches the Linux kernel binary directly).
     * - Magisk and KernelSU LKM patch init_boot on Android 13+ GKI devices that
     *   have an init_boot partition, and boot otherwise.
     */
    fun partitionFor(manager: RootManager): String {
        if (manager == RootManager.APATCH) return "boot"
        val useInitBoot = when (hasInitBoot) {
            true -> true
            false -> false
            null -> (firstApiLevel ?: 0) >= 33 && kernel?.isGki2 == true
        }
        return if (useInitBoot) "init_boot" else "boot"
    }

    /** fastboot boot requires a kernel, so it works for boot images, not init_boot. */
    fun canBootOnce(partition: String): Boolean = partition == "boot"
}

data class ManagerOption(
    val manager: RootManager,
    val supported: Boolean,
    val partition: String,
    val canBootOnce: Boolean,
    val summary: String,
    val caveat: String? = null,
)

data class RootRecommendation(
    val recommended: RootManager,
    val partition: String,
    val canBootOnce: Boolean,
    val reason: String,
    val options: List<ManagerOption>,
    val existingRootNote: String? = null,
)

/**
 * Recommends Magisk, KernelSU, or APatch in plain words based on verified
 * upstream compatibility rules. Never recommends unsupported forks.
 */
object OneTapRootAdvisor {
    fun recommend(probe: RootDeviceProbe): RootRecommendation {
        val k = probe.kernel
        val isGki2 = k?.isGki2 == true
        val apatchKernelOk = k?.supportsApatchKernelRange ?: false
        val apatchAbiOk = probe.cpuAbi == null || probe.isArm64

        val ksuPart = probe.partitionFor(RootManager.KERNELSU)
        val ksuSupported = isGki2
        val ksuSummary = when {
            isGki2 -> "Works officially on this phone's GKI 2.0 kernel (${k?.kmi}). Runs inside the kernel, so it stays cleaner and easier to hide."
            k != null -> "Not officially supported here: KernelSU needs a GKI 2.0 kernel (5.10 or newer with an android KMI tag), and this phone reports ${k.shortLabel()}."
            else -> "Kernel version was not read yet. KernelSU officially needs a GKI 2.0 kernel (5.10 or newer)."
        }

        val magiskPart = probe.partitionFor(RootManager.MAGISK)
        val magiskSummary = "Works on almost any unlocked Android phone (GKI or older kernels). Patches the $magiskPart startup image using the official Magisk app."

        val apatchPart = probe.partitionFor(RootManager.APATCH)
        val apatchSupported = apatchKernelOk && apatchAbiOk
        val apatchCaveat = when {
            probe.isSamsung -> "APatch notes Samsung security protection support is still planned; test carefully or prefer Magisk."
            else -> "APatch asks you to pick a SuperKey password inside the app. Keep it safe — it controls full root access."
        }
        val apatchSummary = when {
            !apatchAbiOk -> "Not supported here: APatch only supports 64-bit ARM (arm64) phones, and this phone reports ${probe.cpuAbi}."
            k == null -> "Kernel version was not read yet. APatch supports 64-bit ARM phones with kernel 3.18 to 6.12 and always patches boot."
            !apatchKernelOk -> "Not supported here: APatch supports Android kernels 3.18 through 6.12, and this phone reports ${k.major}.${k.minor}.${k.patch}."
            else -> "Kernel-level root that works on both GKI and non-GKI 64-bit ARM phones (kernel ${k.major}.${k.minor}). Always patches boot."
        }

        val options = listOf(
            ManagerOption(RootManager.KERNELSU, ksuSupported, ksuPart, probe.canBootOnce(ksuPart), ksuSummary),
            ManagerOption(RootManager.MAGISK, true, magiskPart, probe.canBootOnce(magiskPart), magiskSummary),
            ManagerOption(RootManager.APATCH, apatchSupported, apatchPart, probe.canBootOnce(apatchPart), apatchSummary, apatchCaveat),
        )

        val installedSupported = probe.identity.rootManagers.firstOrNull {
            it == RootManager.MAGISK || it == RootManager.KERNELSU || it == RootManager.APATCH
        }
        val existingNote = when {
            probe.currentRootActive && installedSupported != null ->
                "This phone already has working root with ${installedSupported.label}. You can re-root, switch managers, or read the current stock image."
            probe.currentRootActive ->
                "This phone already answers to root (su)."
            installedSupported != null ->
                "${installedSupported.label} is already installed on this phone, so RootForge pre-selected it."
            else -> null
        }

        val picked = when {
            installedSupported != null && options.first { it.manager == installedSupported }.supported -> installedSupported
            isGki2 -> RootManager.KERNELSU
            else -> RootManager.MAGISK
        }
        val pickedOption = options.first { it.manager == picked }
        val reason = when {
            installedSupported == picked ->
                "${picked.label} is already installed on this phone and fits its ${pickedOption.partition} partition."
            picked == RootManager.KERNELSU ->
                "Picked KernelSU because this phone runs a GKI 2.0 kernel (${k?.kmi}), which KernelSU officially supports on ${pickedOption.partition}. Magisk is also a solid choice if you prefer it."
            else ->
                "Picked Magisk because it works across non-GKI and older kernels reliably on ${pickedOption.partition}." +
                    if (apatchSupported && !probe.isSamsung) " APatch is also available if you want kernel-level root on boot." else ""
        }

        return RootRecommendation(
            recommended = picked,
            partition = pickedOption.partition,
            canBootOnce = pickedOption.canBootOnce,
            reason = reason,
            options = options,
            existingRootNote = existingNote,
        )
    }
}

/** Saved metadata for one verified stock backup so One-Tap Undo can restore it safely. */
@Serializable
data class RootBackupRecord(
    val id: String,
    val createdAtIso: String,
    val serialMasked: String,
    val product: String? = null,
    val codename: String? = null,
    val slot: String? = null,
    val partition: String,
    val manager: String,
    val stockBackupFileName: String,
    val stockSha256: String,
    val patchedFileName: String? = null,
    val patchedSha256: String? = null,
) {
    fun matches(identity: TargetIdentity): Boolean {
        val recNames = listOfNotNull(product, codename).map { it.lowercase() }.toSet()
        val idNames = identity.names()
        if (recNames.isEmpty() || idNames.isEmpty()) return false
        if (recNames.intersect(idNames).isEmpty()) return false
        if (slot != null && identity.slot != null && slot != identity.slot) return false
        return true
    }
}

data class BackupVerification(
    val ok: Boolean,
    val message: String,
    val actualSha256: String? = null,
)

/**
 * Generates device-bound sidecar manifests ONLY for images that RootForge
 * itself backed up or pulled after patching. Never weakens FlashSafety for
 * any other file.
 */
object OneTapRootManifest {
    fun writeSidecar(
        library: Library,
        imageName: String,
        identity: TargetIdentity,
        sha256Hex: String,
    ): LibraryFile {
        if (identity.names().isEmpty()) {
            throw IOException("Cannot write a flash safety manifest because the phone's product/codename is unknown.")
        }
        val claim = ImageClaim(
            product = identity.product,
            codename = identity.codename,
            slot = identity.slot,
            fingerprint = null,
            sha256 = sha256Hex.lowercase(),
        )
        val sidecarName = "$imageName.manifest.json"
        val file = library.fileFor(sidecarName)
        file.writeText(FlashManifest.encode(claim))
        library.refresh()
        return LibraryFile(sidecarName, file)
    }
}

object OneTapRootBackupStore {
    const val INDEX_FILE = "one-tap-root-backups.json"
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val stampFmt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun list(library: Library): List<RootBackupRecord> {
        val f = library.get(INDEX_FILE)?.file ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(RootBackupRecord.serializer()), f.readText())
        }.getOrDefault(emptyList())
    }

    fun saveAll(library: Library, records: List<RootBackupRecord>) {
        val f = library.fileFor(INDEX_FILE)
        f.writeText(json.encodeToString(ListSerializer(RootBackupRecord.serializer()), records))
        library.refresh()
    }

    fun latestForDevice(library: Library, identity: TargetIdentity): RootBackupRecord? =
        list(library).lastOrNull { it.matches(identity) }

    fun createVerifiedBackup(
        library: Library,
        sourceImage: LibraryFile,
        identity: TargetIdentity,
        partition: String,
        manager: RootManager,
        serialMasked: String,
        now: Instant = Instant.now(),
    ): RootBackupRecord {
        val parsed = inspectBootImageFile(sourceImage.file)
        if (parsed is BootImageParser.Result.Invalid) {
            throw IOException("Selected stock image is not valid: ${parsed.reason}")
        }
        if (identity.names().isEmpty()) {
            throw IOException("Phone model/codename is unknown. Identify the phone before backing up.")
        }
        partitionImageMismatch(sourceImage.file, partition)?.let { throw IOException(it) }
        val sourceSha = FileDigest.sha256Hex(sourceImage.file)
        val tag = (identity.codename ?: identity.product ?: "phone").lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val slotPart = identity.slot?.let { "_$it" } ?: ""
        val stamp = stampFmt.format(now)
        val backupName = Library.sanitize("stock-$tag-$partition$slotPart-$stamp.img")

        val backupLibFile = sourceImage.file.inputStream().use { library.importStream(backupName, it) }
        val backupSha = FileDigest.sha256Hex(backupLibFile.file)
        if (backupSha != sourceSha) {
            backupLibFile.file.delete()
            library.refresh()
            throw IOException("Stock backup checksum check failed after copying. Nothing was flashed.")
        }

        OneTapRootManifest.writeSidecar(library, backupLibFile.name, identity, backupSha)

        val record = RootBackupRecord(
            id = "$tag-$stamp",
            createdAtIso = now.toString(),
            serialMasked = serialMasked,
            product = identity.product,
            codename = identity.codename,
            slot = identity.slot,
            partition = partition,
            manager = manager.name,
            stockBackupFileName = backupLibFile.name,
            stockSha256 = backupSha,
        )
        saveAll(library, list(library) + record)
        return record
    }

    fun attachPatched(
        library: Library,
        recordId: String,
        patchedFileName: String,
        patchedSha256: String,
    ): RootBackupRecord {
        val all = list(library)
        val idx = all.indexOfLast { it.id == recordId }
        if (idx < 0) throw IOException("Backup record $recordId not found.")
        val updated = all[idx].copy(patchedFileName = patchedFileName, patchedSha256 = patchedSha256)
        val next = all.toMutableList().also { it[idx] = updated }
        saveAll(library, next)
        return updated
    }

    fun verifyBackup(library: Library, record: RootBackupRecord): BackupVerification {
        val libFile = library.get(record.stockBackupFileName)
            ?: return BackupVerification(false, "Saved stock backup '${record.stockBackupFileName}' is missing from the library.")
        val actualSha = FileDigest.sha256Hex(libFile.file)
        val check = FileDigest.verify(record.stockSha256, actualSha)
        if (!check.ok) {
            return BackupVerification(false, "Saved stock backup '${record.stockBackupFileName}' failed SHA-256 check (file may be damaged).", actualSha)
        }
        val sidecar = FlashSafety.loadSidecar(library, libFile.name)
            ?: return BackupVerification(false, "Safety manifest for stock backup '${record.stockBackupFileName}' is missing.", actualSha)
        val claim = runCatching { FlashManifest.parse(sidecar) }.getOrNull()
            ?: return BackupVerification(false, "Safety manifest for stock backup '${record.stockBackupFileName}' is unreadable.", actualSha)
        if (claim.sha256?.lowercase() != actualSha.lowercase()) {
            return BackupVerification(false, "Stock backup manifest checksum does not match the backup file.", actualSha)
        }
        return BackupVerification(true, "Stock backup verified (SHA-256 matches).", actualSha)
    }
}

data class PreflightResult(
    val ok: Boolean,
    val blockers: List<String>,
    val warnings: List<String>,
)

object OneTapRootPreflight {
    const val MIN_BATTERY_PERCENT = 20
    const val WARN_BATTERY_PERCENT = 30

    fun check(
        probe: RootDeviceProbe,
        backup: RootBackupRecord?,
        backupVerification: BackupVerification?,
        patchedImage: LibraryFile?,
        patchedSafety: FlashSafetyResult?,
        partition: String,
    ): PreflightResult {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        when (probe.identity.bootloader) {
            BootloaderLock.UNLOCKED -> Unit
            BootloaderLock.LOCKED -> blockers += "This phone's bootloader is locked. One-tap root only works on a phone whose bootloader is already unlocked."
            BootloaderLock.UNKNOWN -> blockers += "RootForge could not confirm the bootloader is unlocked. Check the phone in fastboot mode first."
        }

        val pct = probe.batteryPercent
        val charging = probe.batteryCharging == true
        when {
            pct == null -> warnings += "Battery level could not be read. Make sure the phone has at least $MIN_BATTERY_PERCENT% battery before flashing."
            pct < MIN_BATTERY_PERCENT && !charging -> blockers += "Battery is too low ($pct%). Charge to at least $MIN_BATTERY_PERCENT% or plug in power before flashing."
            pct < WARN_BATTERY_PERCENT && !charging -> warnings += "Battery is at $pct% and not charging. Keeping the phone plugged in is safer."
        }

        if (backup == null) {
            blockers += "No verified stock backup is saved yet. Back up the original $partition image before flashing."
        } else if (backup.partition != partition) {
            blockers += "The saved backup is for ${backup.partition}, but this step would write $partition. Back up the original $partition image first."
        } else if (backupVerification == null || !backupVerification.ok) {
            blockers += backupVerification?.message ?: "Stock backup could not be verified."
        }

        if (patchedImage == null) {
            blockers += "No patched image is ready yet. Patch the stock image in the root app and pull it first."
        } else {
            val header = inspectBootImageFile(patchedImage.file)
            if (header is BootImageParser.Result.Invalid) {
                blockers += "Patched image is not a valid boot image: ${header.reason}"
            }
            partitionImageMismatch(patchedImage.file, partition)?.let { blockers += it }
            if (patchedSafety == null) {
                blockers += "Flash safety check has not run for ${patchedImage.name}."
            } else if (!patchedSafety.allowed) {
                blockers += patchedSafety.blockers
            }
        }

        return PreflightResult(blockers.isEmpty(), blockers, warnings)
    }
}

data class RootVerifyResult(
    val rooted: Boolean,
    val suOutput: String,
    val managerInstalled: Boolean,
    val summary: String,
)

/**
 * Transport seam so the exact same One-Tap Root engine runs on Desktop (host
 * adb/fastboot), Android (USB OTG / wireless ADB), and hermetic unit tests.
 */
interface OneTapRootBridge {
    suspend fun currentMode(): TargetMode?
    suspend fun readProbe(): RootDeviceProbe
    suspend fun readStockPartitionViaSu(partition: String, slotSuffix: String, saveAsName: String): LibraryFile
    suspend fun stageBootImage(image: LibraryFile)
    suspend fun launchManager(manager: RootManager)
    suspend fun findAndPullPatched(manager: RootManager): LibraryFile
    suspend fun rebootToBootloader()
    suspend fun waitForFastboot(timeoutMs: Long = 60_000): Boolean
    suspend fun fastbootGetvarAll(): Map<String, String>
    suspend fun fastbootFlash(partition: String, image: LibraryFile)
    suspend fun fastbootBoot(image: LibraryFile)
    suspend fun fastbootRebootSystem()
    suspend fun verifyRootStatus(manager: RootManager): RootVerifyResult
}

/** End-to-end One-Tap Root workflow with strict backup, manifest, and confirmation gates. */
class OneTapRootEngine(
    private val library: Library,
    private val approvals: ApprovalCenter,
    private val log: OutputLog,
    private val bridge: OneTapRootBridge,
    private val clock: () -> Instant = { Instant.now() },
) {
    suspend fun probe(): Triple<RootDeviceProbe, RootRecommendation, RootBackupRecord?> {
        val probe = bridge.readProbe()
        val rec = OneTapRootAdvisor.recommend(probe)
        val existingBackup = OneTapRootBackupStore.latestForDevice(library, probe.identity.toTargetIdentity())
        log.info("Checked phone: ${probe.identity.brand ?: ""} ${probe.identity.model ?: "unknown"} — recommended ${rec.recommended.label} on ${rec.partition}.")
        return Triple(probe, rec, existingBackup)
    }

    suspend fun readStockFromPhone(probe: RootDeviceProbe, partition: String): LibraryFile {
        if (!probe.currentRootActive) {
            throw IOException("Reading the stock image straight from the phone requires existing root access (su). Supply the stock image from an official factory/OTA package instead.")
        }
        val tag = (probe.identity.codename ?: probe.identity.product ?: "phone").lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val fileName = Library.sanitize("pulled-stock-$tag-$partition${probe.slotSuffix}.img")
        log.info("Reading $partition${probe.slotSuffix} from phone via su...")
        val pulled = bridge.readStockPartitionViaSu(partition, probe.slotSuffix, fileName)
        val parsed = inspectBootImageFile(pulled.file)
        if (parsed is BootImageParser.Result.Invalid) {
            pulled.file.delete()
            library.refresh()
            throw IOException("Pulled image did not look like a valid boot image: ${parsed.reason}")
        }
        partitionImageMismatch(pulled.file, partition)?.let {
            pulled.file.delete()
            library.refresh()
            throw IOException(it)
        }
        log.info("Saved stock image ${pulled.name} (${humanSize(pulled.size)}).")
        return pulled
    }

    suspend fun backupAndStage(
        probe: RootDeviceProbe,
        stockImage: LibraryFile,
        manager: RootManager,
        partition: String,
    ): RootBackupRecord {
        val record = OneTapRootBackupStore.createVerifiedBackup(
            library = library,
            sourceImage = stockImage,
            identity = probe.identity.toTargetIdentity(),
            partition = partition,
            manager = manager,
            serialMasked = probe.identity.maskedSerial,
            now = clock(),
        )
        log.info("Verified stock backup saved: ${record.stockBackupFileName} (SHA-256 ${record.stockSha256.take(16)}...).")
        bridge.stageBootImage(stockImage)
        runCatching { bridge.launchManager(manager) }
            .onFailure { log.warn("Could not open ${manager.label} automatically: ${it.message}. Open it on the phone to patch.") }
        return record
    }

    suspend fun pullAndVerifyPatched(
        probe: RootDeviceProbe,
        manager: RootManager,
        backup: RootBackupRecord,
    ): Pair<LibraryFile, RootBackupRecord> {
        val pulled = bridge.findAndPullPatched(manager)
        val parsed = inspectBootImageFile(pulled.file)
        if (parsed is BootImageParser.Result.Invalid) {
            throw IOException("Pulled file '${pulled.name}' is not a valid Android boot image: ${parsed.reason}")
        }
        partitionImageMismatch(pulled.file, backup.partition)?.let { throw IOException(it) }
        val sha = FileDigest.sha256Hex(pulled.file)
        OneTapRootManifest.writeSidecar(library, pulled.name, probe.identity.toTargetIdentity(), sha)
        val updated = OneTapRootBackupStore.attachPatched(library, backup.id, pulled.name, sha)
        log.info("Patched image ready: ${pulled.name} (SHA-256 ${sha.take(16)}...) with matching device safety manifest.")
        return pulled to updated
    }

    suspend fun bootOnceToTest(probe: RootDeviceProbe, patchedImage: LibraryFile, partition: String) {
        if (!probe.canBootOnce(partition)) {
            throw IOException("Boot once to test only works on the boot partition. $partition has no kernel, so it cannot be booted temporarily.")
        }
        val parsed = inspectBootImageFile(patchedImage.file)
        if (parsed is BootImageParser.Result.Invalid) {
            throw IOException("Cannot boot '${patchedImage.name}': ${parsed.reason}")
        }
        if (bridge.currentMode() == TargetMode.ADB) {
            log.info("Rebooting phone into fastboot mode for temporary boot test...")
            bridge.rebootToBootloader()
            if (!bridge.waitForFastboot()) {
                throw IOException("Phone did not show up in fastboot mode in time. Put it in fastboot mode and try again.")
            }
        }
        bridge.fastbootBoot(patchedImage)
        log.info("Sent ${patchedImage.name} to boot once. Nothing was permanently written; a normal reboot returns to stock.")
    }

    suspend fun flashOneTap(
        probe: RootDeviceProbe,
        backup: RootBackupRecord,
        patchedImage: LibraryFile,
        partition: String,
        manager: RootManager,
        source: String = "RootForge One-Tap Root",
    ) {
        val backupCheck = OneTapRootBackupStore.verifyBackup(library, backup)
        val safety = FlashSafety.evaluateLibrary(library, patchedImage, probe.identity.toTargetIdentity())
        val preflight = OneTapRootPreflight.check(probe, backup, backupCheck, patchedImage, safety, partition)
        if (!preflight.ok) {
            preflight.blockers.forEach { log.error("Blocked: $it") }
            throw IOException("Cannot root yet: " + preflight.blockers.joinToString(" "))
        }

        val batteryLine = probe.batteryPercent?.let {
            "$it%" + if (probe.batteryCharging == true) " (charging)" else ""
        } ?: "unknown"
        val confirmLines = buildList {
            add("This will write a patched $partition image to your phone to install ${manager.label} root.")
            add("Only works on a phone whose bootloader is ALREADY unlocked.")
            add("Phone: ${probe.identity.brand ?: ""} ${probe.identity.model ?: probe.identity.codename ?: "unknown"} (slot ${probe.identity.slot ?: "single"})")
            add("Partition: $partition")
            add("Battery: $batteryLine")
            add("Patched image: ${patchedImage.name} (SHA-256 ${safety.sha256.take(16)}...)")
            add("Verified original backup: ${backup.stockBackupFileName} (SHA-256 ${backup.stockSha256.take(16)}...)")
            add("If anything goes wrong, use One-Tap Undo to put back the saved original image.")
            preflight.warnings.forEach { add("Note: $it") }
        }
        val approved = approvals.request(
            title = "Root phone with ${manager.label}",
            lines = confirmLines,
            source = source,
            phrase = "ROOT $partition",
        )
        if (!approved) throw IOException("Rooting was cancelled; nothing was written.")

        if (bridge.currentMode() == TargetMode.ADB) {
            log.info("Rebooting phone to fastboot mode...")
            bridge.rebootToBootloader()
            if (!bridge.waitForFastboot()) {
                throw IOException("Phone did not show up in fastboot mode in time. Nothing was written.")
            }
        }

        val vars = bridge.fastbootGetvarAll()
        val liveIdentity = TargetIdentity.merge(TargetIdentity.fromFastboot(vars), probe.identity.toTargetIdentity())
        val liveSafety = FlashSafety.evaluateLibrary(library, patchedImage, liveIdentity)
        FlashSafety.refuse(log, liveSafety)

        val head = readFilePrefix(patchedImage.file, 4096)
        val plan = FlashPlanner.plan(
            partition = partition,
            slot = vars["current-slot"] ?: probe.identity.slot,
            imageName = patchedImage.name,
            imageSize = patchedImage.size,
            imageHead = head,
            maxDownload = FlashPlanner.parseNumber(vars["max-download-size"]),
            deviceUnlocked = vars["unlocked"]?.let { it.equals("yes", true) || it.equals("true", true) },
        )
        if (!plan.allowed) {
            plan.blockers.forEach { log.error("Refused: $it") }
            throw IOException("Refused: " + plan.blockers.first())
        }

        if (backup.partition != partition) {
            throw IOException("Refused: the saved backup is for ${backup.partition}, but this flash would write $partition.")
        }
        partitionImageMismatch(patchedImage.file, partition)?.let { throw IOException("Refused: $it") }

        // Re-verify backup right before writing so we never flash without a live verified backup.
        val finalBackupCheck = OneTapRootBackupStore.verifyBackup(library, backup)
        if (!finalBackupCheck.ok) {
            throw IOException("Refused: ${finalBackupCheck.message}")
        }
        val backupFile = library.get(backup.stockBackupFileName)
            ?: throw IOException("Refused: saved stock backup '${backup.stockBackupFileName}' is missing.")
        partitionImageMismatch(backupFile.file, backup.partition)?.let { throw IOException("Refused: $it") }

        bridge.fastbootFlash(partition, patchedImage)
        log.info("Flashed ${patchedImage.name} to $partition. Rebooting phone to Android...")
        bridge.fastbootRebootSystem()
    }

    suspend fun verifyRoot(manager: RootManager): RootVerifyResult {
        val result = bridge.verifyRootStatus(manager)
        if (result.rooted) log.info(result.summary) else log.warn(result.summary)
        return result
    }

    suspend fun undoOneTap(
        probe: RootDeviceProbe?,
        backup: RootBackupRecord,
        source: String = "RootForge One-Tap Undo",
    ) {
        val verification = OneTapRootBackupStore.verifyBackup(library, backup)
        if (!verification.ok) {
            log.error("Undo refused: ${verification.message}")
            throw IOException("Cannot undo safely: ${verification.message}")
        }
        val backupFile = library.get(backup.stockBackupFileName)
            ?: throw IOException("Saved stock backup '${backup.stockBackupFileName}' is missing.")
        partitionImageMismatch(backupFile.file, backup.partition)?.let {
            log.error("Undo refused: $it")
            throw IOException("Cannot undo safely: $it")
        }

        val approved = approvals.request(
            title = "Undo root and restore original ${backup.partition}",
            lines = listOf(
                "This will flash your saved original ${backup.partition} image back to the phone.",
                "Backup file: ${backup.stockBackupFileName}",
                "Verified SHA-256: ${backup.stockSha256}",
                "Saved for: ${backup.codename ?: backup.product ?: "unknown"} (slot ${backup.slot ?: "single"})",
                "After flashing, the phone will reboot back into Android without root.",
            ),
            source = source,
            phrase = "UNDO ${backup.partition}",
        )
        if (!approved) throw IOException("Undo was cancelled; nothing was written.")

        if (bridge.currentMode() == TargetMode.ADB) {
            log.info("Rebooting phone to fastboot mode to restore original ${backup.partition}...")
            bridge.rebootToBootloader()
            if (!bridge.waitForFastboot()) {
                throw IOException("Phone did not show up in fastboot mode in time. Nothing was written.")
            }
        }

        val vars = bridge.fastbootGetvarAll()
        val fallbackId = probe?.identity?.toTargetIdentity()
            ?: TargetIdentity(product = backup.product, codename = backup.codename, slot = backup.slot)
        val liveIdentity = TargetIdentity.merge(TargetIdentity.fromFastboot(vars), fallbackId)
        val liveSafety = FlashSafety.evaluateLibrary(library, backupFile, liveIdentity)
        FlashSafety.refuse(log, liveSafety)

        val head = readFilePrefix(backupFile.file, 4096)
        val plan = FlashPlanner.plan(
            partition = backup.partition,
            slot = vars["current-slot"] ?: backup.slot,
            imageName = backupFile.name,
            imageSize = backupFile.size,
            imageHead = head,
            maxDownload = FlashPlanner.parseNumber(vars["max-download-size"]),
            deviceUnlocked = vars["unlocked"]?.let { it.equals("yes", true) || it.equals("true", true) },
        )
        if (!plan.allowed) {
            plan.blockers.forEach { log.error("Refused: $it") }
            throw IOException("Refused: " + plan.blockers.first())
        }

        bridge.fastbootFlash(backup.partition, backupFile)
        log.info("Restored original ${backup.partition} from ${backupFile.name}. Rebooting phone to Android...")
        bridge.fastbootRebootSystem()
    }
}

/**
 * A stock dump is finished only when the shell reported exit 0. A missing
 * status means the ADB stream closed first (su killed, cable drop) and the
 * file on the phone may be a partial copy.
 */
fun stockDumpFinished(exitCode: Int?): Boolean = exitCode == 0

/**
 * The pulled stock image must be exactly the partition size. A dump can
 * lose only the padding or AVB footer and still cover the header payload,
 * and One-Tap Undo would write that short file back.
 */
fun stockBackupSizeMismatch(pulledBytes: Long, partitionBytes: Long?): String? {
    if (partitionBytes == null || partitionBytes <= 0L) {
        return "Could not read the partition size. The incomplete copy was discarded."
    }
    if (pulledBytes != partitionBytes) {
        return "The pulled stock image is $pulledBytes bytes; the partition is $partitionBytes bytes. " +
            "The incomplete copy was discarded."
    }
    return null
}

/** First whole number in [output], or null when the size could not be read. */
fun parsePartitionBytes(output: String): Long? =
    output.trim().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.toLongOrNull()
        ?.takeIf { it > 0L }

/**
 * init_boot holds the ramdisk and has kernel size 0. boot holds the kernel.
 * Writing one onto the other partition can leave the phone unable to start,
 * and One-Tap Undo would restore the wrong file.
 */
fun partitionImageMismatch(file: File, partition: String): String? {
    if (partition != "boot" && partition != "init_boot") {
        return "One-Tap Root only writes boot or init_boot, not '$partition'."
    }
    val parsed = inspectBootImageFile(file)
    if (parsed is BootImageParser.Result.Invalid) return parsed.reason
    val kernel = (parsed as BootImageParser.Result.Ok).info.kernelSize
    return when (partition) {
        "boot" -> if (kernel <= 0L) {
            "This file has no kernel, so it is not a boot image. Use the phone's boot.img for the boot partition."
        } else {
            null
        }
        else -> if (kernel != 0L) {
            "This file contains a kernel, so it is not an init_boot image. Use the phone's init_boot.img for the init_boot partition."
        } else {
            null
        }
    }
}

fun inspectBootImageFile(file: File): BootImageParser.Result {
    val size = file.length()
    if (size < 1648) return BootImageParser.Result.Invalid("File is too small to be an Android boot image.")
    val head = readFilePrefix(file, 4096)
    val tailSize = minOf(size, 65536L).toInt()
    val tail = ByteArray(tailSize)
    RandomAccessFile(file, "r").use { raf ->
        raf.seek(size - tailSize)
        raf.readFully(tail)
    }
    return BootImageParser.parse(head, tail, size)
}

private fun readFilePrefix(file: File, maxBytes: Int): ByteArray {
    val len = minOf(file.length(), maxBytes.toLong()).toInt()
    val out = ByteArray(len)
    file.inputStream().use { inp ->
        var off = 0
        while (off < len) {
            val n = inp.read(out, off, len - off)
            if (n < 0) break
            off += n
        }
    }
    return out
}
