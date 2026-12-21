// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.factory

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.FileDigest
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.core.humanSize
import ai.rootforge.os.fastboot.FlashManifest
import ai.rootforge.os.fastboot.FlashPlanner
import ai.rootforge.os.fastboot.ImageClaim
import ai.rootforge.os.fastboot.TargetIdentity
import ai.rootforge.os.root.PixelFirmwareHelper
import ai.rootforge.os.usb.TargetMode
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Keep the phone's data, or erase everything (factory reset). */
enum class FactoryDataMode(val label: String, val plain: String) {
    KEEP_DATA(
        "Keep my data (update)",
        "Installs the official system over the current one and keeps your photos, apps and files. " +
            "Best when the phone already runs the same or an older official version.",
    ),
    WIPE_DATA(
        "Erase everything & factory reset",
        "Installs the official system and ERASES everything on the phone: all photos, apps, accounts and files. " +
            "Use this when the phone will not start with its current data, for example after using a custom system.",
    ),
}

enum class FactoryComponentKind(val label: String) {
    BOOTLOADER("Bootloader (the phone's startup program)"),
    RADIO("Radio (the phone's mobile network software)"),
    IMAGE_ZIP("System update zip (everything else)"),
}

/** One file taken out of the verified factory image, with the safety file RootForge wrote for it. */
data class FactoryComponent(
    val kind: FactoryComponentKind,
    val originalName: String,
    /** Copy in the library root (listed by the file pickers). */
    val libraryName: String,
    val file: File,
    val sha256: String,
    val manifestName: String,
)

/** One thing the system update zip asks fastboot to do. */
sealed class UpdateStep {
    abstract val onlyWhenWiping: Boolean

    data class Flash(
        val partition: String,
        val imageName: String,
        val otherSlot: Boolean = false,
        override val onlyWhenWiping: Boolean = false,
    ) : UpdateStep()

    data class Reboot(val target: String, override val onlyWhenWiping: Boolean = false) : UpdateStep()
    data class UpdateSuper(override val onlyWhenWiping: Boolean = false) : UpdateStep()
    data class Erase(val partition: String, override val onlyWhenWiping: Boolean = false) : UpdateStep()

    fun describe(): String = when (this) {
        is Flash -> "fastboot flash $partition" + (if (otherSlot) " (other boot copy)" else "") + " $imageName"
        is Reboot -> when (target) {
            "" -> "fastboot reboot"
            "fastboot" -> "fastboot reboot fastboot (switch to the phone's own update mode, fastbootd)"
            else -> "fastboot reboot $target"
        }
        is UpdateSuper -> "update-super with super_empty.img (reset the layout of the big shared system area)"
        is Erase -> "fastboot erase $partition"
    }.let { if (onlyWhenWiping) "$it (only when erasing)" else it }
}

/** A factory image that passed the SHA-256 check and was unpacked safely. */
data class PreparedFactoryImage(
    val codename: String,
    val buildId: String,
    val factorySha256: String,
    val folder: File,
    val bootloader: FactoryComponent?,
    val radio: FactoryComponent?,
    val imageZip: FactoryComponent,
    /** What the inside of the system update zip asks for, step by step (for the preview). */
    val updateSteps: List<UpdateStep>,
    val warnings: List<String>,
) {
    val modelName: String get() = PixelFirmwareHelper.modelFor(codename)?.marketingName ?: codename
    val components: List<FactoryComponent> get() = listOfNotNull(bootloader, radio) + imageZip
}

sealed class FactoryPrepareResult {
    data class Ok(val image: PreparedFactoryImage) : FactoryPrepareResult()
    data class Failed(val reason: String) : FactoryPrepareResult()
}

/** What RootForge read about the phone. Read-only. */
data class FactoryPhoneCheck(
    val mode: TargetMode?,
    val inFastboot: Boolean,
    val product: String?,
    val unlocked: Boolean?,
    val batteryPercent: Int?,
    val currentSlot: String?,
    val userspaceFastboot: Boolean,
    val serial: String?,
    val maxDownload: Long?,
    val blockers: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val ready: Boolean get() = blockers.isEmpty()
    val factoryImagesUrl: String get() = PixelFirmwareHelper.factoryImagesUrl(product)
    val modelName: String? get() = product?.let { PixelFirmwareHelper.modelFor(it)?.marketingName }
}

data class FactoryPlanStep(
    val number: Int,
    val title: String,
    val commands: List<String>,
    val detail: String,
)

data class FactoryFlashPlan(
    val mode: FactoryDataMode,
    val codename: String,
    val steps: List<FactoryPlanStep>,
    val lines: List<String>,
    val blockers: List<String>,
    val warnings: List<String>,
    val confirmationPhrase: String,
) {
    val allowed: Boolean get() = blockers.isEmpty()
}

