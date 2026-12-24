package ai.rootforge.os.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTweaksTest {
    @Test
    fun readsChangedSizeDensityAndSettings() {
        val out = """
            ##WM
            Physical size: 1080x2400
            Override size: 900x2000
            Physical density: 420
            Override density: 360
            ##ANIM
            0.5
            0.5
            0.5
            ##AWAKE
            7
        """.trimIndent()
        val s = DisplayTweaks.parse(out)
        assertEquals("1080x2400", s.physicalSize)
        assertEquals("900x2000", s.overrideSize)
        assertEquals(360, s.density)
        assertEquals(0.5f, s.animationScale)
        assertTrue(s.stayAwake)
        assertTrue(s.rows().contains("Density" to "360 dpi (changed; the phone's own is 420 dpi)"))
        assertTrue(s.rows().contains("Animations" to "0.5x speed"))
    }

    @Test
    fun unsetSettingsCountAsDefaults() {
        val out = "##WM\nPhysical size: 1080x2340\nPhysical density: 440\n##ANIM\nnull\nnull\n1.0\n##AWAKE\n0\n"
        val s = DisplayTweaks.parse(out)
        assertNull(s.overrideSize)
        assertEquals(440, s.density)
        assertEquals(listOf(null, null, 1f), s.animationScales)
        assertEquals(1f, s.animationScale)
        assertFalse(s.stayAwake)
        assertTrue(s.rows().contains("Screen size" to "1080x2340"))
    }

    @Test
    fun commandsAndLimits() {
        assertEquals(
            "settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0",
            DisplayAction.Animations(0f).command(),
        )
        assertEquals("settings put global window_animation_scale 0.5; settings put global transition_animation_scale 0.5; settings put global animator_duration_scale 0.5", DisplayAction.Animations(0.5f).command())
        assertNull(DisplayAction.Animations(7f).command())
        assertEquals("wm density 400", DisplayAction.Density(400).command())
        assertNull(DisplayAction.Density(80).command())
        assertNull(DisplayAction.Density(900).command())
        assertEquals("wm density reset", DisplayAction.ResetDensity.command())
        assertEquals("wm size reset", DisplayAction.ResetSize.command())
        assertEquals("settings put global stay_on_while_plugged_in 7", DisplayAction.StayAwake(true).command())
        assertEquals("1.5x", DisplayTweaks.scaleLabel(1.5f))
    }
}
