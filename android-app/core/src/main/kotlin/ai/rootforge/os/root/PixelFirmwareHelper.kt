// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.root

import ai.rootforge.os.core.DigestCheck
import ai.rootforge.os.core.FileDigest
import ai.rootforge.os.core.Library
import ai.rootforge.os.core.LibraryFile
import ai.rootforge.os.device.DeviceIdentity
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** One Google Pixel model that has official factory images. */
data class PixelModel(
    val codename: String,
    val marketingName: String,
    /** True for Pixel 7 and newer, which keep the ramdisk in init_boot instead of boot. */
    val usesInitBoot: Boolean,
) {
    /** The startup file One-Tap Root normally patches with Magisk or KernelSU. */
    val stockPartition: String get() = if (usesInitBoot) "init_boot" else "boot"
    val stockImageName: String get() = "$stockPartition.img"
}

/** What RootForge worked out about a connected Pixel. */
data class PixelPhoneInfo(
    val model: PixelModel?,
    val codename: String?,
    val buildId: String?,
    val isPixel: Boolean,
    val factoryImagesUrl: String,
    val fullOtaUrl: String,
    val notes: List<String> = emptyList(),
)

/** One file inside a factory image zip that is the nested image archive. */
data class PixelNestedArchive(val entryName: String, val codename: String, val buildId: String)

sealed class PixelExtractResult {
    data class Ok(
        /** Copy in the library root, so the One-Tap Root file picker lists it. */
        val image: LibraryFile,
        /** The same file inside the clean output folder. */
        val folderImage: File,
        val folder: File,
        val sha256: String,
        val partition: String,
        val codename: String,
        val buildId: String,
        val factorySha256: String,
        val nestedArchive: String,
        val warnings: List<String>,
    ) : PixelExtractResult()

    data class Failed(val reason: String) : PixelExtractResult()
}

/**
 * Official Pixel firmware helper for One-Tap Root.
 *
 * It only ever points at Google's own pages (developers.google.com). It never
 * downloads anything itself: the user downloads the factory image from Google,
 * pastes the SHA-256 Google prints next to it, and RootForge checks the file
 * and pulls the stock startup image out of the two nested zip files.
 */
object PixelFirmwareHelper {
    const val FACTORY_PAGE = "https://developers.google.com/android/images"
    const val OTA_PAGE = "https://developers.google.com/android/ota"

    const val FOLDER_NAME = "pixel-firmware"

    /** Limits that keep a damaged or hostile zip from filling the disk. */
    const val MAX_ENTRIES = 2_000
    const val MAX_NESTED_ZIP_BYTES = 6L * 1024 * 1024 * 1024
    const val MAX_IMAGE_BYTES = 512L * 1024 * 1024
    const val MIN_IMAGE_BYTES = 1648L

    val MODELS: List<PixelModel> = listOf(
        PixelModel("sailfish", "Pixel", false),
        PixelModel("marlin", "Pixel XL", false),
        PixelModel("walleye", "Pixel 2", false),
        PixelModel("taimen", "Pixel 2 XL", false),
        PixelModel("blueline", "Pixel 3", false),
        PixelModel("crosshatch", "Pixel 3 XL", false),
        PixelModel("sargo", "Pixel 3a", false),
        PixelModel("bonito", "Pixel 3a XL", false),
        PixelModel("flame", "Pixel 4", false),
        PixelModel("coral", "Pixel 4 XL", false),
        PixelModel("sunfish", "Pixel 4a", false),
        PixelModel("bramble", "Pixel 4a (5G)", false),
        PixelModel("redfin", "Pixel 5", false),
        PixelModel("barbet", "Pixel 5a (5G)", false),
        PixelModel("oriole", "Pixel 6", false),
        PixelModel("raven", "Pixel 6 Pro", false),
        PixelModel("bluejay", "Pixel 6a", false),
        PixelModel("panther", "Pixel 7", true),
        PixelModel("cheetah", "Pixel 7 Pro", true),
        PixelModel("lynx", "Pixel 7a", true),
        PixelModel("felix", "Pixel Fold", true),
        PixelModel("tangorpro", "Pixel Tablet", true),
        PixelModel("shiba", "Pixel 8", true),
        PixelModel("husky", "Pixel 8 Pro", true),
        PixelModel("akita", "Pixel 8a", true),
        PixelModel("tokay", "Pixel 9", true),
        PixelModel("caiman", "Pixel 9 Pro", true),
        PixelModel("komodo", "Pixel 9 Pro XL", true),
        PixelModel("comet", "Pixel 9 Pro Fold", true),
        PixelModel("tegu", "Pixel 9a", true),
        PixelModel("frankel", "Pixel 10", true),
        PixelModel("blazer", "Pixel 10 Pro", true),
        PixelModel("mustang", "Pixel 10 Pro XL", true),
        PixelModel("rango", "Pixel 10 Pro Fold", true),
        PixelModel("stallion", "Pixel 10a", true),
        PixelModel("cubs", "Pixel 11", true),
        PixelModel("grizzly", "Pixel 11 Pro", true),
        PixelModel("kodiak", "Pixel 11 Pro XL", true),
        PixelModel("yogi", "Pixel 11 Pro Fold", true),
    )

