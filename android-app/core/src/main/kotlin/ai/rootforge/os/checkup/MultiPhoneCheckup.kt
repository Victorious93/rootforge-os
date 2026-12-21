// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.checkup

import ai.rootforge.os.core.humanSize
import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.device.SerialMask
import ai.rootforge.os.device.UnlockVerdict
import ai.rootforge.os.device.UnlockVerdictKind
import ai.rootforge.os.device.Unlockability
import ai.rootforge.os.health.HealthReport
import ai.rootforge.os.health.PhoneHealth
import ai.rootforge.os.integrity.EstimateKind
import ai.rootforge.os.integrity.IntegrityCheckup
import ai.rootforge.os.integrity.IntegrityLevel
import ai.rootforge.os.integrity.PlayIntegrityCheckup
import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode
import java.time.LocalDate
import java.util.Locale

/** How a phone is connected when the check-up looks at it. */
enum class CheckupMode(val label: String) {
    ANDROID("Android (USB debugging)"),
    WIRELESS("Android (Wireless debugging)"),
    THIS_PHONE("This phone"),
    RECOVERY("Recovery"),
    SIDELOAD("Recovery (waiting for an update file)"),
    FASTBOOT("Fastboot (bootloader)"),
    UNAUTHORIZED("Seen, but not allowed yet"),
    OFFLINE("Seen, but offline"),
    NO_PERMISSION("No USB permission"),
    EDL("Emergency download mode (Qualcomm 9008)"),
    UNKNOWN("Not recognised"),
    ;

    /** True when the phone runs Android and can answer shell questions (battery, root apps, integrity signs). */
    val runsAndroid: Boolean get() = this == ANDROID || this == WIRELESS || this == THIS_PHONE
}

enum class RootState(val label: String) {
    ROOTED("Rooted"),
    NOT_ROOTED("Not rooted"),
    UNKNOWN("Unknown"),
}

/** What a host (PC app or phone app) read from one phone. Every field is optional: a failed read stays null. */
data class CheckupProbe(
    val target: AttachedTarget,
    val mode: CheckupMode,
    val identity: DeviceIdentity? = null,
    /** Raw output of [PhoneHealth.COMMAND], or null when it was not read. */
    val healthOutput: String? = null,
    /** Raw output of [PlayIntegrityCheckup.COMMAND], or null when it was not read. */
    val integrityOutput: String? = null,
    /** Plain notes about reads that failed or were skipped. */
    val problems: List<String> = emptyList(),
)

data class PhoneCheckup(
    val number: Int,
    val maskedSerial: String,
    val mode: CheckupMode,
    val name: String,
    val brand: String?,
    val model: String?,
    val codename: String?,
    val androidVersion: String?,
    val batteryPercent: Int?,
    val batteryHealth: String?,
    val batteryTemperatureC: Double?,
    val storageFree: String?,
    val healthWarnings: List<String>,
    val unlock: UnlockVerdict?,
    val root: RootState,
    val rootManagers: List<String>,
    val integrity: IntegrityCheckup?,
    val problems: List<String>,
) {
    val rooted: Boolean get() = root == RootState.ROOTED
    val unlockable: Boolean get() = unlock?.kind == UnlockVerdictKind.YES_OFFICIALLY || unlock?.kind == UnlockVerdictKind.YES_BUT
    val needsAttention: Boolean
        get() = problems.isNotEmpty() || healthWarnings.isNotEmpty() ||
            mode in setOf(CheckupMode.UNAUTHORIZED, CheckupMode.OFFLINE, CheckupMode.NO_PERMISSION, CheckupMode.EDL, CheckupMode.UNKNOWN)

    val rootLine: String
        get() = when (root) {
            RootState.ROOTED -> "Rooted (" + rootManagers.joinToString(", ") + ")"
            RootState.NOT_ROOTED -> "Not rooted (no root app found)"
            RootState.UNKNOWN -> "Unknown"
        }

    val unlockLine: String
        get() = unlock?.let { it.headline + if (it.bootloaderNote != null) " · " + it.bootloaderNote else "" } ?: "Not checked"

    fun integrityLine(level: IntegrityLevel): String =
        integrity?.estimates?.firstOrNull { it.level == level }?.kind?.label ?: "Not checked"

    val batteryLine: String
        get() = listOfNotNull(
            batteryPercent?.let { "$it%" },
            batteryHealth?.let { "health: $it" },
            batteryTemperatureC?.let { "%.1f °C".format(Locale.ROOT, it) },
        ).joinToString(", ").ifBlank { if (mode.runsAndroid) "Not read" else "Only readable while Android is running" }

    val storageLine: String
        get() = storageFree ?: if (mode.runsAndroid) "Not read" else "Only readable while Android is running"

    /** Label and value lines for one phone card. */
    fun rows(): List<Pair<String, String>> = listOf(
        "Connected as" to mode.label,
        "Serial" to maskedSerial,
        "Maker" to (brand ?: "unknown"),
        "Model" to (model ?: "unknown"),
        "Codename" to (codename ?: "unknown"),
        "Android" to (androidVersion ?: "unknown"),
        "Battery" to batteryLine,
        "Free storage" to storageLine,
        "Unlock in 2026" to unlockLine,
        "Root" to rootLine,
        "Basic integrity (estimate)" to integrityLine(IntegrityLevel.BASIC),
        "Device integrity (estimate)" to integrityLine(IntegrityLevel.DEVICE),
        "Strong integrity (estimate)" to integrityLine(IntegrityLevel.STRONG),
    )
}

