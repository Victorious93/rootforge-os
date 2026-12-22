// Licensed under the Apache License, Version 2.0.
package ai.rootforge.os.troubleshoot

import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode

/** Where RootForge is running, which decides which steps apply. */
enum class HelperHost(val label: String) {
    /** The Android phone app talking USB directly (USB host / OTG). */
    PHONE_APP("this phone"),
    LINUX_PC("this Linux computer"),
    WINDOWS_PC("this Windows computer"),
    MAC_PC("this Mac"),
}

/** What the helper could tell about one step from what RootForge can see. */
enum class StepState(val label: String) {
    OK("Looks OK"),
    LIKELY("Likely cause"),
    CHECK("Check this"),
    NOT_NEEDED("Not needed here"),
}

data class HelperLink(val label: String, val url: String)

data class HelperStep(
    val number: Int,
    val title: String,
    val detail: String,
    val state: StepState,
    val links: List<HelperLink> = emptyList(),
)

/**
 * What a desktop scan saw, kept apart from the device list because adb states such as
 * "unauthorized" or "no permissions" are folded into one flag there.
 */
data class DesktopScanFacts(
    /** Raw adb device states, one per phone line (for example "unauthorized"). */
    val adbStates: List<String> = emptyList(),
    val adbFound: Boolean = true,
    val fastbootFound: Boolean = true,
    /** Phone-like USB devices seen by lsusb (Linux only), as "vvvv:pppp name". */
    val usbSeen: List<String> = emptyList(),
) {
    companion object {
        private val KNOWN_STATES = setOf(
            "device", "unauthorized", "offline", "recovery", "sideload", "bootloader", "authorizing", "connecting",
        )

        /** States from the output of an adb device listing. */
        fun adbStatesOf(adbDevicesOutput: String): List<String> =
            adbDevicesOutput.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") }
                .mapNotNull { line ->
                    val parts = line.split(Regex("\\s+"), limit = 3)
                    if (parts.size < 2) return@mapNotNull null
                    val rest = if (parts.size == 3) parts[2] else ""
                    if (parts[1] == "no") {
                        if (rest.startsWith("permissions")) "no permissions" else null
                    } else {
                        parts[1].takeIf { it in KNOWN_STATES }
                    }
                }
                .toList()

        private val PHONE_WORDS = listOf(
            "android", "google", "samsung", "xiaomi", "oneplus", "oppo", "vivo", "motorola", "sony",
            "huawei", "nothing", "qualcomm", "mediatek", "fastboot", "adb",
        )

        /** lsusb lines that look like a phone, so a phone the computer sees over USB but adb does not is noticed. */
        fun phoneLinesOf(lsusbOutput: String): List<String> =
            lsusbOutput.lineSequence()
                .map { it.trim() }
                .filter { line -> line.startsWith("Bus ") && PHONE_WORDS.any { line.contains(it, ignoreCase = true) } }
                .map { it.substringAfter("ID ", it) }
                .toList()
    }
}

data class HelperReport(
    val headline: String,
    val steps: List<HelperStep>,
) {
    val likely: HelperStep? get() = steps.firstOrNull { it.state == StepState.LIKELY }
}

/**
 * "Why isn't my phone showing up?": an ordered checklist that uses what RootForge can
 * already see (attached USB devices, permissions, adb states) to point at the likely cause.
 * Pure logic: no device, process or network access, so it is unit tested.
 */
object DeviceNotFoundHelper {
    const val TITLE = "Why isn't my phone showing up?"

    val GOOGLE_USB_DRIVER = HelperLink("Google USB driver (Windows)", "https://developer.android.com/studio/run/win-usb")
    val OEM_USB_DRIVERS = HelperLink("Phone makers' USB drivers (Windows)", "https://developer.android.com/studio/run/oem-usb")
    val LINUX_USB_SETUP = HelperLink("Linux USB setup: plugdev group and udev rules", "https://developer.android.com/studio/run/device")
    val PLATFORM_TOOLS = HelperLink("Google platform-tools (adb and fastboot)", "https://developer.android.com/tools/releases/platform-tools")

