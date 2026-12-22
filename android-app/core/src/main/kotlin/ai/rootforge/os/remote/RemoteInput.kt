// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.remote

/** Keys the ADB screen can press on the phone, with Android's `KEYCODE_` name. */
enum class RemoteKey(val label: String, val keycode: String) {
    HOME("Home", "KEYCODE_HOME"),
    BACK("Back", "KEYCODE_BACK"),
    RECENTS("Recent apps", "KEYCODE_APP_SWITCH"),
    WAKE("Wake", "KEYCODE_WAKEUP"),
    SLEEP("Screen off", "KEYCODE_SLEEP"),
    POWER("Power", "KEYCODE_POWER"),
    VOLUME_UP("Volume up", "KEYCODE_VOLUME_UP"),
    VOLUME_DOWN("Volume down", "KEYCODE_VOLUME_DOWN"),
    MUTE("Mute", "KEYCODE_VOLUME_MUTE"),
    ENTER("Enter", "KEYCODE_ENTER"),
    DELETE("Delete", "KEYCODE_DEL"),
    ;

    val command: String get() = "input keyevent $keycode"
}

/**
 * `input text` for typing into the phone from the ADB screen. Android's `input text` types ASCII only and reads
 * `%s` as a space, so text is held to printable ASCII without `%` or `'`, and sent inside single quotes, where the
 * phone's shell takes every other character as it is. The text itself is never written to the log: it may be a
 * password.
 */
object RemoteText {
    const val MAX_CHARS = 500

    /** Why [text] cannot be typed, or null when it can. */
    fun problem(text: String): String? = when {
        text.isEmpty() -> "Type something to send."
        text.length > MAX_CHARS -> "Send at most $MAX_CHARS characters at a time."
        text.any { it.code !in 0x20..0x7e } -> "The phone's input command types plain ASCII only (no accents, emoji or line breaks)."
        '%' in text || '\'' in text -> "% and ' cannot be typed this way."
        else -> null
    }

    /** The shell command, or null when [problem] is not null. Spaces go as `%s`, as `input text` expects. */
    fun command(text: String): String? {
        if (problem(text) != null) return null
        return "input text '${text.replace(" ", "%s")}'"
    }
}
