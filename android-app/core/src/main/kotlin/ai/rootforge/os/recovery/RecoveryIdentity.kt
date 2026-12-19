package ai.rootforge.os.recovery

import ai.rootforge.os.fastboot.TargetIdentity

/**
 * What a phone reports about itself for a recovery install. Built from
 * `getprop` (ADB, local `su`, or a dumped prop file). Blank / "unknown"
 * become null: unknown is not a wildcard.
 */
data class RecoveryIdentity(
    /** `ro.product.device` */
    val device: String? = null,
    /** `ro.build.product` */
    val product: String? = null,
    /** `ro.product.name` */
    val name: String? = null,
    val model: String? = null,
    /** `ro.boot.slot_suffix` normalised to `a` / `b`, or null. */
    val slot: String? = null,
    /** `ro.build.ab_update` parsed as a tri-state. */
    val abUpdate: Boolean? = null,
    /** `ro.serialno` / `ro.boot.serialno`. Unknown is not a wildcard. */
    val serial: String? = null,
) {
    /** Codenames to try against TWRP / PitchBlack, device first. */
    fun lookupNames(): List<String> =
        listOfNotNull(device, product, name).map { it.lowercase() }.distinct()

    /**
     * True only when this probe still describes [live]. A missing serial
     * on one side does not match a present serial; two phones of the
     * same model and slot are distinct when serials differ.
     */
    fun samePhone(live: RecoveryIdentity): Boolean =
        serial == live.serial && device == live.device && slot == live.slot

    companion object {
        private val PROP_LINE = Regex("""^\[([^]]+)]:\s*\[(.*)]$""")

        fun fromProps(props: Map<String, String>): RecoveryIdentity = RecoveryIdentity(
            device = TargetIdentity.clean(props["ro.product.device"]),
            product = TargetIdentity.clean(props["ro.build.product"] ?: props["ro.product.product"]),
            name = TargetIdentity.clean(props["ro.product.name"]),
            model = TargetIdentity.clean(props["ro.product.model"]),
            slot = TargetIdentity.normalizeSlot(props["ro.boot.slot_suffix"]),
            abUpdate = parseTri(props["ro.build.ab_update"]),
            // A blank or "unknown" `ro.serialno` must not hide `ro.boot.serialno`.
            // Desktop Detect stores every asked key, including an empty answer.
            serial = TargetIdentity.clean(props["ro.serialno"])
                ?: TargetIdentity.clean(props["ro.boot.serialno"]),
        )

        /** Parses `getprop` dump lines (`[key]: [value]`). Loose `key: value` lines are ignored. */
        fun parseGetprop(dump: String): Map<String, String> =
            dump.lineSequence().mapNotNull { line ->
                PROP_LINE.matchEntire(line.trim())?.let { it.groupValues[1] to it.groupValues[2] }
            }.toMap()

        /**
         * Props for a THIS_PHONE Detect. The live re-check runs `su -c getprop`,
         * which can read `ro.serialno`. An app's own `getprop` cannot: SELinux
         * hides `serialno_prop` from untrusted_app since Android 8. Detect must
         * keep the su dump, or the same-phone check sees a missing serial on
         * the probe and a present one on the live phone, and refuses every
         * dry-run and write.
         */
        fun thisPhoneProps(suDump: String?, appDump: String?): Map<String, String> {
            val su = suDump?.let { parseGetprop(it) }.orEmpty()
            if (su.isNotEmpty()) return su
            return appDump?.let { parseGetprop(it) }.orEmpty()
        }

        private fun parseTri(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
            "1", "true", "yes" -> true
            "0", "false", "no" -> false
            else -> null
        }
    }
}

enum class RecoverySource { THIS_PHONE, ADB_TARGET }

data class RecoveryProbe(
    val source: RecoverySource,
    val identity: RecoveryIdentity,
    val rooted: Boolean,
    /** `id` output or the error that told us su is missing. */
    val rootDetail: String,
    val layout: RecoveryLayout,
)