sealed class FactoryFlashOutcome {
    data class Done(val message: String, val stepsRun: Int) : FactoryFlashOutcome()
    /** Nothing was written (refused or cancelled before the first write). */
    data class Refused(val reason: String) : FactoryFlashOutcome()
    /** Stopped part-way. [state] says what the phone is doing now. */
    data class Stopped(val stepNumber: Int, val stepTitle: String, val reason: String, val state: String) : FactoryFlashOutcome()
}

/** Transport seam: desktop (host fastboot), Android phone app (USB fastboot), and tests. */
interface FactoryFlashBridge {
    suspend fun connectedMode(): TargetMode?
    suspend fun fastbootGetvarAll(): Map<String, String>
    suspend fun flashPartition(partition: String, image: File)
    suspend fun erasePartition(partition: String)
    /** Sends [image] and runs the raw fastboot command, for example "update-super:super". */
    suspend fun downloadAndCommand(image: File, command: String)
    suspend fun rebootBootloader()
    suspend fun rebootFastbootd()
    suspend fun rebootSystem()
    /** Waits until the phone answers in fastboot again (bootloader or fastbootd). */
    suspend fun waitForFastboot(timeoutMs: Long = 90_000): Boolean
    /** True when this client has Google's own fastboot tool, which runs "fastboot update" itself. */
    val hasHostFastbootUpdate: Boolean
    suspend fun hostFastbootUpdate(imageZip: File, wipe: Boolean, onLine: (String) -> Unit)
    /** Largest piece the phone app can send in one go, or null when the host tool splits large files itself. */
    val singleDownloadLimit: Long?
}

/**
 * Full factory image flashing for Google Pixel phones, with an automatic safety manifest.
 *
 * Nothing is unpacked until the outer factory zip matches the SHA-256 Google prints next to the
 * download. Files taken out of a verified zip get a safety manifest (<file>.manifest.json) that
 * names the exact model and the file's own SHA-256, so the normal flash safety check
 * ([ai.rootforge.os.fastboot.FlashSafety]) accepts them for that phone and still refuses
 * anything else. Before writing, the phone must be in fastboot, report exactly the same model,
 * and have an unlocked bootloader.
 */
object FactoryImageFlash {
    const val FOLDER_NAME = "factory-flash"
    const val MIN_BATTERY_PERCENT = 20
    const val WARN_BATTERY_PERCENT = 30
    const val MAX_COMPONENT_BYTES = 1024L * 1024 * 1024
    const val MAX_SUPER_EMPTY_BYTES = 16L * 1024 * 1024
    const val RESCUE_TIP =
        "If the phone does not start, open Bootloop rescue: it can put back a saved startup file or switch to the other boot copy. " +
            "You can also run this factory image flash again."

    private val NESTED_RE = Regex("^image-([a-z0-9_]+)-(.+)\\.zip$", RegexOption.IGNORE_CASE)
    private val BOOTLOADER_RE = Regex("^bootloader-([a-z0-9_]+)-(.+)\\.img$", RegexOption.IGNORE_CASE)
    private val RADIO_RE = Regex("^radio-([a-z0-9_]+)-(.+)\\.img$", RegexOption.IGNORE_CASE)
    private val OTA_MARKERS = setOf("payload.bin", "payload_properties.txt")
    private val PARTITION_RE = Regex("[A-Za-z0-9_.-]{1,40}")

    fun confirmationPhrase(mode: FactoryDataMode, codename: String): String = when (mode) {
        FactoryDataMode.KEEP_DATA -> "FLASH FACTORY $codename"
        FactoryDataMode.WIPE_DATA -> "WIPE FACTORY $codename"
    }

    /** Exact match only (capital letters and single spaces matter). */
    fun confirmationMatches(mode: FactoryDataMode, codename: String, typed: String): Boolean =
        typed == confirmationPhrase(mode, codename)

    private fun baseName(entry: String): String = entry.substringAfterLast('/')

    private fun openZip(file: File, label: String): ZipFile =
        try {
            ZipFile(file)
        } catch (e: ZipException) {
            throw IOException("The $label is not a readable zip file. It may be damaged or incomplete (${e.message}).")
        }

