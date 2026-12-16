// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.mtk

/**
 * MediaTek BROM / preloader support on the desktop client, through bkerler's mtkclient
 * (GPL-3.0), which the owner installs as a separate program. RootForge copies none of
 * its code: it starts `mtk` with fixed argument lists built here.
 *
 * This first step is read-only: list the partition table and back up one partition
 * into the library. Writing, erasing and unlocking stay with mtkclient itself.
 */
object MtkClient {
    const val PROJECT_PAGE = "https://github.com/bkerler/mtkclient"

    /** mtkclient waits for a phone in BROM / preloader mode; give the owner time to plug it in. */
    const val TIMEOUT_MS = 5 * 60_000L

    private val PARTITION = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private val FILE_NAME = Regex("^[A-Za-z0-9_.-]{1,128}$")

    fun isValidPartition(name: String): Boolean = PARTITION.matches(name) && name != "." && name != ".."

    /** `mtk printgpt`: read the partition table. */
    fun printGptArgs(): List<String> = listOf("printgpt")

    /** `mtk r <partition> <file>`: read one partition to a file. */
    fun readPartitionArgs(partition: String, outFile: String): List<String> {
        require(isValidPartition(partition)) { "Not a partition name" }
        return listOf("r", partition, outFile)
    }

    /** Library name for a backup, so backups never overwrite each other. */
    fun backupName(partition: String, epochMs: Long): String {
        require(isValidPartition(partition)) { "Not a partition name" }
        val name = "mtk-$partition-$epochMs.img"
        check(FILE_NAME.matches(name))
        return name
    }

    /** Partition names from `printgpt` output. mtkclient prints one `<name>: Offset ...` line per partition. */
    fun parseGpt(output: String): List<String> =
        output.lineSequence()
            .map { it.trim() }
            .mapNotNull { line ->
                val name = line.substringBefore(':', missingDelimiterValue = "").trim()
                name.takeIf { line.contains("Offset", ignoreCase = true) && isValidPartition(it) }
            }
            .distinct()
            .toList()

    fun installHint(windows: Boolean): String =
        if (windows) {
            "mtkclient is not installed. Follow the Windows steps at $PROJECT_PAGE (Python, the MediaTek driver and UsbDk), then make sure `mtk` is on PATH."
        } else {
            "mtkclient is not installed. Install it from $PROJECT_PAGE (for example pip install of a clone), then make sure `mtk` is on PATH."
        }

    /** What to do with the phone, shown before every run. */
    const val HOW_TO_CONNECT =
        "Power the phone off, hold the key combination for BROM or preloader mode (often Volume Up + Volume Down), and plug it in when RootForge says it is waiting."
}
