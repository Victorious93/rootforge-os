// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.rescue

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.FileDigest
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.core.OutputLog
import ai.rootforge.os.fastboot.DeviceMatch
import ai.rootforge.os.fastboot.DeviceMatchGate
import ai.rootforge.os.fastboot.FlashManifest
import ai.rootforge.os.fastboot.FlashPlanner
import ai.rootforge.os.fastboot.FlashSafety
import ai.rootforge.os.fastboot.TargetIdentity
import ai.rootforge.os.root.OneTapRootBackupStore
import ai.rootforge.os.root.RootBackupRecord
import ai.rootforge.os.usb.TargetMode
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** What the phone is doing right now, as far as RootForge can tell over USB or Wi-Fi. */
enum class RescueMode(val label: String, val plain: String) {
    ADB_RUNNING(
        "Android is running (ADB works)",
        "The phone answers over ADB, the normal USB debugging connection, and Android finished starting.",
    ),
    ADB_PARTIAL_BOOT(
        "Stuck while starting (ADB still works)",
        "The phone answers over ADB, but Android has not finished starting. This often means a root add-on (module) breaks the start-up.",
    ),
    RECOVERY(
        "Recovery mode",
        "The phone is in recovery, the small repair menu Android ships with. ADB may work here too.",
    ),
    FASTBOOT(
        "Fastboot mode",
        "The phone is in fastboot, the low-level mode used to write startup files and switch boot slots.",
    ),
    ADB_NOT_ALLOWED(
        "Phone seen, but not allowed yet",
        "The phone is plugged in but has not allowed this computer or phone yet, or it is not ready.",
    ),
    EDL(
        "Emergency download mode (EDL)",
        "The phone is in Qualcomm emergency download mode. RootForge does not write anything in this mode from here.",
    ),
    NOT_DETECTED(
        "Phone not found",
        "RootForge cannot see the phone at all right now.",
    ),
}

/** Raw facts a client gathered about the connected phone. Everything is read-only. */
data class RescueProbeFacts(
    val connectedMode: TargetMode? = null,
    /** ADB connection banner, for example "device::..." or "recovery::...". Android phone app only. */
    val adbBanner: String? = null,
    /** State column from `adb devices`, for example "device", "recovery", "unauthorized". Desktop only. */
    val adbState: String? = null,
    val bootCompleted: String? = null,
    val bootAnimStopped: Boolean? = null,
    val identity: TargetIdentity? = null,
    val fastbootVars: Map<String, String> = emptyMap(),
    /** True when `su -c id` answered uid=0. */
    val rootShell: Boolean = false,
    /** True when the plain ADB shell already runs as root (some recoveries, "adb root"). */
    val shellIsRoot: Boolean = false,
    val moduleNames: List<String> = emptyList(),
    val hasMagisk: Boolean = false,
)

data class RescueDetection(
    val mode: RescueMode,
    val identity: TargetIdentity? = null,
    val rootShell: Boolean = false,
    val moduleNames: List<String> = emptyList(),
    val hasMagisk: Boolean = false,
    val currentSlot: String? = null,
    val slotCount: Int? = null,
    val abDevice: Boolean = false,
    val bootloaderUnlocked: Boolean? = null,
    val notes: List<String> = emptyList(),
) {
    val adbReachable: Boolean
        get() = mode == RescueMode.ADB_RUNNING || mode == RescueMode.ADB_PARTIAL_BOOT || mode == RescueMode.RECOVERY
}

