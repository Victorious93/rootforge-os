// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.screen

/**
 * Builds the target-side `screenrecord` command. Android's `screenrecord` stops on
 * its own after `--time-limit` seconds (180 at most on stock builds) and writes an
 * MP4 that RootForge then pulls into the library. No audio: `screenrecord` records
 * the display only.
 */
object ScreenRecord {
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 180
    const val DEFAULT_SECONDS = 30
    const val REMOTE_PATH = "/sdcard/Download/rf-screenrecord.mp4"

    /** Parses the typed duration; null when it is not a whole number in range. */
    fun parseSeconds(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in MIN_SECONDS..MAX_SECONDS }

    fun command(seconds: Int): String {
        require(seconds in MIN_SECONDS..MAX_SECONDS) { "Recording length must be $MIN_SECONDS to $MAX_SECONDS seconds" }
        return "screenrecord --time-limit $seconds $REMOTE_PATH"
    }

    /** How long to wait for the shell: the recording plus time to close the file. */
    fun timeoutMs(seconds: Int): Long = (seconds + 30) * 1_000L

    /** Library name with a timestamp, so recordings do not overwrite each other. */
    fun libraryName(epochMs: Long): String = "rf-screenrecord-$epochMs.mp4"
}