data class CheckupSummary(
    val total: Int,
    val android: Int,
    val fastboot: Int,
    val recovery: Int,
    val notReachable: Int,
    val rooted: Int,
    val unlockable: Int,
    val needsAttention: Int,
    val ready: Int,
) {
    fun lines(): List<String> = listOf(
        "Phones checked: $total",
        "Running Android (USB, Wireless or this phone): $android",
        "In fastboot: $fastboot",
        "In recovery: $recovery",
        "Seen but not reachable (not allowed, offline, no permission, download mode): $notReachable",
        "Rooted: $rooted",
        "Can be unlocked in 2026 (officially, or with conditions): $unlockable",
        "Need attention: $needsAttention",
        "Ready (running Android, fully read, nothing to look at): $ready",
    )
}

data class MultiPhoneReport(
    val generatedAt: String,
    val phones: List<PhoneCheckup>,
    val summary: CheckupSummary,
)

/**
 * A read-only check-up of every connected phone at once. It only turns readings the app already
 * took (identity, battery and storage, unlock rules, root apps, Play Integrity signs) into one
 * report, and writes that report as Markdown or CSV. It never talks to a phone itself.
 */
object MultiPhoneCheckup {
    const val TITLE = "RootForge multi-phone check-up"
    const val READ_ONLY_NOTE = "This check-up only reads. It changes nothing on any phone."
    const val INTEGRITY_NOTE = "Play Integrity results are estimates from signs read on each phone, not a live answer from Google."

    /** Works out the mode of a phone listed by host `adb devices -l` / `fastboot devices`. */
    fun modeFromHostAdbState(state: String?, target: AttachedTarget): CheckupMode {
        if (target.mode == TargetMode.EDL) return CheckupMode.EDL
        if (target.mode == TargetMode.FASTBOOT) return CheckupMode.FASTBOOT
        if (target.mode == TargetMode.UNKNOWN) return CheckupMode.UNKNOWN
        val wireless = target.deviceName.contains(':')
        return when (state?.trim()?.lowercase()) {
            "recovery" -> CheckupMode.RECOVERY
            "sideload" -> CheckupMode.SIDELOAD
            "bootloader" -> CheckupMode.FASTBOOT
            "unauthorized", "authorizing" -> CheckupMode.UNAUTHORIZED
            "offline", "connecting" -> CheckupMode.OFFLINE
            "no permissions" -> CheckupMode.NO_PERMISSION
            "device", null -> if (!target.hasPermission) CheckupMode.UNAUTHORIZED else if (wireless) CheckupMode.WIRELESS else CheckupMode.ANDROID
            else -> CheckupMode.UNKNOWN
        }
    }

    /** Serial -> adb state from `adb devices -l`. */
    fun adbStates(adbDevicesOutput: String): Map<String, String> = adbDevicesOutput.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") }
        .mapNotNull { line ->
            val parts = line.split(Regex("\\s+"), limit = 3)
            if (parts.size < 2) return@mapNotNull null
            val state = if (parts[1] == "no" && parts.getOrNull(2)?.startsWith("permissions") == true) "no permissions" else parts[1]
            parts[0] to state
        }.toMap()

    /** Mode of a phone on the Android phone app, from its USB mode and the ADB banner ("device::", "recovery::"). */
    fun modeFromAndroid(target: AttachedTarget, banner: String?, wifi: Boolean, failure: String? = null): CheckupMode {
        if (!target.hasPermission && !wifi) return CheckupMode.NO_PERMISSION
        if (failure != null) {
            val f = failure.lowercase()
            return if ("allow usb debugging" in f || "rejected" in f || "refused" in f) CheckupMode.UNAUTHORIZED else CheckupMode.OFFLINE
        }
        return when (target.mode) {
            TargetMode.FASTBOOT -> CheckupMode.FASTBOOT
            TargetMode.EDL -> CheckupMode.EDL
            TargetMode.UNKNOWN -> CheckupMode.UNKNOWN
            TargetMode.ADB -> when (banner?.substringBefore("::")?.trim()?.lowercase()) {
                "recovery" -> CheckupMode.RECOVERY
                "sideload" -> CheckupMode.SIDELOAD
                else -> if (wifi) CheckupMode.WIRELESS else CheckupMode.ANDROID
            }
        }
    }

