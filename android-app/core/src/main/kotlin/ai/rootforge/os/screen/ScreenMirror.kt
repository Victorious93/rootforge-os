// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.screen

/**
 * Live mirroring on the desktop client goes through scrcpy (Genymobile, Apache-2.0), run
 * as a separate program the owner installs. RootForge ships none of its code; it only
 * starts it with fixed arguments and the same `adb` the app uses.
 */
object ScreenMirror {
    const val RELEASES_PAGE = "https://github.com/Genymobile/scrcpy/releases"
    const val DEFAULT_MAX_SIZE = 1280

    private val SERIAL = Regex("^[A-Za-z0-9._:-]{1,128}$")

    fun isValidSerial(serial: String): Boolean = SERIAL.matches(serial)

    /** Arguments after the `scrcpy` executable. The serial comes from `adb devices`, never from typed text. */
    fun args(serial: String, maxSize: Int = DEFAULT_MAX_SIZE): List<String> {
        require(isValidSerial(serial)) { "Not an adb serial" }
        require(maxSize in 320..4096) { "max size out of range" }
        return listOf("--serial", serial, "--max-size", maxSize.toString(), "--window-title", "RootForge mirror")
    }

    /** What to tell the owner when scrcpy is not on PATH. */
    fun installHint(windows: Boolean, mac: Boolean): String = when {
        windows -> "scrcpy is not installed. Download the Windows release from $RELEASES_PAGE, unzip it, and add the folder to PATH."
        mac -> "scrcpy is not installed. Install it with Homebrew (brew install scrcpy) or from $RELEASES_PAGE."
        else -> "scrcpy is not installed. Install it with your package manager (for example sudo apt install scrcpy) or from $RELEASES_PAGE."
    }
}