object RescueModeDetector {
    fun detect(f: RescueProbeFacts): RescueDetection {
        val bannerKind = f.adbBanner?.substringBefore("::")?.trim()?.lowercase()
        val state = f.adbState?.trim()?.lowercase()
        val notes = mutableListOf<String>()
        val mode = when (f.connectedMode) {
            null -> RescueMode.NOT_DETECTED
            TargetMode.FASTBOOT -> RescueMode.FASTBOOT
            TargetMode.EDL -> RescueMode.EDL
            TargetMode.UNKNOWN -> RescueMode.ADB_NOT_ALLOWED
            TargetMode.ADB -> when {
                bannerKind == "recovery" || state == "recovery" -> RescueMode.RECOVERY
                bannerKind == "sideload" || state == "sideload" -> {
                    notes += "The phone is waiting to receive an update file (sideload). Leave sideload from the recovery menu first."
                    RescueMode.RECOVERY
                }
                state == "unauthorized" || state == "offline" || state == "no permissions" || state == "authorizing" ->
                    RescueMode.ADB_NOT_ALLOWED
                f.bootCompleted?.trim() == "1" -> RescueMode.ADB_RUNNING
                f.bootCompleted?.trim() == "0" || f.bootAnimStopped == false -> RescueMode.ADB_PARTIAL_BOOT
                else -> {
                    notes += "RootForge could not tell whether Android finished starting, so it treats the phone as still starting."
                    RescueMode.ADB_PARTIAL_BOOT
                }
            }
        }
        val vars = f.fastbootVars
        val slot = TargetIdentity.normalizeSlot(vars["current-slot"])?.takeIf { it == "a" || it == "b" }
            ?: f.identity?.slot?.takeIf { it == "a" || it == "b" }
        val count = vars["slot-count"]?.trim()?.toIntOrNull()
        val ab = mode == RescueMode.FASTBOOT && slot != null && (count == null || count >= 2)
        val unlocked = vars["unlocked"]?.let {
            when (it.trim().lowercase()) {
                "yes", "true" -> true
                "no", "false" -> false
                else -> null
            }
        }
        return RescueDetection(
            mode = mode,
            identity = f.identity,
            rootShell = f.rootShell || f.shellIsRoot,
            moduleNames = f.moduleNames,
            hasMagisk = f.hasMagisk,
            currentSlot = slot,
            slotCount = count,
            abDevice = ab,
            bootloaderUnlocked = unlocked,
            notes = notes,
        )
    }

    /** Names of module folders listed by `ls -1 /data/adb/modules`. */
    fun parseModuleList(output: String): List<String> =
        output.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && Regex("[A-Za-z0-9._+-]{1,80}").matches(it) }
            .distinct().toList()
}

data class RescueStep(val number: Int, val title: String, val detail: String)

/** One rescue choice, in the order it should be tried (lowest risk first). */
data class RescueAction(
    val order: Int,
    val title: String,
    val risk: String,
    val summary: String,
    val availableNow: Boolean,
    val whyNot: String? = null,
    val steps: List<RescueStep> = emptyList(),
)

object BootloopRescuePlanner {
    const val SAFE_MODE_TITLE = "Turn off bad root add-ons (modules)"
    const val RESTORE_TITLE = "Put back your saved original startup file"
    const val SLOT_TITLE = "Switch to the other boot copy (A/B slot)"
    const val NOT_FOUND_TITLE = "If the phone won't show up at all"

    fun safeModeSteps(): List<RescueStep> = listOf(
        RescueStep(1, "Turn the phone off", "Hold the power button and choose Power off. If it keeps restarting, hold power (and volume down on many phones) until the screen goes black."),
        RescueStep(2, "Turn it on and wait for the first logo", "Press power. As soon as the maker's logo appears, start the next step."),
        RescueStep(3, "Android Safe Mode", "Press and hold Volume Down until the home screen or lock screen shows. A small \"Safe mode\" label in a corner means it worked. Magisk, KernelSU and APatch turn their modules off while the phone is in Safe Mode."),
        RescueStep(4, "KernelSU phones: tap Volume Down", "On KernelSU, press and release Volume Down at least three times quickly after the first logo (not holding it). KernelSU then turns its modules off."),
        RescueStep(5, "Remove the bad add-on", "Once the phone starts, open the Magisk, KernelSU or APatch app, remove the add-on you installed last, then restart normally."),
    )

    fun notFoundSteps(): List<RescueStep> = listOf(
        RescueStep(1, "Get to fastboot", "Turn the phone off. Hold Volume Down and press Power, and keep holding Volume Down. On many Samsung phones hold Volume Down + Volume Up and plug in the cable instead. The screen should say fastboot, Download or a bootloader menu."),
        RescueStep(2, "Get to recovery", "Turn the phone off. Hold Volume Up and press Power (some phones use Volume Down + Power and then pick Recovery from a menu)."),
        RescueStep(3, "Then plug it in", "Connect the phone with a data USB cable (not a charge-only cable) and tap Check phone again."),
    )

