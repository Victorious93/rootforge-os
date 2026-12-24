// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.display

/** Screen size and density as `wm` reports them, and the animation and stay-awake settings. */
data class DisplayState(
    val physicalSize: String?,
    val overrideSize: String?,
    val physicalDensity: Int?,
    val overrideDensity: Int?,
    /** window, transition and animator scales, in that order; null where the setting was never changed (Android uses 1). */
    val animationScales: List<Float?>,
    /** `stay_on_while_plugged_in`: 0 off, otherwise a bit mask of AC (1), USB (2), wireless (4), dock (8). */
    val stayAwakeMask: Int?,
) {
    val density: Int? get() = overrideDensity ?: physicalDensity
    val stayAwake: Boolean get() = (stayAwakeMask ?: 0) != 0

    /** One scale when all three agree (unset counts as 1), else null. */
    val animationScale: Float?
        get() = animationScales.map { it ?: 1f }.distinct().singleOrNull()

    fun rows(): List<Pair<String, String>> = buildList {
        physicalSize?.let { add("Screen size" to (overrideSize?.let { o -> "$o (changed; the phone's own is $it)" } ?: it)) }
        physicalDensity?.let { add("Density" to (overrideDensity?.let { o -> "$o dpi (changed; the phone's own is $it dpi)" } ?: "$it dpi")) }
        add("Animations" to (animationScale?.let { if (it == 0f) "off" else "${DisplayTweaks.scaleLabel(it)} speed" } ?: animationScales.joinToString(" / ") { DisplayTweaks.scaleLabel(it ?: 1f) }))
        add("Stay awake while charging" to if (stayAwake) "on" else "off")
    }
}

/** A change from the Display tweaks card. Each one can be undone from the same card. */
sealed class DisplayAction {
    data class Animations(val scale: Float) : DisplayAction()
    data class Density(val dpi: Int) : DisplayAction()
    data object ResetDensity : DisplayAction()
    data object ResetSize : DisplayAction()
    data class StayAwake(val on: Boolean) : DisplayAction()

    val label: String
        get() = when (this) {
            is Animations -> if (scale == 0f) "Turn animations off" else "Set animations to ${DisplayTweaks.scaleLabel(scale)}"
            is Density -> "Set density to $dpi dpi"
            ResetDensity -> "Reset density"
            ResetSize -> "Reset screen size"
            is StayAwake -> if (on) "Keep the screen on while charging" else "Let the screen sleep while charging"
        }

    /** The shell command, or null when a value is outside what the card allows. */
    fun command(): String? = when (this) {
        is Animations -> if (scale in DisplayTweaks.SCALES) {
            val v = DisplayTweaks.scaleLabel(scale).removeSuffix("x")
            DisplayTweaks.ANIMATION_KEYS.joinToString("; ") { "settings put global $it $v" }
        } else null
        is Density -> if (dpi in DisplayTweaks.DENSITY_RANGE) "wm density $dpi" else null
        ResetDensity -> "wm density reset"
        ResetSize -> "wm size reset"
        // 7 = AC, USB and wireless chargers, the value Developer options' own switch writes.
        is StayAwake -> "settings put global stay_on_while_plugged_in ${if (on) 7 else 0}"
    }
}

/**
 * Display tweaks other ADB tools offer (ADB AppControl, Bugjaeger): animation speed, screen density, and keeping the
 * screen on while charging. Every change uses Android's own `wm` and `settings` commands and can be reset from the
 * same card; a density outside [DENSITY_RANGE] is refused because it can leave the screen too small or too large to
 * use.
 */
object DisplayTweaks {
    val ANIMATION_KEYS = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
    val SCALES = listOf(0f, 0.5f, 1f, 1.5f)
    val DENSITY_RANGE = 160..640

    const val COMMAND = "echo '##WM'; wm size; wm density; echo '##ANIM'; " +
        "settings get global window_animation_scale; settings get global transition_animation_scale; settings get global animator_duration_scale; " +
        "echo '##AWAKE'; settings get global stay_on_while_plugged_in"

    fun scaleLabel(scale: Float): String = (if (scale == scale.toInt().toFloat()) "${scale.toInt()}" else "$scale") + "x"

    private val SIZE = Regex("""^(Physical|Override) size:\s*(\d+x\d+)""")
    private val DENSITY = Regex("""^(Physical|Override) density:\s*(\d+)""")

    fun parse(output: String): DisplayState {
        val sections = mutableMapOf<String, MutableList<String>>()
        var current: String? = null
        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.startsWith("##")) { current = line.removePrefix("##"); sections[current] = mutableListOf(); continue }
            current?.let { sections.getValue(it) += line }
        }
        var ps: String? = null; var os: String? = null; var pd: Int? = null; var od: Int? = null
        for (l in sections["WM"].orEmpty()) {
            SIZE.find(l)?.let { if (it.groupValues[1] == "Physical") ps = it.groupValues[2] else os = it.groupValues[2] }
            DENSITY.find(l)?.let { if (it.groupValues[1] == "Physical") pd = it.groupValues[2].toInt() else od = it.groupValues[2].toInt() }
        }
        val anim = sections["ANIM"].orEmpty().filter { it.isNotEmpty() }.take(3).map { it.toFloatOrNull()?.takeIf { f -> f >= 0f } }
        val awake = sections["AWAKE"].orEmpty().firstOrNull { it.isNotEmpty() }?.toIntOrNull()
        return DisplayState(ps, os, pd, od, anim + List(3 - anim.size) { null }, awake)
    }
}
