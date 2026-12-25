// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * What [ModuleArchiveCheck.inspect] found in one module zip. [blockers] empty means the
 * archive is well formed; it says nothing about whether the module's scripts are safe.
 */
data class ModuleArchiveReport(
    val sha256: String,
    val bytes: Long,
    val entries: Int,
    val uncompressedBytes: Long,
    val moduleProp: Map<String, String>,
    val runsAsRoot: List<String>,
    val features: List<String>,
    val blockers: List<String>,
    val warnings: List<String>,
    /** Regular file entries, in archive order (used by the file-clash check). */
    val files: List<String> = emptyList(),
) {
    val ok: Boolean get() = blockers.isEmpty()

    /** One-line reason an install is refused, naming the first blocker and how many more there are. */
    fun refusal(zipName: String): String {
        val more = if (blockers.size > 1) " (and ${blockers.size - 1} more)" else ""
        return "$zipName failed the module zip check: ${blockers.first()}$more. Nothing was installed."
    }

    /** Lines for an approval dialog or a dry-run log. */
    fun summaryLines(): List<String> = buildList {
        val id = moduleProp["id"]
        if (id != null) add("module.prop: id=$id, version=${moduleProp["version"] ?: "?"}, versionCode=${moduleProp["versionCode"] ?: "?"}")
        add(if (runsAsRoot.isEmpty()) "Runs as root: no install or boot scripts found" else "Runs as root: ${runsAsRoot.joinToString(", ")}")
        if (features.isNotEmpty()) add("Also: ${features.joinToString("; ")}")
        warnings.forEach { add("Warning: $it") }
        add("Zip check passed: paths, links, encryption, sizes and CRCs. It does not review what the scripts do.")
    }
}

/** The file is not a bounded, intact zip, so nothing about its contents can be trusted. */
class ModuleArchiveException(message: String) : IOException(message)

/**
 * Read-only check of a Magisk / KernelSU / APatch module zip before it is installed.
 * Nothing is extracted to disk and nothing in the archive is run.
 *
 * The same rules as the CLI's `rootforge module inspect` (`core/module_archive.py`):
 * unsafe names, duplicate entries, symlinks and other special files, encrypted or
 * non-deflate entries and a missing, nested or malformed `module.prop` are blockers;
 * every entry is decompressed once in memory with a byte budget, so a bad CRC or a
 * size that lies stops the whole check. ZIP64 and multi-disk archives are refused.
 */
object ModuleArchiveCheck {
    const val MAX_ARCHIVE_BYTES: Long = 512L * 1024 * 1024
    const val MAX_ENTRIES = 10_000
    const val MAX_NAME = 1024
    const val MAX_TOTAL_UNCOMPRESSED: Long = 1024L * 1024 * 1024
    const val MAX_PROP_BYTES = 64 * 1024
    const val MAX_SCRIPT_SCAN = 1024 * 1024

    val ROOT_SCRIPTS = listOf(
        "META-INF/com/google/android/update-binary",
        "customize.sh",
        "post-fs-data.sh",
        "post-mount.sh",
        "service.sh",
        "boot-completed.sh",
        "action.sh",
        "uninstall.sh",
    )
    private val FEATURE_FILES = linkedMapOf(
        "system.prop" to "sets system properties",
        "sepolicy.rule" to "adds SELinux policy rules",
    )
    private val FEATURE_DIRS = linkedMapOf(
        "system/" to "overlays /system",
        "vendor/" to "overlays /vendor",
        "product/" to "overlays /product",
        "system_ext/" to "overlays /system_ext",
        "zygisk/" to "ships Zygisk native libraries (loaded into app processes)",
        "webroot/" to "ships a WebUI (HTML/JS shown by the root manager)",
    )
    private val ID = Regex("[A-Za-z][A-Za-z0-9_.-]{0,127}")

    private const val S_IFMT = 0xF000
    private const val S_IFREG = 0x8000
    private const val S_IFDIR = 0x4000
    private const val S_IFLNK = 0xA000
    private const val S_ISUID = 0x800
    private const val S_ISGID = 0x400

