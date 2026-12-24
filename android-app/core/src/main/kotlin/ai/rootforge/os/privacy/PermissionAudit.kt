// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.privacy

/** A kind of private data or hardware that Android guards with permissions. */
enum class PermissionGroup(val label: String, val permissions: Set<String>) {
    CAMERA("Camera", setOf("CAMERA")),
    MICROPHONE("Microphone", setOf("RECORD_AUDIO")),
    LOCATION("Location", setOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION")),
    CONTACTS("Contacts", setOf("READ_CONTACTS", "WRITE_CONTACTS", "GET_ACCOUNTS")),
    SMS("Text messages", setOf("READ_SMS", "SEND_SMS", "RECEIVE_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH")),
    CALL_LOG("Call log", setOf("READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS")),
    PHONE("Phone", setOf("READ_PHONE_STATE", "READ_PHONE_NUMBERS", "CALL_PHONE", "ANSWER_PHONE_CALLS")),
    CALENDAR("Calendar", setOf("READ_CALENDAR", "WRITE_CALENDAR")),
    BODY_SENSORS("Body sensors", setOf("BODY_SENSORS", "BODY_SENSORS_BACKGROUND")),
    ACTIVITY("Physical activity", setOf("ACTIVITY_RECOGNITION")),
    FILES("Photos, media and files", setOf("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO")),
    NEARBY("Nearby devices", setOf("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "BLUETOOTH_ADVERTISE", "NEARBY_WIFI_DEVICES", "UWB_RANGING")),
    ;

    companion object {
        fun of(permission: String): PermissionGroup? {
            val short = permission.removePrefix("android.permission.")
            return entries.firstOrNull { short in it.permissions }
        }
    }
}

/** One app installed by the user and the guarded permissions Android has granted it. */
data class AppGrants(val packageName: String, val granted: Set<String>) {
    val groups: Set<PermissionGroup> get() = granted.mapNotNull(PermissionGroup::of).toSet()
    val backgroundLocation: Boolean get() = "android.permission.ACCESS_BACKGROUND_LOCATION" in granted
}

data class PermissionReport(val apps: List<AppGrants>) {
    /** Each group with the apps holding it, groups with the most apps first; groups no app holds are left out. */
    fun byGroup(): List<Pair<PermissionGroup, List<String>>> =
        PermissionGroup.entries
            .map { g -> g to apps.filter { g in it.groups }.map { it.packageName }.sorted() }
            .filter { it.second.isNotEmpty() }
            .sortedByDescending { it.second.size }

    /** Apps that may use the camera, the microphone and location together: the combination worth a look first. */
    fun watchList(): List<String> = apps
        .filter { it.groups.containsAll(setOf(PermissionGroup.CAMERA, PermissionGroup.MICROPHONE, PermissionGroup.LOCATION)) }
        .map { it.packageName }.sorted()

    fun backgroundLocation(): List<String> = apps.filter { it.backgroundLocation }.map { it.packageName }.sorted()
}

/**
 * Which apps the user installed hold camera, microphone, location and the other guarded permissions, across the whole
 * phone in one pass: `pm list packages -3`, then the `granted=true` lines of `dumpsys package` for each. Read-only;
 * use App manager to revoke. Apps that came with the phone are left out, so the list stays short enough to read.
 */
object PermissionAudit {
    private const val MARK = "##PKG "
    const val COMMAND = "for p in \$(pm list packages -3 2>/dev/null | cut -d: -f2); do echo \"$MARK\$p\"; " +
        "dumpsys package \"\$p\" 2>/dev/null | grep -E 'android\\.permission\\.[A-Z_]+: granted=true'; done"

    private val PACKAGE = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""")
    private val GRANT = Regex("""(android\.permission\.[A-Z_]+): granted=true""")

    fun parse(output: String): PermissionReport {
        val apps = linkedMapOf<String, MutableSet<String>>()
        var current: String? = null
        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.startsWith(MARK)) {
                current = line.removePrefix(MARK).trim().takeIf { PACKAGE.matches(it) }
                current?.let { apps.getOrPut(it) { linkedSetOf() } }
                continue
            }
            val pkg = current ?: continue
            GRANT.find(line)?.let { m -> if (PermissionGroup.of(m.groupValues[1]) != null) apps.getValue(pkg) += m.groupValues[1] }
        }
        return PermissionReport(apps.map { (k, v) -> AppGrants(k, v) })
    }
}