    fun plan(d: RescueDetection, backups: List<RescueBackup>): List<RescueAction> {
        val found = d.mode != RescueMode.NOT_DETECTED
        val usableBackups = backups.count { it.usable }
        return listOf(
            RescueAction(
                1, SAFE_MODE_TITLE, "Lowest risk: keeps your data",
                "Start with this if the phone began restarting after a root add-on (module) was installed or updated. " +
                    "Safe Mode turns modules off without deleting anything.",
                availableNow = true,
                whyNot = if (d.adbReachable && !d.rootShell) "ADB works, but RootForge could not get root access on the phone, so it can only show the button steps." else null,
                steps = safeModeSteps(),
            ),
            RescueAction(
                2, RESTORE_TITLE, "Low risk: keeps your data",
                "Writes back the unchanged startup file (boot or init_boot) that One-Tap Root saved before rooting. " +
                    "Only works if the bootloader (the phone's startup lock) is already unlocked.",
                availableNow = found && usableBackups > 0,
                whyNot = when {
                    !found -> "Connect the phone first."
                    backups.isEmpty() -> "No saved original startup file was found. Use One-Tap Root's backup next time before rooting."
                    usableBackups == 0 -> "Saved startup files were found, but none passed the safety checks. See the list below."
                    d.mode != RescueMode.FASTBOOT -> "Put the phone in fastboot mode first, or let RootForge restart it there."
                    else -> null
                },
            ),
            RescueAction(
                3, SLOT_TITLE, "Medium risk: keeps your data, but the other copy may be older or broken too",
                "Many newer phones keep two copies of the system (slot A and slot B). If an update or a write went wrong on one, the other may still start.",
                availableNow = d.abDevice,
                whyNot = when {
                    d.mode != RescueMode.FASTBOOT -> "Only possible while the phone is in fastboot mode."
                    d.currentSlot == null -> "The phone did not say which boot copy (slot) is active, so RootForge will not switch."
                    !d.abDevice -> "This phone does not seem to have two boot copies (A/B slots)."
                    else -> null
                },
            ),
            RescueAction(
                4, NOT_FOUND_TITLE, "No risk: checks only",
                "Check the cable, the USB mode and permissions with the \"Why isn't my phone showing up?\" helper, and use the button steps to reach fastboot or recovery.",
                availableNow = true,
                steps = notFoundSteps(),
            ),
        )
    }
}

/** A saved original startup file that could be written back. */
data class RescueBackup(
    val fileName: String,
    val partition: String,
    val sha256: String,
    val product: String?,
    val codename: String?,
    val slot: String?,
    val matchesPhone: Boolean,
    val usable: Boolean,
    val message: String,
    val fromOneTapRoot: Boolean,
)

object BootloopRescueBackups {
    private val RESCUE_PARTITIONS = setOf("boot", "init_boot")

    fun list(library: Library, phone: TargetIdentity?): List<RescueBackup> {
        val out = mutableListOf<RescueBackup>()
        val seen = mutableSetOf<String>()
        for (rec in OneTapRootBackupStore.list(library).asReversed()) {
            if (!seen.add(rec.stockBackupFileName)) continue
            out += fromRecord(library, rec, phone)
        }
        // Other library images that carry a safety file (<image>.manifest.json), picked by hand.
        for (img in library.list()) {
            if (!img.name.endsWith(".img", ignoreCase = true) || img.name in seen) continue
            val sidecar = FlashSafety.loadSidecar(library, img.name) ?: continue
            seen += img.name
            out += fromSidecar(library, img, sidecar, phone)
        }
        return out.sortedWith(compareByDescending<RescueBackup> { it.usable }.thenByDescending { it.matchesPhone })
    }

    private fun phoneKnown(phone: TargetIdentity?) = phone != null && phone.names().isNotEmpty()

    private fun matches(phone: TargetIdentity?, product: String?, codename: String?): Boolean {
        val names = listOfNotNull(product, codename).map { it.lowercase() }.toSet()
        val phoneNames = phone?.names().orEmpty()
        return names.isNotEmpty() && phoneNames.isNotEmpty() && names.intersect(phoneNames).isNotEmpty()
    }