    internal data class CdEntry(
        val name: String,
        val system: Int,
        val flags: Int,
        val method: Int,
        val compressedSize: Long,
        val size: Long,
        val externalAttr: Long,
        val localOffset: Long,
    ) {
        val mode: Int get() = if (system == 3) ((externalAttr ushr 16) and 0xFFFF).toInt() else 0
    }

    fun badName(name: String): String? {
        if (name.isEmpty() || name.length > MAX_NAME) return "empty or overlong name"
        if (name.any { it.code < 32 || it.code == 127 }) return "control character in name"
        if ('\\' in name) return "backslash in name"
        if (name.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(name)) return "absolute path"
        if (name.trimEnd('/').split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            return "empty, '.' or '..' path component"
        }
        return null
    }

    @Throws(IOException::class)
    fun inspect(file: File): ModuleArchiveReport {
        if (!file.isFile) throw ModuleArchiveException("archive must be a regular file")
        val size = file.length()
        if (size > MAX_ARCHIVE_BYTES) throw ModuleArchiveException("archive exceeds size limit")
        val sha256 = sha256(file)
        val central = readCentralDirectory(file, size)
        if (central.size > MAX_ENTRIES) throw ModuleArchiveException("archive has too many entries")
        if (central.sumOf { it.size } > MAX_TOTAL_UNCOMPRESSED) throw ModuleArchiveException("archive exceeds uncompressed size limit")

        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val names = linkedSetOf<String>()
        val folded = HashMap<String, String>()
        val files = linkedSetOf<String>()
        var dataReadable = true
        for (e in central) {
            val problem = badName(e.name)
            if (problem != null) { blockers += "'${e.name}': $problem"; continue }
            val clean = e.name.trimEnd('/')
            if (!names.add(clean)) { blockers += "'$clean': more than one entry with this name"; continue }
            val other = folded.getOrPut(clean.lowercase()) { clean }
            if (other != clean) warnings += "'$clean' and '$other' differ only by letter case"
            val kind = e.mode and S_IFMT
            if (e.mode != 0 && kind == S_IFLNK) { blockers += "'$clean': symlink entry"; continue }
            if (e.mode != 0 && kind != 0 && kind != S_IFREG && kind != S_IFDIR) { blockers += "'$clean': special file entry"; continue }
            if (e.flags and 0x1 != 0) { blockers += "'$clean': encrypted entry"; dataReadable = false; continue }
            if (e.method != 0 && e.method != 8) {
                blockers += "'$clean': compression method ${e.method} (only stored or deflate)"
                dataReadable = false
                continue
            }
            if (e.mode and (S_ISUID or S_ISGID) != 0) warnings += "'$clean': set-user-ID or set-group-ID bit"
            if (!e.name.endsWith("/")) files += clean
        }

        var total = 0L
        var prop: ByteArray? = null
        val crlf = mutableListOf<String>()
        if (dataReadable) {
            val read = streamEntries(file, central) { name, chunk, len, state ->
                total += len
                if (total > MAX_TOTAL_UNCOMPRESSED) throw ModuleArchiveException("archive exceeds uncompressed size limit")
                if (name == "module.prop") state.keep(chunk, len, MAX_PROP_BYTES + 1)
                if (name in ROOT_SCRIPTS || name.endsWith(".sh")) state.scanCrlf(chunk, len, MAX_SCRIPT_SCAN)
            }
            prop = read["module.prop"]?.kept
            read.forEach { (name, state) -> if (state.crlf) crlf += name }
        } else {
            warnings += "entry data was not read because of the blockers above"
        }

        val props = if (prop != null) {
            parseProp(prop, blockers, warnings)
        } else {
            if ("module.prop" !in files) {
                val nested = files.filter { it.endsWith("/module.prop") }.sorted()
                blockers += if (nested.isNotEmpty()) {
                    "module.prop is not at the archive root (found '${nested.first()}'); rezip from inside the module folder"
                } else {
                    "no module.prop in the archive"
                }
            }
            emptyMap()
        }
        crlf.sorted().forEach { warnings += "'$it' has CR (Windows) line endings" }
        val features = FEATURE_FILES.filterKeys { it in files }.values.toMutableList()
        FEATURE_DIRS.forEach { (prefix, desc) ->
            if (names.any { it.startsWith(prefix) || it == prefix.trimEnd('/') }) features += desc
        }
        return ModuleArchiveReport(
            sha256 = sha256,
            bytes = size,
            entries = central.size,
            uncompressedBytes = total,
            moduleProp = props.filterKeys { it in setOf("id", "name", "version", "versionCode", "author", "description", "updateJson") },
            runsAsRoot = ROOT_SCRIPTS.filter { it in files },
            features = features,
            blockers = blockers.distinct(),
            warnings = warnings.distinct(),
            files = files.toList(),
        )
    }

