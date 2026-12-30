package ai.rootforge.os.root

import ai.rootforge.os.core.asLe
import java.nio.ByteBuffer

/** Read-only facts from an Android boot image header; nothing here modifies the image. */
data class BootImageInfo(
    val headerVersion: Int,
    val kernelSize: Long,
    val ramdiskSize: Long,
    val pageSize: Int,
    val osVersion: String?,
    val osPatchLevel: String?,
    val cmdline: String,
    val hasAvbFooter: Boolean,
    val totalSize: Long,
)

object BootImageParser {
    private val MAGIC = "ANDROID!".toByteArray(Charsets.US_ASCII)

    sealed class Result {
        data class Ok(val info: BootImageInfo) : Result()
        data class Invalid(val reason: String) : Result()
    }

    /** [head] is the first bytes of the image (at least 2 KiB); [tail] the last 64 KiB or so, for the AVB footer. */
    fun parse(head: ByteArray, tail: ByteArray, totalSize: Long): Result {
        if (head.size < 1648 || !head.copyOfRange(0, 8).contentEquals(MAGIC)) {
            return Result.Invalid(
                when {
                    head.size >= 8 && String(head, 0, 8, Charsets.ISO_8859_1) == "VNDRBOOT" ->
                        "This is a vendor_boot image, not a boot image. Root patching targets boot or init_boot."
                    head.size >= 8 && head.copyOfRange(0, 8).contentEquals(MAGIC) ->
                        "This boot image is truncated: the header is cut off."
                    else ->
                        "Not an Android boot image (missing ANDROID! magic)."
                },
            )
        }
        val b = head.asLe()
        val headerVersion = b.getInt(40)
        if (headerVersion !in 0..4) return Result.Invalid("Unsupported boot header version $headerVersion.")

        val kernelSize = b.getInt(8).toLong() and 0xFFFFFFFFL
        val ramdiskSize: Long
        val pageSize: Int
        val osVersionRaw: Int
        val cmdline: String
        if (headerVersion >= 3) {
            ramdiskSize = b.getInt(12).toLong() and 0xFFFFFFFFL
            osVersionRaw = b.getInt(16)
            pageSize = 4096
            cmdline = cString(head, 44, 1536)
        } else {
            ramdiskSize = b.getInt(16).toLong() and 0xFFFFFFFFL
            pageSize = b.getInt(36)
            osVersionRaw = b.getInt(44)
            cmdline = cString(head, 64, 512) + cString(head, 608, 1024)
        }
        val minBytes = payloadMinBytes(head, headerVersion, kernelSize, ramdiskSize, pageSize)
            ?: return Result.Invalid("This boot image header is incomplete or has a bad page size.")
        if (totalSize < minBytes) {
            return Result.Invalid(
                "This boot image is truncated: the header describes at least $minBytes bytes, but the file is $totalSize bytes.",
            )
        }
        val (ver, patch) = decodeOsVersion(osVersionRaw)
        return Result.Ok(
            BootImageInfo(headerVersion, kernelSize, ramdiskSize, pageSize, ver, patch, cmdline.trim(), hasAvbFooter(tail), totalSize),
        )
    }

    /**
     * Bytes the header says the image must contain, including page padding.
     * A file shorter than this is missing kernel, ramdisk, or another payload
     * the bootloader will try to load. Extra padding or an AVB footer is fine.
     */
    internal fun payloadMinBytes(
        head: ByteArray,
        headerVersion: Int,
        kernelSize: Long,
        ramdiskSize: Long,
        pageSize: Int,
    ): Long? {
        val b = head.asLe()
        val page = if (headerVersion >= 3) {
            4096
        } else {
            if (pageSize < 2048 || pageSize > 65536 || pageSize and (pageSize - 1) != 0) return null
            pageSize
        }
        var pages = 1L + pages(kernelSize, page) + pages(ramdiskSize, page)
        if (headerVersion < 3) {
            pages += pages(u32(b, 24), page)
            if (headerVersion >= 1) {
                if (head.size < 1636) return null
                pages += pages(u32(b, 1632), page)
            }
            if (headerVersion >= 2) {
                if (head.size < 1652) return null
                pages += pages(u32(b, 1648), page)
            }
        } else if (headerVersion >= 4) {
            if (head.size < 1584) return null
            pages += pages(u32(b, 1580), page)
        }
        val bytes = pages * page
        return if (bytes < 0L) null else bytes
    }

    private fun pages(size: Long, page: Int): Long =
        if (size <= 0L) 0L else (size + page - 1) / page

    private fun u32(b: ByteBuffer, offset: Int): Long =
        b.getInt(offset).toLong() and 0xFFFFFFFFL

    /** A signed image ends with a 64-byte AVB footer that begins with "AVBf". */
    private fun hasAvbFooter(tail: ByteArray): Boolean {
        val magic = "AVBf".toByteArray(Charsets.ISO_8859_1)
        if (tail.size < 64) return false
        val start = tail.size - 64
        return (0 until 4).all { tail[start + it] == magic[it] }
    }

    private fun cString(data: ByteArray, offset: Int, max: Int): String {
        var end = offset
        while (end < offset + max && end < data.size && data[end] != 0.toByte()) end++
        return String(data, offset, end - offset, Charsets.ISO_8859_1)
    }

    /** os_version packs A.B.C in the high 21 bits and year/month in the low 11. */
    internal fun decodeOsVersion(raw: Int): Pair<String?, String?> {
        if (raw == 0) return null to null
        val v = raw ushr 11
        val p = raw and 0x7FF
        val a = (v ushr 14) and 0x7F
        val b = (v ushr 7) and 0x7F
        val c = v and 0x7F
        val year = (p ushr 4) + 2000
        val month = p and 0xF
        val patch = if (month in 1..12) "%04d-%02d".format(year, month) else null
        return (if (a in 1..99) "$a.$b.$c" else null) to patch
    }
}