    private fun fromRecord(library: Library, rec: RootBackupRecord, phone: TargetIdentity?): RescueBackup {
        val v = OneTapRootBackupStore.verifyBackup(library, rec)
        val partitionOk = rec.partition in RESCUE_PARTITIONS
        val m = matches(phone, rec.product, rec.codename)
        val wrongPhone = phoneKnown(phone) && !m
        val msg = when {
            !v.ok -> v.message
            !partitionOk -> "Saved for '${rec.partition}', which rescue does not write."
            wrongPhone -> "Saved for ${rec.codename ?: rec.product}, which is not this phone."
            else -> "Verified: SHA-256 fingerprint matches the saved copy."
        }
        return RescueBackup(
            rec.stockBackupFileName, rec.partition, rec.stockSha256, rec.product, rec.codename, rec.slot,
            m, v.ok && partitionOk && !wrongPhone, msg, true,
        )
    }

    private fun fromSidecar(library: Library, img: LibraryFile, sidecar: String, phone: TargetIdentity?): RescueBackup {
        val claim = runCatching { FlashManifest.parse(sidecar) }.getOrNull()
        val sha = FileDigest.sha256Hex(img.file)
        val partition = partitionFromName(img.name)
        val boot = isBootImage(img.file)
        val claimOk = claim != null && claim.declared()
        val shaOk = claim?.sha256?.let { it.equals(sha, ignoreCase = true) } ?: false
        val m = matches(phone, claim?.product, claim?.codename)
        val wrongPhone = phoneKnown(phone) && !m
        val msg = when {
            !claimOk -> "The safety file next to ${img.name} is unreadable or names no phone."
            !shaOk -> "The safety file next to ${img.name} has no matching SHA-256 fingerprint."
            !boot -> "${img.name} is not an Android startup file."
            partition == null -> "RootForge cannot tell whether ${img.name} is a boot or init_boot file."
            wrongPhone -> "Made for ${claim?.codename ?: claim?.product}, which is not this phone."
            else -> "Verified: safety file and SHA-256 fingerprint match."
        }
        val usable = claimOk && shaOk && boot && partition != null && !wrongPhone
        return RescueBackup(img.name, partition ?: "boot", sha, claim?.product, claim?.codename, claim?.slot, m, usable, msg, false)
    }

    fun partitionFromName(name: String): String? {
        val n = name.lowercase()
        return when {
            "init_boot" in n || "init-boot" in n || "initboot" in n -> "init_boot"
            "vendor_boot" in n || "vendor_kernel_boot" in n -> null
            Regex("(^|[^a-z])boot").containsMatchIn(n) -> "boot"
            else -> null
        }
    }

    fun isBootImage(file: File): Boolean {
        if (!file.isFile || file.length() < 8) return false
        val head = ByteArray(8)
        RandomAccessFile(file, "r").use { it.readFully(head) }
        return String(head, Charsets.ISO_8859_1) == "ANDROID!"
    }
}

data class SlotSwitchPlan(
    val allowed: Boolean,
    val currentSlot: String?,
    val targetSlot: String?,
    val phrase: String?,
    val lines: List<String>,
    val blockers: List<String>,
)

object SlotSwitchPlanner {
    fun plan(d: RescueDetection): SlotSwitchPlan {
        val blockers = mutableListOf<String>()
        if (d.mode != RescueMode.FASTBOOT) blockers += "The phone must be in fastboot mode to switch boot copies."
        val cur = d.currentSlot
        if (cur == null) blockers += "The phone did not report which boot copy (slot) is active. Unknown is not treated as safe."
        if (d.slotCount != null && d.slotCount < 2) blockers += "This phone reports only one boot copy (slot-count ${d.slotCount}), so there is nothing to switch to."
        val target = when (cur) { "a" -> "b"; "b" -> "a"; else -> null }
        val lines = buildList {
            add("Boot copy in use now: ${cur?.uppercase() ?: "unknown"}")
            add("Will switch to: ${target?.uppercase() ?: "unknown"}")
            add("Keeps your data. If the other copy cannot start either, the phone may keep restarting; you can switch back the same way.")
            add("The other copy may hold an older Android version. Android may then ask to erase data on first start; do not agree unless you accept losing it.")
        }
        return SlotSwitchPlan(blockers.isEmpty(), cur, target, target?.let { "SLOT $it" }, lines, blockers)
    }
}