    internal fun parseProp(data: ByteArray, blockers: MutableList<String>, warnings: MutableList<String>): Map<String, String> {
        if (data.size > MAX_PROP_BYTES) { blockers += "module.prop exceeds 64 KiB"; return emptyMap() }
        var text = try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            blockers += "module.prop is not UTF-8"
            return emptyMap()
        }
        if (text.startsWith("\uFEFF")) { warnings += "module.prop starts with a byte-order mark"; text = text.substring(1) }
        if ('\r' in text) warnings += "module.prop has CR (Windows) line endings"
        val props = LinkedHashMap<String, String>()
        text.replace("\r\n", "\n").split('\n').forEachIndexed { index, line ->
            if (line.isBlank() || line.trimStart().startsWith("#")) return@forEachIndexed
            val eq = line.indexOf('=')
            val key = if (eq > 0) line.substring(0, eq) else ""
            if (eq <= 0 || key != key.trim()) { warnings += "module.prop line ${index + 1} is not key=value"; return@forEachIndexed }
            val value = line.substring(eq + 1)
            if (value.any { (it.code < 32 && it != '\t') || it.code == 127 }) {
                blockers += "module.prop $key has a control character"; return@forEachIndexed
            }
            if (key in props) { blockers += "module.prop sets $key more than once"; return@forEachIndexed }
            props[key] = value
        }
        for (key in listOf("id", "versionCode")) if (key !in props) blockers += "module.prop has no $key"
        for (key in listOf("name", "version", "author", "description")) {
            if (props[key].isNullOrBlank()) warnings += "module.prop has no $key"
        }
        props["id"]?.let { if (!ID.matches(it)) blockers += "module.prop id is not a valid module id" }
        props["versionCode"]?.let {
            if (!Regex("[0-9]{1,10}").matches(it) || it.toLong() > Int.MAX_VALUE) blockers += "module.prop versionCode is not a whole number"
        }
        props["updateJson"]?.let { if (!it.startsWith("https://")) warnings += "module.prop updateJson is not an https:// address" }
        return props
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int) = u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)

    internal fun readCentralDirectory(file: File, size: Long): List<CdEntry> {
        RandomAccessFile(file, "r").use { raf ->
            val tailLen = minOf(size, 22L + 65_535L).toInt()
            if (tailLen < 22) throw ModuleArchiveException("not an intact ZIP archive: too short")
            val tail = ByteArray(tailLen)
            raf.seek(size - tailLen)
            raf.readFully(tail)
            var eocd = -1
            for (i in tailLen - 22 downTo 0) {
                if (u32(tail, i) == 0x06054b50L) { eocd = i; break }
            }
            if (eocd < 0) throw ModuleArchiveException("not an intact ZIP archive: no end of central directory")
            val disk = u16(tail, eocd + 4)
            val cdDisk = u16(tail, eocd + 6)
            val count = u16(tail, eocd + 10)
            val cdSize = u32(tail, eocd + 12)
            val cdOffset = u32(tail, eocd + 16)
            if (disk != 0 || cdDisk != 0) throw ModuleArchiveException("multi-disk ZIP archives are not supported")
            if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
                throw ModuleArchiveException("ZIP64 archives are not supported")
            }
            if (count > MAX_ENTRIES) throw ModuleArchiveException("archive has too many entries")
            if (cdOffset + cdSize > size - (tailLen - eocd)) throw ModuleArchiveException("not an intact ZIP archive: central directory out of range")
            val cd = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cd)
            val out = ArrayList<CdEntry>(count)
            var p = 0
            repeat(count) {
                if (p + 46 > cd.size || u32(cd, p) != 0x02014b50L) throw ModuleArchiveException("not an intact ZIP archive: bad central directory entry")
                val flags = u16(cd, p + 8)
                val nameLen = u16(cd, p + 28)
                val extraLen = u16(cd, p + 30)
                val commentLen = u16(cd, p + 32)
                if (p + 46 + nameLen + extraLen + commentLen > cd.size) throw ModuleArchiveException("not an intact ZIP archive: truncated central directory")
                val nameBytes = cd.copyOfRange(p + 46, p + 46 + nameLen)
                val name = if (flags and 0x800 != 0) String(nameBytes, Charsets.UTF_8) else String(nameBytes, Charsets.ISO_8859_1)
                val csize = u32(cd, p + 20)
                val usize = u32(cd, p + 24)
                val local = u32(cd, p + 42)
                if (csize == 0xFFFFFFFFL || usize == 0xFFFFFFFFL || local == 0xFFFFFFFFL) throw ModuleArchiveException("ZIP64 archives are not supported")
                out += CdEntry(
                    name = name,
                    system = (u16(cd, p + 4) ushr 8) and 0xFF,
                    flags = flags,
                    method = u16(cd, p + 10),
                    compressedSize = csize,
                    size = usize,
                    externalAttr = u32(cd, p + 38),
                    localOffset = local,
                )
                p += 46 + nameLen + extraLen + commentLen
            }
            return out
        }
    }

    internal class EntryState {
        var kept: ByteArray? = null
        private var keptLen = 0
        var crlf = false
        private var scanned = 0
        private var last: Byte = 0

        fun keep(chunk: ByteArray, len: Int, cap: Int) {
            val room = cap - keptLen
            if (room <= 0) return
            val take = minOf(room, len)
            val buf = kept?.copyOf(keptLen + take) ?: ByteArray(take)
            System.arraycopy(chunk, 0, buf, keptLen, take)
            kept = buf
            keptLen += take
        }

        fun scanCrlf(chunk: ByteArray, len: Int, cap: Int) {
            if (crlf || scanned >= cap) return
            val limit = minOf(len, cap - scanned)
            for (i in 0 until limit) {
                val b = chunk[i]
                if (b == '\n'.code.toByte() && last == '\r'.code.toByte()) { crlf = true; return }
                last = b
            }
            scanned += limit
        }
    }

    /**
     * Decompresses every entry once through [ZipInputStream], which checks each CRC and
     * size. The local headers must list exactly the central directory's names in offset
     * order, so a reader that trusts either one sees the same archive.
     */
    private fun streamEntries(
        file: File,
        central: List<CdEntry>,
        onChunk: (String, ByteArray, Int, EntryState) -> Unit,
    ): Map<String, EntryState> {
        val expected = central.sortedBy { it.localOffset }.map { it.name }
        val seen = mutableListOf<String>()
        val states = LinkedHashMap<String, EntryState>()
        try {
            ZipInputStream(file.inputStream().buffered(), Charsets.ISO_8859_1).use { zin ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val entry = zin.nextEntry ?: break
                    seen += entry.name
                    if (seen.size > expected.size) break
                    val clean = entry.name.trimEnd('/')
                    val state = states.getOrPut(clean) { EntryState() }
                    while (true) {
                        val n = zin.read(buf)
                        if (n < 0) break
                        if (n > 0) onChunk(clean, buf, n, state)
                    }
                }
            }
        } catch (e: ModuleArchiveException) {
            throw e
        } catch (e: ZipException) {
            throw ModuleArchiveException("not an intact ZIP archive: ${e.message}")
        } catch (e: IOException) {
            throw ModuleArchiveException("not an intact ZIP archive: ${e.message}")
        }
        if (seen != expected) throw ModuleArchiveException("not an intact ZIP archive: local headers do not match the central directory")
        return states
    }
}
