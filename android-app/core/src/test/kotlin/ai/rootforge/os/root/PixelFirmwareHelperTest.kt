// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.root

import ai.rootforge.os.device.DeviceIdentity
import ai.rootforge.os.usb.TargetMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelFirmwareHelperTest {
    private fun tempDir(): File = Files.createTempDirectory("pixel-helper-test").toFile()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(f: File): String = sha256(f.readBytes())

    /** A minimal valid Android boot image (header version 4, small ramdisk). */
    private fun fakeBootImage(seed: Int = 1, size: Int = 12_288): ByteArray {
        val b = ByteArray(size) { ((it * 7 + seed) % 251).toByte() }
        "ANDROID!".toByteArray(Charsets.US_ASCII).copyInto(b, 0)
        fun putInt(off: Int, v: Int) {
            b[off] = (v and 0xFF).toByte()
            b[off + 1] = ((v shr 8) and 0xFF).toByte()
            b[off + 2] = ((v shr 16) and 0xFF).toByte()
            b[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        putInt(8, 100) // kernel size
        putInt(12, 200) // ramdisk size
        putInt(40, 4) // header version
        putInt(1580, 0) // v4 signature size
        return b
    }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Official-style factory image: outer zip with a folder holding image-<codename>-<build>.zip. */
    private fun factoryZip(
        codename: String = "husky",
        build: String = "ap2a.240805.005",
        inner: Map<String, ByteArray> = mapOf(
            "boot.img" to fakeBootImage(2),
            "init_boot.img" to fakeBootImage(3),
            "vendor_boot.img" to fakeBootImage(4),
        ),
        extraOuter: Map<String, ByteArray> = emptyMap(),
        folder: Boolean = true,
    ): ByteArray {
        val prefix = if (folder) "$codename-$build/" else ""
        val outer = linkedMapOf<String, ByteArray>(
            "${prefix}flash-all.sh" to "#!/bin/sh\n".toByteArray(),
            "${prefix}bootloader-$codename-x.img" to ByteArray(64),
            "${prefix}image-$codename-$build.zip" to zip(inner),
        )
        outer.putAll(extraOuter)
        return zip(outer)
    }

    private fun writeZip(dir: File, name: String, bytes: ByteArray): File = File(dir, name).apply { writeBytes(bytes) }

    // ---- codename -> boot / init_boot ----

    @Test
    fun pixel7AndNewerUseInitBootPixel6AndOlderUseBoot() {
        for (c in listOf("panther", "cheetah", "lynx", "felix", "tangorpro", "shiba", "husky", "akita", "tokay", "caiman", "komodo", "comet", "tegu", "frankel", "stallion", "cubs")) {
            val m = PixelFirmwareHelper.modelFor(c)
            assertNotNull(c, m)
            assertEquals(c, "init_boot", m!!.stockPartition)
            assertEquals(c, "init_boot.img", m.stockImageName)
        }
        for (c in listOf("sailfish", "marlin", "walleye", "taimen", "blueline", "crosshatch", "sargo", "bonito", "flame", "coral", "sunfish", "bramble", "redfin", "barbet", "oriole", "raven", "bluejay")) {
            val m = PixelFirmwareHelper.modelFor(c)
            assertNotNull(c, m)
            assertEquals(c, "boot", m!!.stockPartition)
        }
        assertEquals("husky", PixelFirmwareHelper.modelFor(" HUSKY ")!!.codename)
        assertNull(PixelFirmwareHelper.modelFor("dm1q"))
        assertNull(PixelFirmwareHelper.modelFor(null))
    }

    @Test
    fun describesConnectedPixelFromCodenameAndFingerprint() {
        val id = DeviceIdentity(
            mode = TargetMode.ADB,
            brand = "google",
            model = "Pixel 8 Pro",
            codename = "husky",
            product = "husky",
            fingerprint = "google/husky/husky:14/AP2A.240805.005/12025142:user/release-keys",
        )
        val info = PixelFirmwareHelper.describe(id)
        assertTrue(info.isPixel)
        assertEquals("husky", info.model!!.codename)
        assertEquals("Pixel 8 Pro", info.model!!.marketingName)
        assertEquals("init_boot", info.model!!.stockPartition)
        assertEquals("AP2A.240805.005", info.buildId)
        assertEquals("https://developers.google.com/android/images#husky", info.factoryImagesUrl)
        assertEquals("https://developers.google.com/android/ota#husky", info.fullOtaUrl)
    }

    @Test
    fun describesPixel6AndFallsBackToFingerprintCodename() {
        val id = DeviceIdentity(
            mode = TargetMode.FASTBOOT,
            product = null,
            codename = null,
            fingerprint = "google/oriole/oriole:13/TQ3A.230901.001/10750268:user/release-keys",
        )
        val info = PixelFirmwareHelper.describe(id)
        assertTrue(info.isPixel)
        assertEquals("oriole", info.model!!.codename)
        assertEquals("boot", info.model!!.stockPartition)
        assertEquals("TQ3A.230901.001", info.buildId)
    }

    @Test
    fun nonPixelIsNotTreatedAsPixelAndUnknownPixelKeepsGeneralLinks() {
        val samsung = DeviceIdentity(mode = TargetMode.ADB, brand = "samsung", model = "SM-S911B", codename = "dm1q")
        assertFalse(PixelFirmwareHelper.describe(samsung).isPixel)

        val future = DeviceIdentity(mode = TargetMode.ADB, brand = "google", model = "Pixel 12", codename = "futurepixel")
        val info = PixelFirmwareHelper.describe(future)
        assertTrue(info.isPixel)
        assertNull(info.model)
        assertEquals("https://developers.google.com/android/images", info.factoryImagesUrl)
        assertTrue(info.notes.isNotEmpty())
    }

    @Test
    fun buildIdParsingRejectsOddFingerprints() {
        assertNull(PixelFirmwareHelper.buildIdFromFingerprint(null))
        assertNull(PixelFirmwareHelper.buildIdFromFingerprint("garbage"))
        assertEquals("BD3A.250721.001", PixelFirmwareHelper.buildIdFromFingerprint("google/frankel/frankel:16/BD3A.250721.001/1:user/release-keys"))
    }

    // ---- official URLs only ----

    @Test
    fun urlsAreAlwaysOfficialGooglePages() {
        assertEquals("https://developers.google.com/android/images#tokay", PixelFirmwareHelper.factoryImagesUrl("tokay"))
        assertEquals("https://developers.google.com/android/ota#tokay", PixelFirmwareHelper.fullOtaUrl("Tokay"))
        for (bad in listOf("../evil", "husky?x=1", "husky/../../x", "evil.com", "", "a b")) {
            assertEquals(bad, "https://developers.google.com/android/images", PixelFirmwareHelper.factoryImagesUrl(bad))
            assertEquals(bad, "https://developers.google.com/android/ota", PixelFirmwareHelper.fullOtaUrl(bad))
        }
        for (m in PixelFirmwareHelper.MODELS) {
            assertTrue(PixelFirmwareHelper.factoryImagesUrl(m.codename).startsWith("https://developers.google.com/android/images#"))
            assertTrue(PixelFirmwareHelper.fullOtaUrl(m.codename).startsWith("https://developers.google.com/android/ota#"))
        }
    }

    // ---- SHA-256 ----

    @Test
    fun sha256CheckPassesAndFailsClearly() {
        val dir = tempDir()
        val f = writeZip(dir, "husky-factory.zip", factoryZip())
        val good = sha256(f)
        assertTrue(PixelFirmwareHelper.verifyFactoryZip(f, good).ok)
        assertTrue(PixelFirmwareHelper.verifyFactoryZip(f, "  " + good.uppercase() + "  ").ok)
        assertTrue(PixelFirmwareHelper.verifyFactoryZip(f, "$good  husky-ap2a.240805.005-factory-abc.zip").ok)

        val bad = PixelFirmwareHelper.verifyFactoryZip(f, "0".repeat(64))
        assertFalse(bad.ok)
        assertTrue(bad.message, bad.message.contains("does NOT match"))

        val malformed = PixelFirmwareHelper.verifyFactoryZip(f, "not-a-hash")
        assertFalse(malformed.ok)
        assertTrue(malformed.message.contains("not a SHA-256"))
        assertFalse(PixelFirmwareHelper.verifyFactoryZip(f, "").ok)
    }

    // ---- nested extraction ----

    @Test
    fun extractsInitBootFromNestedFactoryZip() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "husky-factory.zip", factoryZip())
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot", "husky", "AP2A.240805.005")
        assertTrue(r.toString(), r is PixelExtractResult.Ok)
        r as PixelExtractResult.Ok
        assertEquals("init_boot", r.partition)
        assertEquals("husky", r.codename)
        assertTrue(fakeBootImage(3).contentEquals(r.image.file.readBytes()))
        assertTrue(fakeBootImage(3).contentEquals(r.folderImage.readBytes()))
        assertEquals(sha256(fakeBootImage(3)), r.sha256)
        assertEquals("pixel-husky-ap2a.240805.005-init_boot.img", r.image.name)
        assertEquals(lib.canonicalFile, r.image.file.parentFile!!.canonicalFile)
        assertEquals(File(lib, "pixel-firmware/husky-ap2a.240805.005").canonicalFile, r.folder.canonicalFile)
        assertEquals(listOf("init_boot.img", "init_boot.img.sha256"), r.folder.listFiles()!!.map { it.name }.sorted())
        assertTrue(File(r.folder, "init_boot.img.sha256").readText().startsWith(r.sha256))
        assertTrue(r.warnings.isEmpty())
        // No leftover temporary nested zip.
        assertTrue(lib.listFiles()!!.none { it.name.startsWith("pixel-nested-") })
    }

    @Test
    fun extractsBootForOlderPixelAndFlatOuterZip() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "oriole-factory.zip", factoryZip("oriole", "tq3a.230901.001", inner = mapOf("boot.img" to fakeBootImage(5)), folder = false))
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "boot", "oriole", null)
        assertTrue(r.toString(), r is PixelExtractResult.Ok)
        r as PixelExtractResult.Ok
        assertTrue(fakeBootImage(5).contentEquals(r.image.file.readBytes()))
        assertEquals("pixel-oriole-tq3a.230901.001-boot.img", r.image.name)
    }

    @Test
    fun refusesMismatchedChecksumBeforeExtracting() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "husky-factory.zip", factoryZip())
        val r = PixelFirmwareHelper.extractStockImage(f, "f".repeat(64), lib, "init_boot")
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason.contains("does NOT match"))
        assertFalse(File(lib, "pixel-firmware").exists())
    }

    @Test
    fun refusesFactoryImageForAnotherPixel() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "shiba-factory.zip", factoryZip("shiba"))
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot", "husky", null)
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason.contains("shiba"))
    }

    @Test
    fun warnsWhenBuildDiffersFromPhone() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "husky-factory.zip", factoryZip())
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot", "husky", "AP3A.241105.007")
        assertTrue(r is PixelExtractResult.Ok)
        assertEquals(1, (r as PixelExtractResult.Ok).warnings.size)
    }

    @Test
    fun missingImageIsReported() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "oriole-factory.zip", factoryZip("oriole", "tq3a.230901.001", inner = mapOf("boot.img" to fakeBootImage(5))))
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot")
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason, r.reason.contains("does not contain init_boot.img"))
        assertTrue(lib.listFiles().orEmpty().none { it.name.endsWith(".img") })
    }

    @Test
    fun otaStyleZipWithoutNestedImageIsReported() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "husky-ota.zip", zip(mapOf("payload.bin" to ByteArray(100), "META-INF/com/android/metadata" to ByteArray(10))))
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot")
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason.contains("No image-"))
    }

    @Test
    fun invalidImageHeaderIsRefused() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "husky-factory.zip", factoryZip(inner = mapOf("init_boot.img" to ByteArray(9000) { 3 })))
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot")
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason.contains("not a valid startup image"))
        assertTrue(File(lib, "pixel-firmware").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun corruptedZipIsRefused() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = File(dir, "broken.zip").apply { writeBytes(ByteArray(5000) { (it % 17).toByte() }) }
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot")
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason, r.reason.contains("not a readable zip"))
    }

    // ---- zip slip and unsafe entries ----

    @Test
    fun zipSlipInOuterZipIsRejected() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val f = writeZip(dir, "husky-factory.zip", factoryZip(extraOuter = mapOf("../../escape.txt" to "x".toByteArray())))
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot")
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason.contains("unsafe file path"))
        assertFalse(File(dir.parentFile, "escape.txt").exists())
    }

    @Test
    fun zipSlipInNestedZipIsRejected() {
        val dir = tempDir()
        val lib = File(dir, "library")
        val inner = mapOf("init_boot.img" to fakeBootImage(3), "../evil.img" to fakeBootImage(9))
        val f = writeZip(dir, "husky-factory.zip", factoryZip(inner = inner))
        val r = PixelFirmwareHelper.extractStockImage(f, sha256(f), lib, "init_boot")
        assertTrue(r is PixelExtractResult.Failed)
        assertTrue((r as PixelExtractResult.Failed).reason.contains("unsafe file path"))
    }

    @Test
    fun unsafeNameRules() {
        for (n in listOf("../a", "a/../../b", "/etc/passwd", "C:/x", "a\\..\\b", "a/..", "")) {
            assertTrue(n, PixelFirmwareHelper.isUnsafeEntryName(n))
        }
        for (n in listOf("husky-ap2a/image-husky-ap2a.zip", "init_boot.img", "META-INF/com/android/metadata", "a..b/c")) {
            assertFalse(n, PixelFirmwareHelper.isUnsafeEntryName(n))
        }
    }

    @Test
    fun inspectReportsNestedArchive() {
        val dir = tempDir()
        val f = writeZip(dir, "husky-factory.zip", factoryZip())
        val n = PixelFirmwareHelper.inspectFactoryZip(f).getOrThrow()
        assertEquals("husky", n.codename)
        assertEquals("ap2a.240805.005", n.buildId)
    }
}