    fun build(probes: List<CheckupProbe>, generatedAt: String, today: LocalDate = LocalDate.now()): MultiPhoneReport {
        val phones = probes.mapIndexed { i, p -> phone(i + 1, p, today) }
        return MultiPhoneReport(generatedAt, phones, summary(phones))
    }

    private fun phone(number: Int, p: CheckupProbe, today: LocalDate): PhoneCheckup {
        val problems = p.problems.toMutableList()
        val id = p.identity
        val health: HealthReport? = p.healthOutput?.let { out ->
            runCatching { PhoneHealth.parse(out) }.getOrElse {
                problems += "Battery and storage could not be read."
                null
            }?.takeIf {
                if (it.battery.levelPercent == null && it.storage.isEmpty()) {
                    problems += "Battery and storage could not be read."
                    false
                } else true
            }
        }
        val integrity: IntegrityCheckup? = p.integrityOutput?.let { out ->
            runCatching { PlayIntegrityCheckup.parse(out, today) }.getOrElse {
                problems += "Play Integrity signs could not be read."
                null
            }?.takeIf {
                if (!out.contains("[") && !out.contains("package:")) {
                    problems += "Play Integrity signs could not be read."
                    false
                } else true
            }
        }
        val unlock: UnlockVerdict? = if (id != null && !isStub(id)) {
            runCatching { Unlockability.check(id, today) }.getOrElse {
                problems += "The 2026 unlock check failed."
                null
            }
        } else null

        val managers = id?.rootManagers.orEmpty()
        val root = when {
            managers.isNotEmpty() -> RootState.ROOTED
            p.mode.runsAndroid && id != null && id.note == null && (id.androidVersion != null || integrity != null) -> RootState.NOT_ROOTED
            else -> RootState.UNKNOWN
        }
        val data = health?.storage?.firstOrNull { it.mount == "/data" } ?: health?.storage?.firstOrNull()
        val name = listOfNotNull(id?.brand ?: p.target.manufacturer, id?.model ?: p.target.product)
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" ").ifBlank { "Phone $number" }
        return PhoneCheckup(
            number = number,
            maskedSerial = SerialMask.mask(p.target.serial ?: id?.serial),
            mode = p.mode,
            name = name,
            brand = id?.brand ?: p.target.manufacturer,
            model = id?.model ?: p.target.product,
            codename = id?.codename,
            androidVersion = id?.androidVersion,
            batteryPercent = health?.battery?.levelPercent,
            batteryHealth = health?.battery?.health,
            batteryTemperatureC = health?.battery?.temperatureC,
            storageFree = data?.let { "${humanSize(it.freeBytes)} free of ${humanSize(it.totalBytes)}" },
            healthWarnings = health?.warnings().orEmpty(),
            unlock = unlock,
            root = root,
            rootManagers = managers.map { it.label },
            integrity = integrity,
            problems = problems.distinct(),
        )
    }

    private fun isStub(id: DeviceIdentity): Boolean =
        id.brand == null && id.model == null && id.codename == null && id.androidVersion == null && id.fingerprint == null

    fun summary(phones: List<PhoneCheckup>): CheckupSummary {
        val notReachable = setOf(CheckupMode.UNAUTHORIZED, CheckupMode.OFFLINE, CheckupMode.NO_PERMISSION, CheckupMode.EDL, CheckupMode.UNKNOWN)
        return CheckupSummary(
            total = phones.size,
            android = phones.count { it.mode.runsAndroid },
            fastboot = phones.count { it.mode == CheckupMode.FASTBOOT },
            recovery = phones.count { it.mode == CheckupMode.RECOVERY || it.mode == CheckupMode.SIDELOAD },
            notReachable = phones.count { it.mode in notReachable },
            rooted = phones.count { it.rooted },
            unlockable = phones.count { it.unlockable },
            needsAttention = phones.count { it.needsAttention },
            ready = phones.count { it.mode.runsAndroid && !it.needsAttention && it.problems.isEmpty() },
        )
    }

    // ----- export -------------------------------------------------------------------------------------

    /** Hides full serials and anything that looks like a password, token or key. */
    fun redact(text: String, knownSerials: Collection<String?>): String {
        var out = SerialMask.replaceKnown(text, knownSerials)
        out = SECRET.replace(out) { m -> m.groupValues[1] + "=[hidden]" }
        return out
    }

    private val SECRET = Regex("(?i)\\b(password|passwd|token|secret|api[_-]?key|superkey)\\s*[=:]\\s*\\S+")

    private fun md(s: String): String = s.replace("|", "\\|").replace("\n", " ").replace("\r", " ")

    fun toMarkdown(report: MultiPhoneReport, knownSerials: Collection<String?> = emptyList()): String {
        val sb = StringBuilder()
        sb.append("# ").append(TITLE).append("\n\n")
        sb.append("- Date and time: ").append(report.generatedAt).append("\n")
        report.summary.lines().forEach { sb.append("- ").append(it).append("\n") }
        sb.append("\n").append(READ_ONLY_NOTE).append(" ").append(INTEGRITY_NOTE).append("\n")
        if (report.phones.isEmpty()) {
            sb.append("\nNo phones were found. Plug a phone in with USB debugging turned on, then check again.\n")
        }
        for (p in report.phones) {
            sb.append("\n## Phone ").append(p.number).append(": ").append(md(p.name)).append("\n\n")
            sb.append("| Check | Result |\n|---|---|\n")
            p.rows().forEach { (k, v) -> sb.append("| ").append(md(k)).append(" | ").append(md(v)).append(" |\n") }
            p.healthWarnings.forEach { sb.append("\n- Warning: ").append(md(it)) }
            if (p.healthWarnings.isNotEmpty()) sb.append("\n")
            p.problems.forEach { sb.append("\n- Could not read everything: ").append(md(it)) }
            if (p.problems.isNotEmpty()) sb.append("\n")
        }
        return redact(sb.toString(), knownSerials)
    }

    val CSV_HEADER = listOf(
        "phone", "name", "serial", "connected_as", "maker", "model", "codename", "android",
        "battery_percent", "battery_health", "battery_temperature_c", "free_storage",
        "unlock_2026", "root", "root_apps", "basic_integrity_estimate", "device_integrity_estimate",
        "strong_integrity_estimate", "needs_attention", "warnings", "problems",
    )

    /**
     * One CSV cell. Quoted when needed, and a cell that starts with =, +, -, @, tab or a carriage
     * return gets a leading apostrophe so a spreadsheet shows it as text instead of running it as a formula.
     */
    private val NUMBER = Regex("""[+-]?\d+(\.\d+)?""")

    fun csvCell(value: String?): String {
        var v = value.orEmpty().replace("\r", " ").replace("\n", " ")
        if (v.isNotEmpty() && (v[0] in "=+-@\t" || v.trimStart().firstOrNull() in setOf('=', '+', '-', '@')) && !NUMBER.matches(v.trim())) v = "'$v"
        val quote = v.any { it == ',' || it == '"' } || v != v.trim()
        return if (quote) "\"" + v.replace("\"", "\"\"") + "\"" else v
    }

    fun toCsv(report: MultiPhoneReport, knownSerials: Collection<String?> = emptyList()): String {
        val sb = StringBuilder()
        fun row(cells: List<String>) { sb.append(cells.joinToString(",") { csvCell(it) }).append("\r\n") }
        row(listOf("# $TITLE"))
        row(listOf("# Date and time", report.generatedAt))
        report.summary.lines().forEach { row(listOf("# $it")) }
        row(listOf("# $READ_ONLY_NOTE $INTEGRITY_NOTE"))
        row(CSV_HEADER)
        for (p in report.phones) {
            row(
                listOf(
                    p.number.toString(), p.name, p.maskedSerial, p.mode.label, p.brand.orEmpty(), p.model.orEmpty(),
                    p.codename.orEmpty(), p.androidVersion.orEmpty(), p.batteryPercent?.toString().orEmpty(),
                    p.batteryHealth.orEmpty(), p.batteryTemperatureC?.let { "%.1f".format(Locale.ROOT, it) }.orEmpty(),
                    p.storageLine, p.unlockLine, p.root.label, p.rootManagers.joinToString("; "),
                    p.integrityLine(IntegrityLevel.BASIC), p.integrityLine(IntegrityLevel.DEVICE), p.integrityLine(IntegrityLevel.STRONG),
                    if (p.needsAttention) "yes" else "no", p.healthWarnings.joinToString(" "), p.problems.joinToString(" "),
                ),
            )
        }
        return redact(sb.toString(), knownSerials)
    }

    /** File name for a saved report, e.g. multi-phone-checkup-20261220-210500.md. */
    fun fileName(stamp: String, extension: String): String =
        "multi-phone-checkup-" + stamp.replace(Regex("[^0-9]"), "").ifBlank { "report" } + "." + extension
}
