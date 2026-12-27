// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.fastboot

import ai.rootforge.os.usb.AttachedTarget
import ai.rootforge.os.usb.TargetMode

/**
 * Picks the phone that just rebooted into fastboot. A reboot drops the USB
 * handle; the waiter must open the same phone again, not whichever device
 * happens to appear. A device whose USB serial is present and different is
 * never a match. When the serial is unknown, a match is returned only if
 * exactly one permitted fastboot device is attached. After a reboot Android
 * revokes the temporary USB grant, and the serial cannot be read until the
 * user allows access again, so a single unpermitted fastboot device may be
 * offered for a permission prompt.
 */
object FastbootReconnect {
    fun serialOrNull(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }

    /**
     * Fastboot devices that could be the phone identified by [wantSerial].
     * Empty when the choice would be a guess.
     */
    fun candidates(targets: List<AttachedTarget>, wantSerial: String?): List<AttachedTarget> {
        val ready = targets.filter { it.mode == TargetMode.FASTBOOT && it.hasPermission }
        val want = serialOrNull(wantSerial)
        if (want == null) return if (ready.size == 1) ready else emptyList()
        val same = ready.filter { serialOrNull(it.serial) == want }
        if (same.isNotEmpty()) return same
        val unknown = ready.filter { serialOrNull(it.serial) == null }
        return if (unknown.size == 1 && ready.size == 1) unknown else emptyList()
    }

    /**
     * The one fastboot device that still needs USB permission after a reboot.
     * Empty when none are waiting, or when more than one unpermitted fastboot
     * device is attached (asking for the wrong phone would be a guess). A
     * permitted candidate already found by [candidates] wins: this is only
     * used when that list is empty.
     */
    fun permissionTarget(targets: List<AttachedTarget>): AttachedTarget? =
        targets.filter { it.mode == TargetMode.FASTBOOT && !it.hasPermission }.singleOrNull()

    /**
     * True when the opened phone is the one that rebooted. A matching USB
     * serial is enough. If USB did not report a serial, fastboot `serialno`
     * must match. If [wantSerial] is unknown, any opened phone is accepted
     * only because [candidates] already required a single device.
     */
    fun accepts(wantSerial: String?, usbSerial: String?, fastbootSerial: String?): Boolean {
        val want = serialOrNull(wantSerial) ?: return true
        val usb = serialOrNull(usbSerial)
        if (usb != null) return usb == want
        val live = serialOrNull(fastbootSerial)
        return live != null && live == want
    }
}