/** Result of a command run on the phone over ADB. */
data class RescueShellResult(val output: String, val ok: Boolean)

/** Transport seam: desktop (host adb/fastboot), Android phone app, and tests. */
interface BootloopRescueBridge {
    suspend fun probe(): RescueProbeFacts
    suspend fun adbShell(command: String): RescueShellResult
    suspend fun adbRebootBootloader()
    suspend fun waitForFastboot(timeoutMs: Long = 60_000): Boolean
    suspend fun fastbootGetvarAll(): Map<String, String>
    suspend fun fastbootFlash(partition: String, image: LibraryFile)
    suspend fun fastbootSetActive(slot: String)
    suspend fun fastbootReboot()
}

enum class ModuleFix(val label: String) {
    DISABLE_ALL("Turn off all root add-ons"),
    MAGISK_REMOVE_ALL("Remove all Magisk add-ons"),
}

class BootloopRescueEngine(
    private val library: Library,
    private val approvals: ApprovalCenter,
    private val log: OutputLog,
    private val bridge: BootloopRescueBridge,
) {
    suspend fun check(): Pair<RescueDetection, List<RescueBackup>> {
        val d = RescueModeDetector.detect(bridge.probe())
        val backups = BootloopRescueBackups.list(library, d.identity)
        log.info("Bootloop rescue: ${d.mode.label}. Saved startup files usable: ${backups.count { it.usable }} of ${backups.size}.")
        return d to backups
    }

    suspend fun fixModules(fix: ModuleFix, source: String = "RootForge Bootloop rescue") {
        val facts = bridge.probe()
        val d = RescueModeDetector.detect(facts)
        if (!d.adbReachable) throw IOException("ADB is not reachable on this phone right now. Use the Safe Mode button steps instead.")
        if (!d.rootShell) throw IOException("RootForge could not get root access over ADB, so it cannot change the add-ons. Use the Safe Mode button steps instead.")
        if (fix == ModuleFix.MAGISK_REMOVE_ALL && !d.hasMagisk) {
            throw IOException("Magisk was not found on this phone. Use \"Turn off all root add-ons\" instead.")
        }
        val command = when (fix) {
            ModuleFix.DISABLE_ALL ->
                "for d in /data/adb/modules/*/; do [ -d \"\$d\" ] && touch \"\$d/disable\"; done; ls /data/adb/modules"
            ModuleFix.MAGISK_REMOVE_ALL -> "magisk --remove-modules -n"
        }
        val approved = approvals.request(
            title = fix.label,
            lines = buildList {
                add(
                    if (fix == ModuleFix.DISABLE_ALL) {
                        "This turns off every root add-on (module) on the phone. Nothing is deleted, and your data stays."
                    } else {
                        "This removes every Magisk add-on (module) from the phone. Your data stays, but the add-ons must be installed again later."
                    },
                )
                add("Add-ons found: " + d.moduleNames.joinToString(", ").ifEmpty { "none listed" })
                add("Afterwards the phone restarts. If it starts normally, remove or update the add-on that caused the problem.")
            },
            source = source,
            phrase = if (fix == ModuleFix.DISABLE_ALL) "DISABLE MODULES" else "REMOVE MODULES",
        )
        if (!approved) throw IOException("Cancelled; nothing was changed.")
        val full = if (facts.shellIsRoot) command else "su -c '$command'"
        log.command("adb shell $full")
        val r = bridge.adbShell(full)
        log.out(r.output)
        if (!r.ok) throw IOException("The phone did not run the command: ${r.output.trim().ifBlank { "no details" }}")
        log.info("${fix.label}: done. Restarting the phone...")
        runCatching { bridge.adbShell("reboot") }
    }

    suspend fun restoreStock(fileName: String, source: String = "RootForge Bootloop rescue") {
        val backup = BootloopRescueBackups.list(library, null).firstOrNull { it.fileName == fileName }
            ?: throw IOException("'$fileName' is not a saved startup file with a safety file.")
        if (!backup.usable) throw IOException("Refused: ${backup.message}")
        val file = library.get(fileName) ?: throw IOException("'$fileName' is missing from the library.")
        val partition = backup.partition

        val approved = approvals.request(
            title = "Rescue: put back original $partition",
            lines = listOf(
                "This writes your saved original $partition startup file back to the phone, replacing the one that stops it starting.",
                "File: $fileName",
                "SHA-256 fingerprint: ${backup.sha256}",
                "Saved for: ${backup.codename ?: backup.product ?: "unknown"} (slot ${backup.slot ?: "any"})",
                "Your data stays. Root is removed until you root again.",
                "Only works on a phone whose bootloader is already unlocked.",
            ),
            source = source,
            phrase = "RESCUE $partition",
        )
        if (!approved) throw IOException("Rescue was cancelled; nothing was written.")

        var d = RescueModeDetector.detect(bridge.probe())
        if (d.mode != RescueMode.FASTBOOT && d.adbReachable) {
            log.info("Restarting the phone into fastboot mode...")
            bridge.adbRebootBootloader()
            if (!bridge.waitForFastboot()) throw IOException("The phone did not show up in fastboot mode in time. Nothing was written.")
            d = RescueModeDetector.detect(bridge.probe())
        }
        if (d.mode != RescueMode.FASTBOOT) throw IOException("The phone must be in fastboot mode to write the startup file. Nothing was written.")

        val vars = bridge.fastbootGetvarAll()
        val live = TargetIdentity.merge(TargetIdentity.fromFastboot(vars), d.identity)
        // Re-check the fingerprint, safety file and phone match right before writing.
        val again = BootloopRescueBackups.list(library, live).firstOrNull { it.fileName == fileName }
        if (again == null || !again.usable) throw IOException("Refused: ${again?.message ?: "the saved file is no longer available"}")

        val safety = FlashSafety.evaluateLibrary(library, file, live)
        FlashSafety.refuse(log, safety)
        if (safety.match !is DeviceMatch.Ok) throw IOException("Refused: " + DeviceMatchGate.NO_CLAIM)

        val plan = FlashPlanner.plan(
            partition = partition,
            slot = vars["current-slot"],
            imageName = file.name,
            imageSize = file.size,
            imageHead = readPrefix(file.file, 4096),
            maxDownload = FlashPlanner.parseNumber(vars["max-download-size"]),
            deviceUnlocked = vars["unlocked"]?.let { it.equals("yes", true) || it.equals("true", true) },
        )
        if (!plan.allowed) {
            plan.blockers.forEach { log.error("Refused: $it") }
            throw IOException("Refused: " + plan.blockers.first())
        }
        bridge.fastbootFlash(partition, file)
        log.info("Wrote $fileName back to $partition. Restarting the phone...")
        bridge.fastbootReboot()
    }

    suspend fun switchSlot(source: String = "RootForge Bootloop rescue"): String {
        val facts = bridge.probe()
        if (RescueModeDetector.detect(facts).mode != RescueMode.FASTBOOT) throw IOException("Put the phone in fastboot mode first.")
        val vars = bridge.fastbootGetvarAll()
        val d = RescueModeDetector.detect(facts.copy(fastbootVars = vars, connectedMode = TargetMode.FASTBOOT))
        val plan = SlotSwitchPlanner.plan(d)
        if (!plan.allowed) {
            plan.blockers.forEach { log.error("Refused: $it") }
            throw IOException("Cannot switch boot copies: " + plan.blockers.joinToString(" "))
        }
        val target = plan.targetSlot!!
        val approved = approvals.request(
            title = "Switch boot copy to ${target.uppercase()}",
            lines = plan.lines,
            source = source,
            phrase = plan.phrase,
        )
        if (!approved) throw IOException("Cancelled; the boot copy was not changed.")
        // Re-read right before changing, in case the phone changed.
        val now = TargetIdentity.normalizeSlot(bridge.fastbootGetvarAll()["current-slot"])
        if (now != plan.currentSlot) throw IOException("The active boot copy changed while you were confirming. Nothing was changed.")
        log.command("fastboot set_active $target")
        bridge.fastbootSetActive(target)
        log.info("Active boot copy is now ${target.uppercase()}. Restarting the phone...")
        bridge.fastbootReboot()
        return target
    }

    private fun readPrefix(file: File, max: Int): ByteArray {
        val len = minOf(file.length(), max.toLong()).toInt()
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
}
