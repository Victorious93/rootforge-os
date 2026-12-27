// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.fastboot

import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastbootReconnectTest {
    private fun phone(
        serial: String?,
        mode: TargetMode = TargetMode.FASTBOOT,
        permission: Boolean = true,
        name: String = serial ?: "usb-1",
    ) = AttachedTarget(
        deviceName = name,
        vendorId = 0x18D1,
        productId = 0x4EE0,
        mode = mode,
        interfaceId = 0,
        hasPermission = permission,
        serial = serial,
        product = "husky",
        manufacturer = "Google",
    )

    @Test
    fun matchingSerialIsTheOnlyCandidate() {
        val match = phone("SER1", name = "usb-a")
        val other = phone("SER2", name = "usb-b")
        assertEquals(listOf(match), FastbootReconnect.candidates(listOf(other, match), "SER1"))
    }

    @Test
    fun aDifferentSerialIsNeverPicked() {
        assertTrue(FastbootReconnect.candidates(listOf(phone("SER2")), "SER1").isEmpty())
        assertFalse(FastbootReconnect.accepts("SER1", "SER2", "SER2"))
    }

    @Test
    fun oneSerialLessFastbootDeviceMayBeOpenedWhenTheSerialWasKnown() {
        val unknown = phone(null, name = "usb-new")
        assertEquals(listOf(unknown), FastbootReconnect.candidates(listOf(unknown), "SER1"))
        assertTrue(FastbootReconnect.accepts("SER1", null, "SER1"))
        assertFalse(FastbootReconnect.accepts("SER1", null, "SER2"))
        assertFalse(FastbootReconnect.accepts("SER1", null, null))
    }

    @Test
    fun twoSerialLessDevicesAreNotGuessed() {
        val a = phone(null, name = "usb-a")
        val b = phone(null, name = "usb-b")
        assertTrue(FastbootReconnect.candidates(listOf(a, b), "SER1").isEmpty())
        assertTrue(FastbootReconnect.candidates(listOf(a, b), null).isEmpty())
    }

    @Test
    fun adbAndDevicesWithoutPermissionAreIgnored() {
        val adb = phone("SER1", mode = TargetMode.ADB)
        val denied = phone("SER1", permission = false, name = "usb-denied")
        assertTrue(FastbootReconnect.candidates(listOf(adb, denied), "SER1").isEmpty())
    }

    @Test
    fun matchingUsbSerialDoesNotNeedFastbootSerialno() {
        assertTrue(FastbootReconnect.accepts("SER1", "SER1", null))
        assertTrue(FastbootReconnect.accepts("SER1", "SER1", "OTHER"))
    }

    @Test
    fun oneUnpermittedFastbootDeviceCanBeOfferedForPermission() {
        val denied = phone(null, permission = false, name = "usb-back")
        assertEquals(denied, FastbootReconnect.permissionTarget(listOf(denied)))
        assertTrue(FastbootReconnect.candidates(listOf(denied), "SER1").isEmpty())
    }

    @Test
    fun twoUnpermittedFastbootDevicesAreNotGuessedForPermission() {
        val a = phone(null, permission = false, name = "usb-a")
        val b = phone(null, permission = false, name = "usb-b")
        assertNull(FastbootReconnect.permissionTarget(listOf(a, b)))
        assertNull(FastbootReconnect.permissionTarget(listOf(phone("SER1", mode = TargetMode.ADB, permission = false))))
        assertNull(FastbootReconnect.permissionTarget(emptyList()))
    }
}