    private val byCodename = MODELS.associateBy { it.codename }

    fun modelFor(codename: String?): PixelModel? =
        codename?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { byCodename[it] }

    private val CODENAME_RE = Regex("^[a-z][a-z0-9_]{1,31}$")

    /** Official factory images page, jumped to this Pixel when the codename is safe to put in a link. */
    fun factoryImagesUrl(codename: String?): String = pageUrl(FACTORY_PAGE, codename)

    /** Official full OTA images page, jumped to this Pixel when the codename is safe to put in a link. */
    fun fullOtaUrl(codename: String?): String = pageUrl(OTA_PAGE, codename)

    private fun pageUrl(base: String, codename: String?): String {
        val c = codename?.trim()?.lowercase()
        return if (c != null && CODENAME_RE.matches(c)) "$base#$c" else base
    }

    /**
     * Build ID from a fingerprint such as
     * `google/husky/husky:14/AP2A.240805.005/12025142:user/release-keys` -> `AP2A.240805.005`.
     */
    fun buildIdFromFingerprint(fingerprint: String?): String? {
        val fp = fingerprint?.trim().orEmpty()
        val parts = fp.split('/')
        if (parts.size < 5) return null
        val id = parts[3].trim()
        return id.takeIf { it.isNotEmpty() && Regex("^[A-Za-z0-9._]+$").matches(it) }
    }

    /** Codename (device) from a fingerprint: the third part, before the colon. */
    fun codenameFromFingerprint(fingerprint: String?): String? {
        val parts = fingerprint?.trim()?.split('/') ?: return null
        if (parts.size < 3) return null
        return parts[2].substringBefore(':').trim().lowercase().takeIf { it.isNotEmpty() }
    }

    fun isGooglePixel(identity: DeviceIdentity): Boolean {
        val fpBrand = identity.fingerprint?.substringBefore('/')?.trim()?.lowercase()
        val tokens = identity.brandTokens() + setOfNotNull(fpBrand?.takeIf { it.isNotEmpty() })
        val google = "google" in tokens
        val pixel = "pixel" in tokens
        val known = listOfNotNull(identity.codename, identity.product, codenameFromFingerprint(identity.fingerprint))
            .any { modelFor(it) != null }
        return (google && pixel) || (google && known) || pixel
    }

    /** Works out the Pixel model and build of an identified phone. */
    fun describe(identity: DeviceIdentity): PixelPhoneInfo {
        val candidates = listOfNotNull(identity.codename, identity.product, codenameFromFingerprint(identity.fingerprint))
            .map { it.trim().lowercase() }
        val model = candidates.firstNotNullOfOrNull { modelFor(it) }
        val codename = model?.codename ?: candidates.firstOrNull()
        val buildId = buildIdFromFingerprint(identity.fingerprint)
        val pixel = isGooglePixel(identity)
        val notes = mutableListOf<String>()
        if (pixel && model == null) {
            notes += "This looks like a Google Pixel, but RootForge does not know this model name yet. " +
                "The links open Google's full list; pick your model there."
        }
        if (buildId == null) {
            notes += "The phone did not report its build number. Read it on the phone under Settings > About phone > Build number, " +
                "and download the factory image with that same build number."
        }
        return PixelPhoneInfo(
            model = model,
            codename = codename,
            buildId = buildId,
            isPixel = pixel,
            factoryImagesUrl = factoryImagesUrl(model?.codename),
            fullOtaUrl = fullOtaUrl(model?.codename),
            notes = notes,
        )
    }

    /** Accepts a bare 64-character SHA-256, or a `sha256sum` line ("<hash>  <file>"), ignoring case and spaces. */
    fun normalizeSha256(pasted: String): String? {
        val first = pasted.trim().split(Regex("\\s+")).firstOrNull()?.removePrefix("\\").orEmpty().lowercase()
        return first.takeIf { Regex("^[0-9a-f]{64}$").matches(it) }
    }

