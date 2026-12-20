package ai.rootforge.os.troubleshoot

import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class DeviceNotFoundHelperTest {
    private fun target(mode: TargetMode, permission: Boolean = true) = AttachedTarget(
        deviceName = "t", vendorId = 0x18d1, productId = 0x4ee7, mode = mode,
        interfaceId = 0, hasPermission = permission, serial = "S", product = null, manufacturer = null,
    )

    private fun likelyTitle(r: HelperReport) = r.likely?.title

    @Test
    fun nineStepsInOrder() {
        val r = DeviceNotFoundHelper.build(HelperHost.PHONE_APP, emptyList())
        assertEquals(9, r.steps.size)
        assertEquals((1..9).toList(), r.steps.map { it.number })
        assertEquals("Cable and USB port", r.steps[0].title)
        assertEquals("RootForge's own USB permission", r.steps[8].title)
    }

    @Test
    fun nothingPluggedInPointsAtTheCable() {
        for (host in HelperHost.entries) {
            val r = DeviceNotFoundHelper.build(host, emptyList(), if (host == HelperHost.PHONE_APP) null else DesktopScanFacts())
            assertEquals(host.name, "Cable and USB port", likelyTitle(r))
            assertEquals(host.name, 1, r.steps.count { it.state == StepState.LIKELY })
        }
    }

    @Test
    fun phoneAppSkipsComputerOnlySteps() {
        val r = DeviceNotFoundHelper.build(HelperHost.PHONE_APP, emptyList())
        val skip = r.steps.filter { it.state == StepState.NOT_NEEDED }.map { it.number }
        assertEquals(listOf(5, 6, 7), skip)
    }

    @Test
    fun windowsShowsDriverLinksAndLinuxShowsUdevLink() {
        val win = DeviceNotFoundHelper.build(HelperHost.WINDOWS_PC, emptyList(), DesktopScanFacts())
        assertTrue(win.steps[4].links.any { it.url == "https://developer.android.com/studio/run/win-usb" })
        assertTrue(win.steps[4].links.all { it.url.startsWith("https://developer.android.com/") })
        assertEquals(StepState.NOT_NEEDED, win.steps[5].state)
        val linux = DeviceNotFoundHelper.build(HelperHost.LINUX_PC, emptyList(), DesktopScanFacts())
        assertEquals(StepState.NOT_NEEDED, linux.steps[4].state)
        assertTrue(linux.steps[5].links.any { it.url == "https://developer.android.com/studio/run/device" })
    }

    @Test
    fun phoneWithoutUsbPermissionPointsAtAppPermission() {
        val r = DeviceNotFoundHelper.build(HelperHost.PHONE_APP, listOf(target(TargetMode.ADB, permission = false)))
        assertEquals("RootForge's own USB permission", likelyTitle(r))
        assertTrue(r.headline.contains("not been allowed"))
    }

    @Test
    fun unrecognisedUsbDevicePointsAtUsbMode() {
        val r = DeviceNotFoundHelper.build(HelperHost.PHONE_APP, listOf(target(TargetMode.UNKNOWN)))
        assertEquals("USB mode on the phone", likelyTitle(r))
    }

    @Test
    fun desktopUnauthorizedPointsAtTheRsaPrompt() {
        val facts = DesktopScanFacts(adbStates = listOf("unauthorized"))
        val r = DeviceNotFoundHelper.build(HelperHost.LINUX_PC, listOf(target(TargetMode.ADB, permission = false)), facts)
        assertEquals("\"Allow USB debugging?\" prompt", likelyTitle(r))
    }

    @Test
    fun linuxNoPermissionsPointsAtUdev() {
        val facts = DesktopScanFacts(adbStates = listOf("no permissions"))
        val r = DeviceNotFoundHelper.build(HelperHost.LINUX_PC, listOf(target(TargetMode.ADB, permission = false)), facts)
        assertEquals("Linux permissions (udev rules)", likelyTitle(r))
    }

    @Test
    fun offlineOrMissingAdbPointsAtAdbServer() {
        val offline = DeviceNotFoundHelper.build(
            HelperHost.WINDOWS_PC, listOf(target(TargetMode.ADB, permission = false)), DesktopScanFacts(adbStates = listOf("offline")),
        )
        assertEquals("Restart the adb server", likelyTitle(offline))
        val missing = DeviceNotFoundHelper.build(HelperHost.LINUX_PC, emptyList(), DesktopScanFacts(adbFound = false))
        // Nothing seen at all: the cable comes first, adb missing stays a check.
        assertEquals("Cable and USB port", likelyTitle(missing))
    }

    @Test
    fun phoneSeenOverUsbButNotByAdbPointsAtUsbDebugging() {
        val facts = DesktopScanFacts(usbSeen = listOf("18d1:4ee7 Google Inc. Nexus/Pixel"))
        val r = DeviceNotFoundHelper.build(HelperHost.LINUX_PC, emptyList(), facts)
        assertEquals("Developer options and USB debugging", likelyTitle(r))
    }

    @Test
    fun workingPhoneHasNoLikelyCause() {
        val r = DeviceNotFoundHelper.build(HelperHost.PHONE_APP, listOf(target(TargetMode.ADB)))
        assertEquals(null, r.likely)
        assertEquals(StepState.OK, r.steps[0].state)
    }

    @Test
    fun fastbootPhoneMarksFastbootStepOk() {
        val r = DeviceNotFoundHelper.build(HelperHost.PHONE_APP, listOf(target(TargetMode.FASTBOOT)))
        assertEquals(StepState.OK, r.steps[7].state)
    }

    @Test
    fun waitingForAllowPromptCountsAsRsa() {
        val r = DeviceNotFoundHelper.build(
            HelperHost.PHONE_APP, listOf(target(TargetMode.ADB)), linkMessage = "Waiting for you to allow USB debugging on the target",
        )
        assertEquals("\"Allow USB debugging?\" prompt", likelyTitle(r))
    }

    @Test
    fun parsesAdbStates() {
        val out = """
            List of devices attached
            ABC123         device usb:1-2 product:x model:Pixel_8
            DEF456         unauthorized usb:1-3
            GHI789         no permissions (missing udev rules? user is in the plugdev group); see [http://developer.android.com]
            JKL000         offline
        """.trimIndent()
        assertEquals(listOf("device", "unauthorized", "no permissions", "offline"), DesktopScanFacts.adbStatesOf(out))
    }

    @Test
    fun picksPhoneLinesFromLsusb() {
        val out = """
            Bus 001 Device 001: ID 1d6b:0002 Linux Foundation 2.0 root hub
            Bus 001 Device 004: ID 18d1:4ee7 Google Inc. Pixel
            Bus 002 Device 002: ID 046d:c52b Logitech, Inc. Unifying Receiver
        """.trimIndent()
        assertEquals(listOf("18d1:4ee7 Google Inc. Pixel"), DesktopScanFacts.phoneLinesOf(out))
    }
}
