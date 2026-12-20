// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.integrity

import ai.rootforge.os.device.DeviceIdentityParser
import ai.rootforge.os.root.RootManager
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** How a signal looks for banking, wallet and streaming apps. */
enum class SignalTone { GOOD, CAUTION, BAD, UNKNOWN }

/** One thing RootForge read from the phone, with what it means in plain words. */
data class CheckupSignal(
    val name: String,
    /** What the phone reported, as read. */
    val value: String,
    /** What this means for banking, wallet and streaming apps. */
    val meaning: String,
    val tone: SignalTone,
)

/** The three Play Integrity levels an app can ask Google about. */
enum class IntegrityLevel(val label: String, val plainMeaning: String) {
    BASIC(
        "Basic integrity",
        "The phone looks like a real Android device, not an emulator (a pretend phone running on a computer) or a heavily changed test build.",
    ),
    DEVICE(
        "Device integrity",
        "The phone runs a Google-certified Android build, with the bootloader (the first program that starts the phone) locked and the system unchanged.",
    ),
    STRONG(
        "Strong integrity",
        "A check backed by the phone's security chip. It almost always fails once the bootloader is unlocked, and more banking and wallet apps ask for it in 2026.",
    ),
}

enum class EstimateKind(val label: String) {
    LIKELY_PASS("Likely passes"),
    LIKELY_FAIL("Likely fails"),
    UNSURE("Not sure"),
}

data class LevelEstimate(
    val level: IntegrityLevel,
    val kind: EstimateKind,
    val reasons: List<String>,
)

/** Everything the check-up read and worked out. All of it is an estimate from signals on the phone. */
data class IntegrityCheckup(
    val signals: List<CheckupSignal>,
    val estimates: List<LevelEstimate>,
) {
    /** Label and value lines for the log. */
    fun logLines(): List<String> =
        estimates.map { "${it.level.label}: ${it.kind.label} (estimate)" } +
            signals.map { "${it.name}: ${it.value}" }
}

/**
 * A strictly read-only look at the signs a phone shows that Play Integrity (Google's check that a phone
 * is genuine and unchanged, which banking, wallet and streaming apps ask for) relies on.
 *
 * It never asks Google's server, so every result is an **estimate from device signals**, not a real
 * Play Integrity verdict. It only reads: `getprop`, `getenforce` and `pm list packages`.
 */
object PlayIntegrityCheckup {
    private const val SELINUX_MARK = "---RF-SELINUX---"
    private const val PKGS_MARK = "---RF-PKGS---"

    /** Only read-only commands. Nothing here changes the phone. */
    const val COMMAND = "getprop; echo $SELINUX_MARK; getenforce 2>/dev/null; echo $PKGS_MARK; pm list packages 2>/dev/null"

    const val ESTIMATE_NOTE =
        "Every result here is an estimate from signs read on the phone. It is not a live answer from Google's Play Integrity server. " +
            "Getting that real answer needs a Google Play Console project and a key set up by the app maker, which RootForge does not have, " +
            "and only an app can ask for its own phone. The real answer can differ from this estimate."

    const val READ_ONLY_NOTE = "This check only reads. It changes nothing on the phone."

    const val HONEST_LIMIT =
        "Unlocking the bootloader breaks the hardware-backed checks. The only official way to get them back is to return the phone to its " +
            "maker's original software and lock the bootloader again, and only when that is safe for your phone: locking again wipes all data, " +
            "and on some phones it can stop the phone from starting if the software is not fully original."

    const val PATCH_OLD_MONTHS = 12L

    /**
     * For a check run by the phone app on its own phone: Android hides most other apps from an app,
     * so a short or empty app list cannot prove that a root app or Google Play Services is missing.
     * Below [MIN_TRUSTED_PACKAGES] entries the app list is treated as not readable (shown as Unknown).
     */
    const val MIN_TRUSTED_PACKAGES = 30

    fun dropUntrustedPackageList(output: String): String {
        if (PKGS_MARK !in output) return output
        val pkgs = output.substringAfter(PKGS_MARK).lineSequence().count { it.trim().startsWith("package:") }
        return if (pkgs < MIN_TRUSTED_PACKAGES) output.substringBefore(PKGS_MARK) + PKGS_MARK + "\n" else output
    }

    fun parse(output: String, today: LocalDate = LocalDate.now()): IntegrityCheckup {
        val props = DeviceIdentityParser.parseGetpropDump(output.substringBefore(SELINUX_MARK))
        val selinux = output.substringAfter(SELINUX_MARK, "").substringBefore(PKGS_MARK)
            .lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        val packages = output.substringAfter(PKGS_MARK, "")
        return evaluate(props, selinux, packages, today)
    }