    fun build(
        host: HelperHost,
        targets: List<AttachedTarget>,
        desktop: DesktopScanFacts? = null,
        linkMessage: String? = null,
    ): HelperReport {
        val phone = host == HelperHost.PHONE_APP
        val here = if (phone) "phone" else "computer"
        val usable = targets.filter { it.mode != TargetMode.UNKNOWN && it.hasPermission }
        val unrecognised = targets.filter { it.mode == TargetMode.UNKNOWN }
        val needsPermission = targets.filter { it.mode != TargetMode.UNKNOWN && !it.hasPermission }
        val states = desktop?.adbStates.orEmpty()
        val unauthorized = states.any { it == "unauthorized" || it == "authorizing" }
        val noPermissions = states.any { it == "no permissions" }
        val offline = states.any { it == "offline" || it == "connecting" }
        val waitingRsa = linkMessage?.contains("allow USB debugging", ignoreCase = true) == true
        val fastbootSeen = targets.any { it.mode == TargetMode.FASTBOOT }
        val usbSeen = desktop?.usbSeen?.isNotEmpty() == true
        val nothingSeen = targets.isEmpty() && !usbSeen

        data class Draft(val title: String, val detail: String, val state: StepState, val links: List<HelperLink> = emptyList())
        val drafts = mutableListOf<Draft>()

        // 1. Cable and port
        drafts += Draft(
            "Cable and USB port",
            if (phone) {
                "Use a cable that carries data, not a charge-only cable. Plug it into this phone through a USB-C OTG adapter if this phone does not switch to USB host by itself. Try another cable and, on a hub, a powered port."
            } else {
                "Use a cable that carries data, not a charge-only cable. Plug straight into the computer, not a hub, and try another port and another cable."
            },
            if (nothingSeen) StepState.LIKELY else StepState.OK,
        )

        // 2. USB mode on the phone
        drafts += Draft(
            "USB mode on the phone",
            "Unlock the phone, pull down the notification shade, tap the USB notification and pick File transfer. A phone set to charging only may not offer ADB.",
            when {
                unrecognised.isNotEmpty() && usable.isEmpty() -> StepState.LIKELY
                usable.isNotEmpty() -> StepState.OK
                else -> StepState.CHECK
            },
        )

        // 3. Developer options and USB debugging
        drafts += Draft(
            "Developer options and USB debugging",
            "On the phone open Settings > About phone and tap Build number seven times. Then open Settings > System > Developer options and turn on USB debugging.",
            when {
                usbSeen && targets.isEmpty() -> StepState.LIKELY
                usable.isNotEmpty() || unauthorized || fastbootSeen -> StepState.OK
                else -> StepState.CHECK
            },
        )

        // 4. RSA prompt
        drafts += Draft(
            "\"Allow USB debugging?\" prompt",
            "The first time a phone meets this " + here + ", it asks \"Allow USB debugging?\". Unlock the phone and tap Allow. If the prompt never shows, turn USB debugging off and on, or use Revoke USB debugging authorizations, then replug.",
            if (unauthorized || waitingRsa) StepState.LIKELY else if (usable.isNotEmpty()) StepState.OK else StepState.CHECK,
        )

        // 5. Windows drivers
        drafts += if (host == HelperHost.WINDOWS_PC) {
            Draft(
                "Windows drivers",
                "Windows needs a driver for the phone. Install Google's USB driver, or the driver from the phone maker. If the phone shows in Device Manager with a yellow mark, update its driver there.",
                StepState.CHECK,
                listOf(GOOGLE_USB_DRIVER, OEM_USB_DRIVERS),
            )
        } else {
            Draft("Windows drivers", "Only needed on Windows.", StepState.NOT_NEEDED)
        }

        // 6. Linux udev rules or permissions
        drafts += if (host == HelperHost.LINUX_PC) {
            Draft(
                "Linux permissions (udev rules)",
                "If adb says \"no permissions\", Linux is blocking USB access. Install the udev rules (Debian/Ubuntu: android-sdk-platform-tools-common), add your user to the plugdev group, log out and back in, then replug.",
                if (noPermissions) StepState.LIKELY else StepState.CHECK,
                listOf(LINUX_USB_SETUP),
            )
        } else {
            Draft("Linux permissions (udev rules)", "Only needed on Linux.", StepState.NOT_NEEDED)
        }

        // 7. adb server restart
        drafts += if (phone) {
            Draft("Restart the adb server", "Not needed in the phone app: it talks USB directly and runs no adb server.", StepState.NOT_NEEDED)
        } else {
            val missing = desktop != null && (!desktop.adbFound || !desktop.fastbootFound)
            Draft(
                "Restart the adb server",
                if (missing) {
                    "adb or fastboot was not found on this computer. Install Google platform-tools and put them on PATH, then scan again."
                } else {
                    "A stuck adb server can hide a phone. Run adb kill-server, then adb start-server, and scan again. Close other programs that run their own adb (Android Studio, phone suites)."
                },
                if (missing || offline) StepState.LIKELY else StepState.CHECK,
                if (missing) listOf(PLATFORM_TOOLS) else emptyList(),
            )
        }

        // 8. Fastboot mode
        drafts += Draft(
            "Fastboot (bootloader) mode",
            "A phone in fastboot mode does not answer adb. That is normal: it shows as Fastboot here. If you expected fastboot and see nothing, boot the phone to the bootloader with its key combo or adb reboot bootloader." +
                if (host == HelperHost.WINDOWS_PC) " On Windows, fastboot also needs the driver from step 5." else "",
            if (fastbootSeen) StepState.OK else StepState.CHECK,
        )

        // 9. App USB permission
        drafts += if (phone) {
            Draft(
                "RootForge's own USB permission",
                "Android asks \"Allow RootForge OS to access this USB device?\" for each phone. If a row says \"needs USB permission\", tap Grant USB access and allow it. If the prompt never appears, unplug and replug.",
                if (needsPermission.isNotEmpty()) StepState.LIKELY else if (usable.isNotEmpty()) StepState.OK else StepState.CHECK,
            )
        } else {
            Draft(
                "Computer permission for the phone",
                "On a computer this is covered by the Linux permissions step or the Windows drivers step above.",
                StepState.NOT_NEEDED,
            )
        }

        // Only one "likely cause": keep the first, downgrade later ones to CHECK.
        var seenLikely = false
        val steps = drafts.mapIndexed { i, d ->
            val st = if (d.state == StepState.LIKELY) {
                if (seenLikely) StepState.CHECK else { seenLikely = true; d.state }
            } else d.state
            HelperStep(i + 1, d.title, d.detail, st, d.links)
        }

        val headline = when {
            needsPermission.isNotEmpty() && phone -> "A phone is plugged in, but RootForge has not been allowed to use it yet."
            unauthorized || waitingRsa -> "A phone is plugged in, but it has not allowed USB debugging for this " + here + " yet."
            noPermissions -> "A phone is plugged in, but Linux is blocking access to it."
            offline -> "A phone is plugged in, but adb reports it offline."
            unrecognised.isNotEmpty() && usable.isEmpty() -> "Something is plugged in, but it is not offering ADB, fastboot or EDL."
            usable.isNotEmpty() -> "A phone is showing up. Use these steps if another phone is missing."
            usbSeen -> "A phone-like USB device is plugged in, but adb and fastboot do not list it."
            else -> "No phone is detected. Work through these steps in order."
        }
        return HelperReport(headline, steps)
    }
}