    /** Checks a downloaded factory image zip against the SHA-256 the user copied from Google's page. */
    fun verifyFactoryZip(zip: File, pastedSha256: String): DigestCheck {
        val expected = normalizeSha256(pastedSha256)
            ?: return DigestCheck(
                false, pastedSha256.trim(), "",
                "That is not a SHA-256 fingerprint. Copy the 64-letter-and-number code shown next to the download on Google's page.",
            )
        if (!zip.isFile) return DigestCheck(false, expected, "", "The factory image file was not found.")
        val actual = FileDigest.sha256Hex(zip)
        return if (actual == expected) {
            DigestCheck(true, expected, actual, "SHA-256 matches Google's fingerprint. This is the file Google published.")
        } else {
            DigestCheck(
                false, expected, actual,
                "SHA-256 does NOT match. Expected $expected but the file is $actual. " +
                    "Do not use this file: it may be damaged, incomplete, or not the official download. Download it again from Google.",
            )
        }
    }

    private val NESTED_RE = Regex("^image-([a-z0-9_]+)-(.+)\\.zip$", RegexOption.IGNORE_CASE)

    /** True when a zip entry name could escape the output folder (zip-slip) or is otherwise unsafe. */
    fun isUnsafeEntryName(name: String): Boolean {
        if (name.isEmpty() || name.length > 255) return true
        if (name.any { it.code < 0x20 || it.code == 0 }) return true
        if (name.contains('\\')) return true
        if (name.startsWith("/")) return true
        if (name.length >= 2 && name[1] == ':') return true
        return name.split('/').any { it == ".." }
    }

    private fun baseName(entry: String): String = entry.substringAfterLast('/')