    private fun clean(v: String?): String? = v?.trim()?.takeIf { it.isNotEmpty() }

    fun evaluate(
        props: Map<String, String>,
        selinuxRaw: String?,
        packageListOutput: String,
        today: LocalDate = LocalDate.now(),
    ): IntegrityCheckup {
        val signals = mutableListOf<CheckupSignal>()

        // Bootloader lock
        val flashLocked = when (clean(props["ro.boot.flash.locked"])?.lowercase()) {
            "1", "true", "yes" -> true
            "0", "false", "no" -> false
            else -> null
        }
        val vbmeta = clean(props["ro.boot.vbmeta.device_state"])?.lowercase()
        val vbmetaLocked = when (vbmeta) { "locked" -> true; "unlocked" -> false; else -> null }
        val vbs = clean(props["ro.boot.verifiedbootstate"])?.lowercase()
        val locked: Boolean? = when {
            flashLocked == false || vbmetaLocked == false || vbs == "orange" -> false
            flashLocked == true || vbmetaLocked == true || vbs == "green" || vbs == "yellow" -> true
            else -> null
        }
        signals += CheckupSignal(
            "Bootloader lock",
            when (locked) { true -> "Locked"; false -> "Unlocked"; null -> "Unknown" } +
                listOfNotNull(
                    clean(props["ro.boot.flash.locked"])?.let { "flash.locked=$it" },
                    vbmeta?.let { "vbmeta.device_state=$it" },
                ).joinToString(prefix = " (", postfix = ")").takeIf { it != " ()" }.orEmpty(),
            when (locked) {
                true -> "The bootloader is locked, which is what banking and wallet apps expect."
                false -> "The bootloader is unlocked. Device and Strong integrity usually fail on an unlocked phone."
                null -> "The phone did not say whether its bootloader is locked."
            },
            when (locked) { true -> SignalTone.GOOD; false -> SignalTone.BAD; null -> SignalTone.UNKNOWN },
        )

        // Verified boot colour
        signals += CheckupSignal(
            "Verified boot state",
            vbs ?: "Unknown",
            when (vbs) {
                "green" -> "Green: the phone checked its own software at start-up and it is the maker's original, signed software."
                "yellow" -> "Yellow: the bootloader is locked, but with a key that is not the maker's, so the software is not the original."
                "orange" -> "Orange: the bootloader is unlocked, so start-up software is not fully trusted."
                "red" -> "Red: the start-up check found changed or broken software."
                else -> "The phone did not report its verified boot state (the colour that says whether start-up software was checked)."
            },
            when (vbs) { "green" -> SignalTone.GOOD; "yellow" -> SignalTone.CAUTION; "orange", "red" -> SignalTone.BAD; else -> SignalTone.UNKNOWN },
        )

        // SELinux
        val selinux = clean(selinuxRaw)?.lowercase()?.takeIf { it in setOf("enforcing", "permissive", "disabled") }
        signals += CheckupSignal(
            "SELinux mode",
            selinux?.replaceFirstChar { it.uppercase() } ?: "Unknown",
            when (selinux) {
                "enforcing" -> "Enforcing: Android's built-in security rules are switched on, as on a normal phone."
                "permissive" -> "Permissive: Android's security rules only warn instead of blocking. Banking apps treat this as a changed system."
                "disabled" -> "Disabled: Android's security rules are switched off."
                else -> "The phone did not report its SELinux mode (Android's built-in security rules)."
            },
            when (selinux) { "enforcing" -> SignalTone.GOOD; "permissive", "disabled" -> SignalTone.BAD; else -> SignalTone.UNKNOWN },
        )

        // Build tags
        val tags = clean(props["ro.build.tags"])?.lowercase()
        signals += CheckupSignal(
            "Build signature",
            tags ?: "Unknown",
            when {
                tags == null -> "The phone did not report its build signature."
                tags.contains("release-keys") -> "release-keys: the software was signed with the maker's release key, as sold."
                tags.contains("test-keys") || tags.contains("dev-keys") -> "$tags: the software was signed with a public test key, which usually means a custom or home-made build."
                else -> "The build signature is $tags."
            },
            when {
                tags == null -> SignalTone.UNKNOWN
                tags.contains("release-keys") -> SignalTone.GOOD
                tags.contains("test-keys") || tags.contains("dev-keys") -> SignalTone.BAD
                else -> SignalTone.CAUTION
            },
        )

        // Debuggable
        val debuggable = when (clean(props["ro.debuggable"])?.lowercase()) { "1", "true" -> true; "0", "false" -> false; else -> null }
        signals += CheckupSignal(
            "Debug build",
            when (debuggable) { true -> "Yes (ro.debuggable=1)"; false -> "No"; null -> "Unknown" },
            when (debuggable) {
                true -> "This is a debug build, which lets apps and tools inspect the system more freely. Banking apps see it as not a normal retail build."
                false -> "This is not a debug build, as on a normal retail phone."
                null -> "The phone did not say whether it is a debug build."
            },
            when (debuggable) { true -> SignalTone.BAD; false -> SignalTone.GOOD; null -> SignalTone.UNKNOWN },
        )

        // Emulator
        val hardware = (clean(props["ro.hardware"]) ?: clean(props["ro.boot.hardware"]))?.lowercase()
        val emulator = clean(props["ro.kernel.qemu"]) == "1" ||
            hardware in setOf("goldfish", "ranchu", "vbox86", "cutf_cvm") ||
            clean(props["ro.build.characteristics"])?.lowercase()?.contains("emulator") == true

        // Android version
        val release = clean(props["ro.build.version.release"])
        val sdk = clean(props["ro.build.version.sdk"])?.toIntOrNull()
        signals += CheckupSignal(
            "Android version",
            listOfNotNull(release?.let { "Android $it" }, sdk?.let { "API $it" }).joinToString(", ").ifBlank { "Unknown" } +
                if (emulator) " (emulator)" else "",
            if (emulator) {
                "This looks like an emulator, a pretend phone running on a computer. Emulators usually fail Play Integrity."
            } else {
                "On Android 13 and newer, Device and Strong integrity rely on proof from the phone's security chip, which an unlocked bootloader breaks."
            },
            if (emulator) SignalTone.BAD else if (release == null && sdk == null) SignalTone.UNKNOWN else SignalTone.GOOD,
        )

        // Security patch age
        val patchRaw = clean(props["ro.build.version.security_patch"])
        val patch = patchRaw?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val patchMonths = patch?.let { ChronoUnit.MONTHS.between(it, today) }
        val patchOld = patchMonths != null && patchMonths >= PATCH_OLD_MONTHS
        signals += CheckupSignal(
            "Security patch",
            when {
                patch == null -> patchRaw ?: "Unknown"
                patchMonths!! < 0 -> "$patchRaw (dated in the future)"
                else -> "$patchRaw (about $patchMonths month${if (patchMonths == 1L) "" else "s"} old)"
            },
            when {
                patch == null -> "The phone did not report its security patch date."
                patchOld -> "The security patch is a year or more old. Strong integrity needs a recent security update."
                patchMonths!! >= 3 -> "The security patch is a few months old. Newer is better for security checks."
                else -> "The security patch is recent."
            },
            when {
                patch == null -> SignalTone.UNKNOWN
                patchOld -> SignalTone.BAD
                patchMonths!! >= 3 -> SignalTone.CAUTION
                else -> SignalTone.GOOD
            },
        )

        // Root managers
        val installed = DeviceIdentityParser.managersFromPm(packageListOutput)
        val rootFound = installed.isNotEmpty()
        signals += CheckupSignal(
            "Root app installed",
            if (rootFound) installed.joinToString(", ") { it.label } else if (packageListOutput.isBlank()) "Unknown" else "None found",
            when {
                rootFound -> "A root app (an app that gives full control of the phone) is installed. Banking and wallet apps often refuse to run on rooted phones."
                packageListOutput.isBlank() -> "The list of installed apps could not be read, so RootForge cannot tell if a root app is installed."
                else -> "No Magisk, KernelSU, APatch or Kitsune Mask app was found. A hidden or renamed root app would not show up here."
            },
            when {
                rootFound -> SignalTone.BAD
                packageListOutput.isBlank() -> SignalTone.UNKNOWN
                else -> SignalTone.GOOD
            },
        )

        // Google Play Services
        val gms: Boolean? = if (packageListOutput.isBlank()) null else packageListOutput.lineSequence().any { it.trim() == "package:com.google.android.gms" }
        signals += CheckupSignal(
            "Google Play Services",
            when (gms) { true -> "Installed"; false -> "Not installed"; null -> "Unknown" },
            when (gms) {
                true -> "Google Play Services is installed. Apps use it to ask Google for a Play Integrity answer."
                false -> "Google Play Services is not installed, so apps cannot get a Play Integrity answer on this phone."
                null -> "The list of installed apps could not be read, so RootForge cannot tell if Google Play Services is installed."
            },
            when (gms) { true -> SignalTone.GOOD; false -> SignalTone.BAD; null -> SignalTone.UNKNOWN },
        )

        val testKeys = tags != null && (tags.contains("test-keys") || tags.contains("dev-keys"))
        val selinuxLoose = selinux == "permissive" || selinux == "disabled"
        val customRom = vbs == "yellow" || vbs == "red"

        val basic = run {
            val fail = mutableListOf<String>()
            if (emulator) fail += "The phone looks like an emulator."
            if (debuggable == true) fail += "It is a debug build."
            if (testKeys) fail += "It is signed with a public test key."
            if (selinux == "disabled") fail += "SELinux is switched off."
            if (gms == false) fail += "Google Play Services is not installed."
            val unsure = mutableListOf<String>()
            if (debuggable == null && tags == null) unsure += "The build type could not be read."
            if (selinuxLoose && selinux == "permissive") unsure += "SELinux is permissive, which can make Basic integrity fail."
            when {
                fail.isNotEmpty() -> LevelEstimate(IntegrityLevel.BASIC, EstimateKind.LIKELY_FAIL, fail)
                unsure.isNotEmpty() -> LevelEstimate(IntegrityLevel.BASIC, EstimateKind.UNSURE, unsure)
                else -> LevelEstimate(IntegrityLevel.BASIC, EstimateKind.LIKELY_PASS, listOf("Nothing read suggests an emulator or a test build. Unlocked or rooted phones often still pass Basic integrity."))
            }
        }

        val device = run {
            val fail = mutableListOf<String>()
            if (locked == false) fail += "The bootloader is unlocked."
            if (customRom) fail += "Verified boot is $vbs, so the software is not the maker's original."
            if (testKeys) fail += "The software is signed with a public test key."
            if (debuggable == true) fail += "It is a debug build."
            if (selinuxLoose) fail += "SELinux is not enforcing."
            if (rootFound) fail += "A root app is installed."
            if (emulator) fail += "The phone looks like an emulator."
            if (gms == false) fail += "Google Play Services is not installed."
            val unsure = mutableListOf<String>()
            if (locked == null) unsure += "The bootloader lock state could not be read."
            if (vbs == null) unsure += "The verified boot state could not be read."
            if (tags == null) unsure += "The build signature could not be read."
            when {
                fail.isNotEmpty() -> LevelEstimate(IntegrityLevel.DEVICE, EstimateKind.LIKELY_FAIL, fail)
                unsure.isNotEmpty() -> LevelEstimate(IntegrityLevel.DEVICE, EstimateKind.UNSURE, unsure)
                else -> LevelEstimate(IntegrityLevel.DEVICE, EstimateKind.LIKELY_PASS, listOf("The bootloader is locked, verified boot is normal and no root app was found. Google also checks that the build is certified, which this estimate cannot see."))
            }
        }

        val strong = run {
            val fail = device.reasons.filter { device.kind == EstimateKind.LIKELY_FAIL }.toMutableList()
            if (patchOld) fail += "The security patch is a year or more old."
            if (locked == false && fail.none { it.contains("Strong") }) fail += "Strong integrity is backed by the security chip and almost always fails on an unlocked bootloader."
            when {
                fail.isNotEmpty() -> LevelEstimate(IntegrityLevel.STRONG, EstimateKind.LIKELY_FAIL, fail.distinct())
                device.kind == EstimateKind.UNSURE -> LevelEstimate(IntegrityLevel.STRONG, EstimateKind.UNSURE, device.reasons)
                patch == null -> LevelEstimate(IntegrityLevel.STRONG, EstimateKind.UNSURE, listOf("The security patch date could not be read, and Strong integrity needs a recent update."))
                else -> LevelEstimate(IntegrityLevel.STRONG, EstimateKind.LIKELY_PASS, listOf("The bootloader is locked, the system looks original and the security patch is recent. Only Google's server can confirm Strong integrity."))
            }
        }

        return IntegrityCheckup(signals, listOf(basic, device, strong))
    }

    /** Every piece of text the check-up can show, for the safety test. */
    fun allFixedText(): List<String> = listOf(ESTIMATE_NOTE, READ_ONLY_NOTE, HONEST_LIMIT) +
        IntegrityLevel.entries.flatMap { listOf(it.label, it.plainMeaning) } + EstimateKind.entries.map { it.label } +
        RootManager.entries.map { it.label }
}
