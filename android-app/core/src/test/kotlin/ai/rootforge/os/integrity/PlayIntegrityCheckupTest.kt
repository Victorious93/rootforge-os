// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.integrity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PlayIntegrityCheckupTest {
    private val today = LocalDate.of(2026, 12, 20)

    private fun dump(props: Map<String, String>, selinux: String?, packages: List<String>?): String = buildString {
        props.forEach { (k, v) -> appendLine("[$k]: [$v]") }
        appendLine("---RF-SELINUX---")
        selinux?.let { appendLine(it) }
        appendLine("---RF-PKGS---")
        packages?.forEach { appendLine("package:$it") }
    }

    private fun stock() = mapOf(
        "ro.boot.verifiedbootstate" to "green",
        "ro.boot.flash.locked" to "1",
        "ro.boot.vbmeta.device_state" to "locked",
        "ro.debuggable" to "0",
        "ro.build.tags" to "release-keys",
        "ro.build.version.release" to "16",
        "ro.build.version.sdk" to "36",
        "ro.build.version.security_patch" to "2026-12-01",
        "ro.hardware" to "qcom",
    )

    private fun IntegrityCheckup.kind(level: IntegrityLevel) = estimates.first { it.level == level }.kind
    private fun IntegrityCheckup.signal(name: String) = signals.first { it.name == name }

    @Test
    fun stockLockedGreenLikelyPassesAllThree() {
        val c = PlayIntegrityCheckup.parse(dump(stock(), "Enforcing", listOf("com.google.android.gms", "com.android.chrome")), today)
        assertEquals(EstimateKind.LIKELY_PASS, c.kind(IntegrityLevel.BASIC))
        assertEquals(EstimateKind.LIKELY_PASS, c.kind(IntegrityLevel.DEVICE))
        assertEquals(EstimateKind.LIKELY_PASS, c.kind(IntegrityLevel.STRONG))
        assertEquals(SignalTone.GOOD, c.signal("Bootloader lock").tone)
        assertTrue(c.signal("Bootloader lock").value.startsWith("Locked"))
        assertEquals(SignalTone.GOOD, c.signal("Security patch").tone)
    }

    @Test
    fun unlockedOrangeFailsDeviceAndStrong() {
        val props = stock() + mapOf(
            "ro.boot.verifiedbootstate" to "orange",
            "ro.boot.flash.locked" to "0",
            "ro.boot.vbmeta.device_state" to "unlocked",
        )
        val c = PlayIntegrityCheckup.parse(dump(props, "Enforcing", listOf("com.google.android.gms")), today)
        assertEquals(EstimateKind.LIKELY_PASS, c.kind(IntegrityLevel.BASIC))
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.DEVICE))
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.STRONG))
        assertTrue(c.estimates.first { it.level == IntegrityLevel.DEVICE }.reasons.any { it.contains("unlocked") })
        assertEquals(SignalTone.BAD, c.signal("Verified boot state").tone)
    }

    @Test
    fun rootedWithPermissiveSelinuxFailsDeviceAndStrong() {
        val c = PlayIntegrityCheckup.parse(
            dump(stock(), "Permissive", listOf("com.google.android.gms", "com.topjohnwu.magisk")), today,
        )
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.DEVICE))
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.STRONG))
        assertEquals("Magisk", c.signal("Root app installed").value)
        assertEquals(SignalTone.BAD, c.signal("SELinux mode").tone)
    }

    @Test
    fun testKeysCustomRomFails() {
        val props = stock() + mapOf(
            "ro.build.tags" to "test-keys",
            "ro.boot.verifiedbootstate" to "yellow",
        )
        val c = PlayIntegrityCheckup.parse(dump(props, "Enforcing", listOf("com.google.android.gms")), today)
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.BASIC))
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.DEVICE))
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.STRONG))
    }

    @Test
    fun missingPropertiesAreUnknownAndUnsure() {
        val c = PlayIntegrityCheckup.parse(dump(emptyMap(), null, null), today)
        assertEquals(EstimateKind.UNSURE, c.kind(IntegrityLevel.BASIC))
        assertEquals(EstimateKind.UNSURE, c.kind(IntegrityLevel.DEVICE))
        assertEquals(EstimateKind.UNSURE, c.kind(IntegrityLevel.STRONG))
        assertTrue(c.signals.all { it.tone == SignalTone.UNKNOWN || it.name == "Android version" })
        assertEquals("Unknown", c.signal("Bootloader lock").value)
        assertEquals("Unknown", c.signal("SELinux mode").value)
    }

    @Test
    fun oldSecurityPatchFailsStrongOnly() {
        val c = PlayIntegrityCheckup.parse(
            dump(stock() + mapOf("ro.build.version.security_patch" to "2025-06-01"), "Enforcing", listOf("com.google.android.gms")), today,
        )
        assertEquals(EstimateKind.LIKELY_PASS, c.kind(IntegrityLevel.DEVICE))
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.STRONG))
    }

    @Test
    fun missingPlayServicesFails() {
        val c = PlayIntegrityCheckup.parse(dump(stock(), "Enforcing", listOf("com.android.chrome")), today)
        assertEquals("Not installed", c.signal("Google Play Services").value)
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.DEVICE))
    }

    @Test
    fun emulatorFailsBasic() {
        val c = PlayIntegrityCheckup.parse(
            dump(stock() + mapOf("ro.kernel.qemu" to "1", "ro.hardware" to "ranchu"), "Enforcing", listOf("com.google.android.gms")), today,
        )
        assertEquals(EstimateKind.LIKELY_FAIL, c.kind(IntegrityLevel.BASIC))
    }

    @Test
    fun shortLocalAppListIsUnknownNotMissing() {
        val short = dump(stock(), "Enforcing", listOf("com.android.chrome"))
        val c = PlayIntegrityCheckup.parse(PlayIntegrityCheckup.dropUntrustedPackageList(short), today)
        assertEquals("Unknown", c.signal("Google Play Services").value)
        assertEquals("Unknown", c.signal("Root app installed").value)
        val full = dump(stock(), "Enforcing", (1..40).map { "com.example.app$it" } + "com.google.android.gms")
        assertEquals(full, PlayIntegrityCheckup.dropUntrustedPackageList(full))
    }

    @Test
    fun commandIsReadOnly() {
        val cmd = PlayIntegrityCheckup.COMMAND
        listOf("setenforce", "setprop", " pm install", " pm uninstall", "rm ", "flash", "> /", ">>").forEach {
            assertFalse("command contains $it", cmd.contains(it))
        }
        assertTrue(cmd.startsWith("getprop;"))
    }

    @Test
    fun noSpoofingTextOrLinks() {
        val outputs = listOf(
            PlayIntegrityCheckup.parse(dump(stock(), "Enforcing", listOf("com.google.android.gms")), today),
            PlayIntegrityCheckup.parse(dump(stock() + mapOf("ro.boot.verifiedbootstate" to "orange", "ro.boot.flash.locked" to "0"), "Permissive", listOf("me.weishu.kernelsu")), today),
            PlayIntegrityCheckup.parse(dump(emptyMap(), null, null), today),
        )
        val texts = PlayIntegrityCheckup.allFixedText() + outputs.flatMap { c ->
            c.logLines() + c.signals.flatMap { listOf(it.name, it.value, it.meaning) } + c.estimates.flatMap { it.reasons }
        }
        val banned = listOf(
            "spoof", "keybox", "trickystore", "tricky store", "play integrity fix", "pif", "shamiko", "bypass",
            "hide root", "hiding", "http://", "https://", "github.com",
        )
        for (t in texts) for (b in banned) {
            assertFalse("'$b' found in: $t", t.lowercase().contains(b))
        }
        assertTrue(PlayIntegrityCheckup.ESTIMATE_NOTE.contains("estimate from signs read on the phone"))
        assertTrue(PlayIntegrityCheckup.HONEST_LIMIT.contains("lock the bootloader again"))
    }
}