    private fun checkEntries(zip: ZipFile, label: String): String? {
        var count = 0
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            count++
            if (count > MAX_ENTRIES) return "The $label has too many files inside (more than $MAX_ENTRIES). It does not look like an official Pixel factory image."
            if (isUnsafeEntryName(e.name)) return "The $label contains an unsafe file path (\"${e.name.take(80)}\"). Refusing to open it."
        }
        return null
    }

    private fun openZip(file: File, label: String): ZipFile =
        try {
            ZipFile(file)
        } catch (e: ZipException) {
            throw IOException("The $label is not a readable zip file. It may be damaged or incomplete (${e.message}).")
        }

    private fun nestedArchives(zip: ZipFile): List<PixelNestedArchive> {
        val out = mutableListOf<PixelNestedArchive>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (e.isDirectory) continue
            val m = NESTED_RE.matchEntire(baseName(e.name)) ?: continue
            out += PixelNestedArchive(e.name, m.groupValues[1].lowercase(), m.groupValues[2])
        }
        return out
    }

    /** Looks inside a factory image zip and reports the nested image archive, without extracting anything. */
    fun inspectFactoryZip(zip: File): Result<PixelNestedArchive> = runCatching {
        openZip(zip, "factory image").use { z ->
            checkEntries(z, "factory image")?.let { throw IOException(it) }
            val found = nestedArchives(z)
            when (found.size) {
                0 -> throw IOException(
                    "No image-<model>-<build>.zip was found inside. Pick the official Pixel factory image zip from Google " +
                        "(its name ends in -factory-<hash>.zip). A full OTA zip is a different kind of file and is not supported here.",
                )
                1 -> found.single()
                else -> throw IOException("More than one image zip was found inside. This does not look like an official Pixel factory image.")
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
                if (total > limit) throw IOException("The $label is larger than expected (over ${limit / (1024 * 1024)} MB). Refusing to unpack it.")
                out.write(buf, 0, n)
            }
        }
        return total
    }

    private fun safeChild(dir: File, name: String): File {
        val f = File(dir, name)
        val root = dir.canonicalFile
        val parent = f.canonicalFile.parentFile
        if (parent != root) throw IOException("Unsafe output path refused.")
        return f
    }

    /**
     * Checks [factoryZip] against [pastedSha256], then pulls [partition].img (boot or init_boot)
     * out of the nested image zip into a clean folder under [libraryDir]/pixel-firmware, and
     * copies it into the library so One-Tap Root can use it. Nothing is written to the phone.
     */
    fun extractStockImage(
        factoryZip: File,
        pastedSha256: String,
        libraryDir: File,
        partition: String,
        expectedCodename: String? = null,
        expectedBuildId: String? = null,
    ): PixelExtractResult {
        if (partition != "boot" && partition != "init_boot") {
            return PixelExtractResult.Failed("Only boot or init_boot can be taken from a factory image.")
        }
        val check = verifyFactoryZip(factoryZip, pastedSha256)
        if (!check.ok) return PixelExtractResult.Failed(check.message)

        val warnings = mutableListOf<String>()
        var nestedTemp: File? = null
        var outDir: File? = null
        try {
            val nested = openZip(factoryZip, "factory image").use { outer ->
                checkEntries(outer, "factory image")?.let { throw IOException(it) }
                val found = nestedArchives(outer)
                val pick = when (found.size) {
                    0 -> throw IOException(
                        "No image-<model>-<build>.zip was found inside. Pick the official Pixel factory image zip from Google " +
                            "(its name ends in -factory-<hash>.zip). A full OTA zip is a different kind of file and is not supported here.",
                    )
                    1 -> found.single()
                    else -> throw IOException("More than one image zip was found inside. This does not look like an official Pixel factory image.")
                }
                val entry = outer.getEntry(pick.entryName) ?: throw IOException("The nested image zip could not be read.")
                if (entry.size > MAX_NESTED_ZIP_BYTES) throw IOException("The nested image zip is too large. Refusing to unpack it.")
                val tmp = File.createTempFile("pixel-nested-", ".zip", libraryDir.apply { mkdirs() })
                nestedTemp = tmp
                outer.getInputStream(entry).use { copyLimited(it, tmp, MAX_NESTED_ZIP_BYTES, "nested image zip") }
                pick
            }

            val want = expectedCodename?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (want != null && want != nested.codename) {
                val known = modelFor(want)?.marketingName ?: want
                throw IOException(
                    "This factory image is for '${nested.codename}' (${modelFor(nested.codename)?.marketingName ?: "unknown model"}), " +
                        "but the connected phone is '$want' ($known). Download the factory image for your own phone.",
                )
            }
            val wantBuild = expectedBuildId?.trim()?.takeIf { it.isNotEmpty() }
            if (wantBuild != null && !wantBuild.equals(nested.buildId, ignoreCase = true)) {
                warnings += "The factory image is build ${nested.buildId}, but the phone reports build $wantBuild. " +
                    "Use a startup image from the same build the phone is running, or the phone may not start."
            }

            val folderName = Library.sanitize("${nested.codename}-${nested.buildId}".lowercase())
            val root = File(libraryDir, FOLDER_NAME).apply { mkdirs() }
            val dir = File(root, folderName)
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs()) throw IOException("Could not create the output folder.")
            outDir = dir

            val imageName = "$partition.img"
            val folderImage = safeChild(dir, imageName)
            val written = openZip(nestedTemp!!, "nested image zip").use { inner ->
                checkEntries(inner, "nested image zip")?.let { throw IOException(it) }
                val entry: ZipEntry = inner.entries().asSequence().firstOrNull { !it.isDirectory && baseName(it.name) == imageName }
                    ?: throw IOException(
                        "The factory image for ${nested.codename} does not contain $imageName." +
                            if (partition == "init_boot") " Older Pixels (Pixel 6 and earlier) use boot.img instead." else "",
                    )
                if (entry.size > MAX_IMAGE_BYTES) throw IOException("$imageName is too large. Refusing to unpack it.")
                inner.getInputStream(entry).use { copyLimited(it, folderImage, MAX_IMAGE_BYTES, imageName) }
            }
            if (written < MIN_IMAGE_BYTES) throw IOException("$imageName inside the factory image is too small to be a startup image.")
            val parsed = inspectBootImageFile(folderImage)
            if (parsed is BootImageParser.Result.Invalid) {
                throw IOException("$imageName inside the factory image is not a valid startup image: ${parsed.reason}")
            }

            val sha = FileDigest.sha256Hex(folderImage)
            safeChild(dir, "$imageName.sha256").writeText("$sha  $imageName\n")

            val library = Library(libraryDir)
            val libName = Library.sanitize("pixel-${nested.codename}-${nested.buildId}-$imageName".lowercase())
            val libFile = folderImage.inputStream().use { library.importStream(libName, it) }
            if (FileDigest.sha256Hex(libFile.file) != sha) {
                libFile.file.delete()
                library.refresh()
                throw IOException("The copied startup image did not match its fingerprint. Nothing was kept.")
            }
            return PixelExtractResult.Ok(
                image = libFile,
                folderImage = folderImage,
                folder = dir,
                sha256 = sha,
                partition = partition,
                codename = nested.codename,
                buildId = nested.buildId,
                factorySha256 = check.actual,
                nestedArchive = nested.entryName,
                warnings = warnings,
            )
        } catch (e: Exception) {
            outDir?.deleteRecursively()
            return PixelExtractResult.Failed(e.message ?: "Could not read the factory image.")
        } finally {
            nestedTemp?.delete()
        }
    }
}