    private fun checkEntries(zip: ZipFile, label: String) {
        var count = 0
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            count++
            if (count > PixelFirmwareHelper.MAX_ENTRIES) {
                throw IOException("The $label has too many files inside (more than ${PixelFirmwareHelper.MAX_ENTRIES}). It does not look like an official Pixel factory image.")
            }
            if (PixelFirmwareHelper.isUnsafeEntryName(e.name)) {
                throw IOException("The $label contains an unsafe file path (\"${e.name.take(80)}\"). Refusing to open it.")
            }
        }
    }

    private fun copyLimited(input: InputStream, target: File, limit: Long, label: String): Long {
        var total = 0L
        target.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) throw IOException("The $label is larger than expected (over ${humanSize(limit)}). Refusing to unpack it.")
                out.write(buf, 0, n)
            }
        }
        return total
    }

    private fun safeChild(dir: File, name: String): File {
        val f = File(dir, name)
        if (f.canonicalFile.parentFile != dir.canonicalFile) throw IOException("Unsafe output path refused.")
        return f
    }

    private class OuterContents(
        val codename: String,
        val buildId: String,
        val nested: String,
        val bootloader: String?,
        val radio: String?,
    )

    private fun readOuter(zip: File): OuterContents = openZip(zip, "factory image").use { z ->
        checkEntries(z, "factory image")
        val entries = z.entries().asSequence().filter { !it.isDirectory }.toList()
        val names = entries.map { baseName(it.name).lowercase() }
        if (names.any { it in OTA_MARKERS }) {
            throw IOException(
                "This is a full OTA update zip (it holds payload.bin), not a factory image. " +
                    "Download the factory image instead: its name ends in -factory-<code>.zip.",
            )
        }
        val nested = entries.filter { NESTED_RE.matches(baseName(it.name)) }
        if (nested.isEmpty()) {
            throw IOException(
                "No image-<model>-<build>.zip was found inside. Pick the official Pixel factory image zip from Google " +
                    "(its name ends in -factory-<code>.zip).",
            )
        }
        if (nested.size > 1) throw IOException("More than one image zip was found inside. This does not look like an official Pixel factory image.")
        val m = NESTED_RE.matchEntire(baseName(nested.single().name))!!
        val codename = m.groupValues[1].lowercase()
        val build = m.groupValues[2].lowercase()
        if (nested.single().size > PixelFirmwareHelper.MAX_NESTED_ZIP_BYTES) throw IOException("The image zip inside is too large. Refusing to unpack it.")
        fun pick(re: Regex, label: String): String? {
            val found = entries.filter { re.matches(baseName(it.name)) }
            if (found.size > 1) throw IOException("More than one $label file was found inside. This does not look like an official Pixel factory image.")
            val e = found.singleOrNull() ?: return null
            val c = re.matchEntire(baseName(e.name))!!.groupValues[1].lowercase()
            if (c != codename) {
                throw IOException("The $label file is for '$c' but the image zip is for '$codename'. This factory image looks mixed up; download it again from Google.")
            }
            if (e.size > MAX_COMPONENT_BYTES) throw IOException("The $label file is too large. Refusing to unpack it.")
            return e.name
        }
        OuterContents(codename, build, nested.single().name, pick(BOOTLOADER_RE, "bootloader"), pick(RADIO_RE, "radio"))
    }

    /** Looks inside a factory zip without extracting anything. Fails for OTA zips and unsafe paths. */
    fun inspect(zip: File): Result<Pair<String, String>> = runCatching { readOuter(zip).let { it.codename to it.buildId } }

    /**
     * Checks [factoryZip] against the SHA-256 pasted from Google's page, unpacks the bootloader,
     * radio (if present) and the system update zip safely, and writes a safety manifest for each.
     * Writes only into [libraryDir]. Nothing is sent to the phone.
     */
    fun prepare(factoryZip: File, pastedSha256: String, libraryDir: File, expectedCodename: String? = null): FactoryPrepareResult {
        val check = PixelFirmwareHelper.verifyFactoryZip(factoryZip, pastedSha256)
        if (!check.ok) return FactoryPrepareResult.Failed(check.message)
        var outDir: File? = null
        val written = mutableListOf<File>()
        val library = Library(libraryDir)
        try {
            val outer = readOuter(factoryZip)
            val want = expectedCodename?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (want != null && want != outer.codename) {
                throw IOException(
                    "This factory image is for '${outer.codename}' (${PixelFirmwareHelper.modelFor(outer.codename)?.marketingName ?: "unknown model"}), " +
                        "but the phone in fastboot reports '$want'. Download the factory image for your own phone.",
                )
            }
            val warnings = mutableListOf<String>()
            if (PixelFirmwareHelper.modelFor(outer.codename) == null) {
                warnings += "RootForge does not know the model name '${outer.codename}'. It will still insist the phone reports exactly this name."
            }
            val folderName = Library.sanitize("${outer.codename}-${outer.buildId}".lowercase())
            val root = File(libraryDir, FOLDER_NAME).apply { mkdirs() }
            val dir = File(root, folderName)
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs()) throw IOException("Could not create the output folder.")
            outDir = dir
            val prefix = "factory-${outer.codename}-${outer.buildId}"

            fun take(entryName: String, kind: FactoryComponentKind, suffix: String, limit: Long): FactoryComponent {
                val original = baseName(entryName)
                val target = safeChild(dir, original)
                openZip(factoryZip, "factory image").use { z ->
                    val e = z.getEntry(entryName) ?: throw IOException("$original could not be read.")
                    z.getInputStream(e).use { copyLimited(it, target, limit, original) }
                }
                written += target
                val sha = FileDigest.sha256Hex(target)
                safeChild(dir, "$original.sha256").writeText("$sha  $original\n")
                val libName = Library.sanitize("$prefix-$suffix".lowercase())
                val libFile = target.inputStream().use { library.importStream(libName, it) }
                written += libFile.file
                if (FileDigest.sha256Hex(libFile.file) != sha) throw IOException("The copy of $original did not match its fingerprint. Nothing was kept.")
                val manifest = ImageClaim(product = outer.codename, codename = outer.codename, slot = "*", sha256 = sha)
                val manifestName = "$libName.manifest.json"
                val text = FlashManifest.encode(manifest) + "\n"
                library.fileFor(manifestName).writeText(text)
                written += library.fileFor(manifestName)
                safeChild(dir, "$original.manifest.json").writeText(text)
                return FactoryComponent(kind, original, libName, libFile.file, sha, manifestName)
            }

            val bootloader = outer.bootloader?.let { take(it, FactoryComponentKind.BOOTLOADER, "bootloader.img", MAX_COMPONENT_BYTES) }
            val radio = outer.radio?.let { take(it, FactoryComponentKind.RADIO, "radio.img", MAX_COMPONENT_BYTES) }
            val image = take(outer.nested, FactoryComponentKind.IMAGE_ZIP, "image.zip", PixelFirmwareHelper.MAX_NESTED_ZIP_BYTES)
            if (bootloader == null) warnings += "This factory image has no bootloader file, so the bootloader step is skipped."

            val inner = readInner(image.file)
            library.refresh()
            return FactoryPrepareResult.Ok(
                PreparedFactoryImage(
                    codename = outer.codename,
                    buildId = outer.buildId,
                    factorySha256 = check.actual,
                    folder = dir,
                    bootloader = bootloader,
                    radio = radio,
                    imageZip = image,
                    updateSteps = inner.first,
                    warnings = warnings + inner.second,
                ),
            )
        } catch (e: Exception) {
            outDir?.deleteRecursively()
            written.forEach { it.delete() }
            library.refresh()
            return FactoryPrepareResult.Failed(e.message ?: "Could not read the factory image.")
        }
    }

    private fun readEntryText(zip: ZipFile, name: String): String? {
        val e = zip.entries().asSequence().firstOrNull { !it.isDirectory && baseName(it.name).equals(name, true) } ?: return null
        if (e.size > 1L * 1024 * 1024) throw IOException("$name inside the system update zip is too large.")
        return zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** Reads the system update zip: its own step list (fastboot-info.txt) or the usual default order. */
    private fun readInner(imageZip: File): Pair<List<UpdateStep>, List<String>> =
        openZip(imageZip, "system update zip").use { z ->
            checkEntries(z, "system update zip")
            val names = z.entries().asSequence().filter { !it.isDirectory }.map { baseName(it.name) }.toSet()
            val warnings = mutableListOf<String>()
            if (readEntryText(z, "android-info.txt") == null) warnings += "The system update zip has no android-info.txt model check."
            val info = readEntryText(z, "fastboot-info.txt")
            val steps = if (info != null) parseFastbootInfo(info) else defaultSteps(names)
            for (s in steps) {
                if (s is UpdateStep.Flash && s.imageName !in names) {
                    throw IOException("The system update zip asks to write ${s.partition} from ${s.imageName}, but that file is not inside it.")
                }
            }
            if (steps.none { it is UpdateStep.Flash }) throw IOException("The system update zip does not list anything to write.")
            steps to warnings
        }

    /** Parses Google's fastboot-info.txt, the step list inside newer system update zips. */
    fun parseFastbootInfo(text: String): List<UpdateStep> {
        val out = mutableListOf<UpdateStep>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            var parts = line.split(Regex("\\s+"))
            if (parts[0] == "version") {
                val v = parts.getOrNull(1)?.toIntOrNull()
                if (v == null || v > 1) throw IOException("The system update zip needs a newer fastboot step list (\"${line.take(40)}\"). Use the PC app with an updated Google fastboot tool.")
                continue
            }
            var ifWipe = false
            if (parts[0] == "if-wipe") {
                ifWipe = true
                parts = parts.drop(1)
            }
            out += when (parts.getOrNull(0)) {
                "flash" -> {
                    val rest = parts.drop(1)
                    val flags = rest.filter { it.startsWith("--") }
                    flags.firstOrNull { it != "--slot-other" && it != "--apply-vbmeta" }?.let {
                        throw IOException("The system update zip uses a flash option RootForge does not know ($it).")
                    }
                    val args = rest.filter { !it.startsWith("--") }
                    val part = args.getOrNull(0) ?: throw IOException("A flash line in fastboot-info.txt names no partition.")
                    if (!PARTITION_RE.matches(part)) throw IOException("'$part' is not a plausible partition name.")
                    val img = args.getOrNull(1) ?: "$part.img"
                    if (img.contains('/') || img.contains('\\')) throw IOException("Unsafe image name in fastboot-info.txt.")
                    UpdateStep.Flash(part, img, otherSlot = "--slot-other" in flags, onlyWhenWiping = ifWipe)
                }
                "reboot" -> UpdateStep.Reboot(parts.getOrNull(1) ?: "", onlyWhenWiping = ifWipe)
                "update-super" -> UpdateStep.UpdateSuper(onlyWhenWiping = ifWipe)
                "erase" -> {
                    val p = parts.getOrNull(1) ?: throw IOException("An erase line in fastboot-info.txt names no partition.")
                    if (!PARTITION_RE.matches(p)) throw IOException("'$p' is not a plausible partition name.")
                    UpdateStep.Erase(p, onlyWhenWiping = ifWipe)
                }
                else -> throw IOException("The system update zip uses a step RootForge does not know (\"${line.take(60)}\").")
            }
        }
        return out
    }

    private val DEFAULT_BOOT_CRITICAL = listOf(
        "boot", "init_boot", "vendor_boot", "vendor_kernel_boot", "dtbo", "recovery", "pvmfw", "vbmeta", "vbmeta_system", "vbmeta_vendor",
    )
    private val DEFAULT_OS = listOf("system", "system_ext", "system_dlkm", "product", "vendor", "vendor_dlkm", "odm", "odm_dlkm")

    private fun defaultSteps(names: Set<String>): List<UpdateStep> {
        val out = mutableListOf<UpdateStep>()
        DEFAULT_BOOT_CRITICAL.filter { "$it.img" in names }.forEach { out += UpdateStep.Flash(it, "$it.img") }
        if ("super.img" in names) {
            out += UpdateStep.Flash("super", "super.img")
        } else if (DEFAULT_OS.any { "$it.img" in names }) {
            out += UpdateStep.Reboot("fastboot")
            if ("super_empty.img" in names) out += UpdateStep.UpdateSuper()
            DEFAULT_OS.filter { "$it.img" in names }.forEach { out += UpdateStep.Flash(it, "$it.img") }
        }
        return out
    }

    /** Steps of the update for [mode]: in wipe mode the data partitions are erased first, like "fastboot -w". */
    fun stepsFor(image: PreparedFactoryImage, mode: FactoryDataMode): List<UpdateStep> {
        val steps = image.updateSteps.filter { !it.onlyWhenWiping || mode == FactoryDataMode.WIPE_DATA }
        return if (mode == FactoryDataMode.WIPE_DATA) listOf("userdata", "cache", "metadata").map { UpdateStep.Erase(it) } + steps else steps
    }

    private fun unlockedOf(vars: Map<String, String>): Boolean? = vars["unlocked"]?.let {
        when (it.trim().lowercase()) {
            "yes", "true" -> true
            "no", "false" -> false
            else -> null
        }
    }

    private fun batteryOf(vars: Map<String, String>): Int? =
        listOf("battery-soc-ok", "battery-soc", "battery-level").firstNotNullOfOrNull { k ->
            vars[k]?.trim()?.removeSuffix("%")?.substringBefore('.')?.toIntOrNull()?.takeIf { it in 0..100 }
        }

    /** Turns fastboot readings into a phone check. Read-only. */
    fun phoneCheck(mode: TargetMode?, vars: Map<String, String>): FactoryPhoneCheck {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val inFastboot = mode == TargetMode.FASTBOOT
        val product = TargetIdentity.clean(vars["product"])?.lowercase()
        val unlocked = unlockedOf(vars)
        val battery = batteryOf(vars)
        if (!inFastboot) {
            blockers += when (mode) {
                null -> "No phone found. Plug the phone in with a USB cable."
                else -> "The phone is connected in ${mode.label} mode, not fastboot. Restart it into fastboot (bootloader) mode first."
            }
        } else {
            if (product == null) {
                blockers += "The phone did not report its model name (fastboot product). RootForge cannot confirm the factory image is for this phone."
            }
            when (unlocked) {
                true -> Unit
                false -> blockers += "The bootloader (the phone's startup lock) is locked. Factory images can only be written when it is unlocked. RootForge never bypasses a lock."
                null -> blockers += "RootForge could not tell whether the bootloader is unlocked, so it will not write anything."
            }
            if (battery != null && battery < MIN_BATTERY_PERCENT) {
                blockers += "Battery is too low ($battery%). Charge to at least $MIN_BATTERY_PERCENT% before flashing."
            } else if (battery != null && battery < WARN_BATTERY_PERCENT) {
                warnings += "Battery is at $battery%. Keep the phone plugged in."
            } else if (battery == null) {
                warnings += "Battery level could not be read in fastboot. Make sure the phone has at least $MIN_BATTERY_PERCENT% battery."
            }
        }
        return FactoryPhoneCheck(
            mode = mode,
            inFastboot = inFastboot,
            product = product,
            unlocked = unlocked,
            batteryPercent = battery,
            currentSlot = TargetIdentity.normalizeSlot(vars["current-slot"]),
            userspaceFastboot = vars["is-userspace"]?.trim()?.equals("yes", true) == true,
            serial = TargetIdentity.clean(vars["serialno"]),
            maxDownload = FlashPlanner.parseNumber(vars["max-download-size"]),
            blockers = blockers,
            warnings = warnings,
        )
    }

    /** Builds the numbered plan shown before anything runs. */
    fun plan(image: PreparedFactoryImage, phone: FactoryPhoneCheck?, mode: FactoryDataMode, hostUpdate: Boolean): FactoryFlashPlan {
        val blockers = mutableListOf<String>()
        val warnings = image.warnings.toMutableList()
        if (phone == null) {
            blockers += "Check the phone first."
        } else {
            blockers += phone.blockers
            warnings += phone.warnings
            if (phone.inFastboot && phone.product != null && phone.product != image.codename) {
                blockers += "The factory image is for '${image.codename}' but the phone reports '${phone.product}'. Nothing will be written."
            }
        }
        val steps = mutableListOf<FactoryPlanStep>()
        var n = 1
        image.bootloader?.let {
            steps += FactoryPlanStep(
                n++, "Write the bootloader",
                listOf("fastboot flash bootloader ${it.originalName}", "fastboot reboot-bootloader"),
                "Writes ${it.originalName} (${humanSize(it.file.length())}), then restarts back into fastboot.",
            )
        }
        image.radio?.let {
            steps += FactoryPlanStep(
                n++, "Write the radio",
                listOf("fastboot flash radio ${it.originalName}", "fastboot reboot-bootloader"),
                "Writes ${it.originalName} (${humanSize(it.file.length())}), then restarts back into fastboot.",
            )
        }
        val update = stepsFor(image, mode)
        val head = if (mode == FactoryDataMode.WIPE_DATA) "fastboot -w update ${image.imageZip.originalName}" else "fastboot update ${image.imageZip.originalName}"
        steps += FactoryPlanStep(
            n, "Write the system (${mode.label})",
            listOf(head) + update.map { "    " + it.describe() },
            if (hostUpdate) "Google's fastboot tool on this computer runs this step." else "The phone app does the same steps itself, in this order.",
        )
        if (!hostUpdate) steps += FactoryPlanStep(n + 1, "Restart the phone", listOf("fastboot reboot"), "The phone starts normally. The first start can take a few minutes.")

        val phrase = confirmationPhrase(mode, image.codename)
        val lines = mutableListOf<String>()
        lines += "Factory image: ${image.modelName} (${image.codename}), build ${image.buildId}"
        lines += "Factory zip SHA-256: ${image.factorySha256}"
        lines += "Phone: " + (phone?.product ?: "not checked") + ", bootloader " + when (phone?.unlocked) { true -> "unlocked"; false -> "LOCKED"; null -> "unknown" }
        lines += "Choice: ${mode.label}. ${mode.plain}"
        steps.forEach { s ->
            lines += "${s.number}. ${s.title}"
            s.commands.forEach { lines += "   $it" }
        }
        if (mode == FactoryDataMode.WIPE_DATA) lines += "WARNING: all photos, apps, accounts and files on the phone will be erased."
        lines += "Type $phrase to confirm."
        return FactoryFlashPlan(mode, image.codename, steps, lines, blockers.distinct(), warnings.distinct(), phrase)
    }

    /** Checks android-info.txt "require board=..." lines, like Google's fastboot does. */
    fun checkBoardRequirement(androidInfo: String, product: String?): String? {
        val p = product?.trim()?.lowercase()
        for (raw in androidInfo.lines()) {
            val line = raw.trim()
            if (!line.startsWith("require")) continue
            val body = line.removePrefix("require").trim()
            val eq = body.indexOf('=')
            if (eq <= 0) continue
            var key = body.substring(0, eq).trim()
            var value = body.substring(eq + 1).trim()
            var forProduct: String? = null
            if (key.contains('|')) {
                forProduct = key.substringAfter('|').trim().lowercase()
                key = key.substringBefore('|').trim()
            }
            if (forProduct != null && forProduct != p) continue
            if (key != "board") continue
            val invert = value.startsWith("!")
            if (invert) value = value.removePrefix("!").trim()
            val options = value.split('|').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val matches = p != null && p in options
            if (matches == invert) {
                return "The system update zip is for ${options.joinToString(" or ")}, but the phone reports ${p ?: "unknown"}."
            }
        }
        return null
    }
}

class FactoryFlashEngine(
    private val library: Library,
    private val approvals: ApprovalCenter,
    private val log: OutputLog,
    private val bridge: FactoryFlashBridge,
) {
    private val libraryDir: File get() = library.fileFor("x").parentFile!!

    suspend fun checkPhone(): FactoryPhoneCheck {
        val mode = bridge.connectedMode()
        val vars = if (mode == TargetMode.FASTBOOT) runCatching { bridge.fastbootGetvarAll() }.getOrDefault(emptyMap()) else emptyMap()
        return FactoryImageFlash.phoneCheck(mode, vars)
    }

    fun prepare(zip: File, sha256: String, expectedCodename: String?): FactoryPrepareResult =
        FactoryImageFlash.prepare(zip, sha256, libraryDir, expectedCodename).also { library.refresh() }

    fun plan(image: PreparedFactoryImage, phone: FactoryPhoneCheck?, mode: FactoryDataMode): FactoryFlashPlan =
        FactoryImageFlash.plan(image, phone, mode, bridge.hasHostFastbootUpdate)

    private fun verifyComponent(c: FactoryComponent, codename: String) {
        if (!c.file.isFile) throw IOException("${c.originalName} is missing. Verify and prepare the factory image again.")
        val sha = FileDigest.sha256Hex(c.file)
        if (sha != c.sha256) throw IOException("${c.originalName} changed since it was checked. Nothing was written.")
        val sidecar = FlashManifest.sidecarNames(c.libraryName).firstNotNullOfOrNull { n -> library.get(n) }
            ?: throw IOException("The safety file for ${c.originalName} is missing. Verify and prepare the factory image again.")
        val claim = FlashManifest.parse(sidecar.file.readText())
        if (claim.sha256?.lowercase() != sha || claim.codename?.lowercase() != codename) {
            throw IOException("The safety file for ${c.originalName} does not match it. Nothing was written.")
        }
    }

    suspend fun flash(image: PreparedFactoryImage, mode: FactoryDataMode, source: String = "RootForge Factory image flash"): FactoryFlashOutcome {
        val before = checkPhone()
        val plan = plan(image, before, mode)
        if (!plan.allowed) {
            plan.blockers.forEach { log.error("Refused: $it") }
            return FactoryFlashOutcome.Refused(plan.blockers.joinToString(" "))
        }
        try {
            image.components.forEach { verifyComponent(it, image.codename) }
            if (!bridge.hasHostFastbootUpdate) preflightPhoneUpdate(image, before)
        } catch (e: IOException) {
            log.error("Refused: ${e.message}")
            return FactoryFlashOutcome.Refused(e.message ?: "File check failed.")
        }
        plan.warnings.forEach { log.warn(it) }
        val approved = approvals.request(
            title = if (mode == FactoryDataMode.WIPE_DATA) {
                "Factory image flash: ERASE EVERYTHING on ${image.codename}"
            } else {
                "Factory image flash (keep data) on ${image.codename}"
            },
            lines = plan.lines,
            source = source,
            phrase = plan.confirmationPhrase,
        )
        if (!approved) return FactoryFlashOutcome.Refused("Not confirmed (or the confirmation did not match exactly). Nothing was written.")

        // Re-check right before writing.
        val now = checkPhone()
        val recheck = plan(image, now, mode)
        if (!recheck.allowed || now.serial != before.serial || now.product != before.product) {
            log.error("Refused: the phone changed while you were confirming.")
            return FactoryFlashOutcome.Refused(
                "The phone changed while you were confirming or is no longer ready. Nothing was written. " + recheck.blockers.joinToString(" "),
            )
        }
        try {
            image.components.forEach { verifyComponent(it, image.codename) }
        } catch (e: IOException) {
            return FactoryFlashOutcome.Refused(e.message ?: "File check failed.")
        }

        var current = plan.steps.first()
        var started = false
        try {
            for (step in plan.steps) {
                current = step
                log.info("Step ${step.number}: ${step.title}")
                when {
                    step.title == "Write the bootloader" -> {
                        started = true
                        val b = image.bootloader!!
                        log.command("fastboot flash bootloader ${b.originalName}")
                        bridge.flashPartition("bootloader", b.file)
                        rebootBootloaderAndWait()
                    }
                    step.title == "Write the radio" -> {
                        started = true
                        val r = image.radio!!
                        log.command("fastboot flash radio ${r.originalName}")
                        bridge.flashPartition("radio", r.file)
                        rebootBootloaderAndWait()
                    }
                    step.title.startsWith("Write the system") -> {
                        started = true
                        if (bridge.hasHostFastbootUpdate) {
                            log.command(step.commands.first())
                            bridge.hostFastbootUpdate(image.imageZip.file, mode == FactoryDataMode.WIPE_DATA) { log.out(it) }
                        } else {
                            runUpdateOnPhone(image, mode)
                        }
                    }
                    step.title == "Restart the phone" -> {
                        log.command("fastboot reboot")
                        bridge.rebootSystem()
                    }
                }
                log.info("Step ${step.number} done.")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val state = describeState()
            log.error("Stopped at step ${current.number} (${current.title}): ${e.message}")
            log.warn(FactoryImageFlash.RESCUE_TIP)
            if (!started) return FactoryFlashOutcome.Refused(e.message ?: "Refused.")
            return FactoryFlashOutcome.Stopped(current.number, current.title, e.message ?: e.javaClass.simpleName, state)
        }
        val msg = "Factory image ${image.codename} ${image.buildId} written (${mode.label}). " +
            "The phone restarts into Android; the first start can take a few minutes."
        log.info(msg)
        return FactoryFlashOutcome.Done(msg, plan.steps.size)
    }

    private suspend fun rebootBootloaderAndWait() {
        log.command("fastboot reboot-bootloader")
        bridge.rebootBootloader()
        if (!bridge.waitForFastboot(120_000)) throw IOException("The phone did not come back in fastboot after restarting.")
    }

    private suspend fun describeState(): String {
        val mode = runCatching { bridge.connectedMode() }.getOrNull()
        return when (mode) {
            TargetMode.FASTBOOT -> "The phone is still in fastboot mode."
            null -> "RootForge cannot see the phone right now."
            else -> "The phone is connected in ${mode.label} mode."
        }
    }

    private fun innerEntry(zip: ZipFile, name: String) =
        zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.substringAfterLast('/') == name }

    /** Phone app only: refuse before any write if a piece is too big to send in one go. */
    private fun preflightPhoneUpdate(image: PreparedFactoryImage, before: FactoryPhoneCheck?) {
        val single = bridge.singleDownloadLimit ?: return
        val limit = before?.maxDownload?.takeIf { it in 1 until single } ?: single
        for (c in listOfNotNull(image.bootloader, image.radio)) {
            if (c.file.length() > limit) {
                throw IOException(
                    "${c.originalName} (${humanSize(c.file.length())}) is too big for the phone app to send in one piece (limit ${humanSize(limit)}). " +
                        "Use the PC app for this factory image. Nothing was written.",
                )
            }
        }
        ZipFile(image.imageZip.file).use { zip ->
            for (s in image.updateSteps) {
                if (s is UpdateStep.Flash) {
                    val e = innerEntry(zip, s.imageName) ?: continue
                    if (e.size > limit) {
                        throw IOException(
                            "${s.imageName} (${humanSize(e.size)}) is too big for the phone app to send in one piece (limit ${humanSize(limit)}). " +
                                "Use the PC app for this factory image. Nothing was written.",
                        )
                    }
                }
            }
        }
    }

    /** The phone app's own version of "fastboot [-w] update image.zip". */
    private suspend fun runUpdateOnPhone(image: PreparedFactoryImage, mode: FactoryDataMode) {
        val steps = FactoryImageFlash.stepsFor(image, mode)
        ZipFile(image.imageZip.file).use { zip ->
            val tmp = File(image.folder, "update-tmp").apply { mkdirs() }
            try {
                fun extract(name: String): File {
                    val e = innerEntry(zip, name) ?: throw IOException("$name is missing from the system update zip.")
                    val f = File(tmp, name)
                    zip.getInputStream(e).use { input -> f.outputStream().use { input.copyTo(it) } }
                    return f
                }
                innerEntry(zip, "android-info.txt")?.let { e ->
                    val text = zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
                    FactoryImageFlash.checkBoardRequirement(text, bridge.fastbootGetvarAll()["product"])?.let { throw IOException(it) }
                }
                suspend fun userspace() = bridge.fastbootGetvarAll()["is-userspace"]?.trim()?.equals("yes", true) == true
                suspend fun toFastbootd() {
                    if (!userspace()) {
                        log.command("fastboot reboot fastboot")
                        bridge.rebootFastbootd()
                        if (!bridge.waitForFastboot(120_000)) throw IOException("The phone did not come back in fastbootd (its own update mode).")
                    }
                }
                for (s in steps) {
                    when (s) {
                        is UpdateStep.Flash -> {
                            val part = if (s.otherSlot) {
                                val cur = TargetIdentity.normalizeSlot(bridge.fastbootGetvarAll()["current-slot"])
                                val other = when (cur) { "a" -> "b"; "b" -> "a"; else -> throw IOException("Could not find the other boot copy.") }
                                "${s.partition}_$other"
                            } else s.partition
                            log.command("fastboot flash $part ${s.imageName}")
                            bridge.flashPartition(part, extract(s.imageName))
                        }
                        is UpdateStep.Reboot -> when (s.target) {
                            "fastboot" -> toFastbootd()
                            "bootloader" -> rebootBootloaderAndWait()
                            "" -> bridge.rebootSystem()
                            else -> throw IOException("Unknown restart target '${s.target}'.")
                        }
                        is UpdateStep.UpdateSuper -> {
                            toFastbootd()
                            val empty = innerEntry(zip, "super_empty.img")
                            if (empty != null) {
                                if (empty.size > FactoryImageFlash.MAX_SUPER_EMPTY_BYTES) throw IOException("super_empty.img is too large.")
                                val name = bridge.fastbootGetvarAll()["super-partition-name"]?.trim()?.takeIf { it.isNotEmpty() } ?: "super"
                                val cmd = "update-super:$name" + if (mode == FactoryDataMode.WIPE_DATA) ":wipe" else ""
                                log.command("fastboot $cmd")
                                bridge.downloadAndCommand(extract("super_empty.img"), cmd)
                            }
                        }
                        is UpdateStep.Erase -> {
                            log.command("fastboot erase ${s.partition}")
                            try {
                                bridge.erasePartition(s.partition)
                            } catch (e: IOException) {
                                if (s.partition != "cache" && s.partition != "metadata") throw e
                                log.warn("Could not erase ${s.partition} (this phone may not have it): ${e.message}")
                            }
                        }
                    }
                }
            } finally {
                tmp.deleteRecursively()
            }
        }
    }
}
