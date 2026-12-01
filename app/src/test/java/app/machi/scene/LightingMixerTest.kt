package app.machi.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LightingMixerTest {

    private fun preset(
        az: Double, el: Double, color: Rgb, lux: Double, ibl: String, ev: Double,
        emissive: Boolean = false, bloom: Boolean = false, shadows: Boolean = true, darkEv: Double = 1.0,
    ) = ScenePreset(
        sunAzimuthDeg = az, sunElevationDeg = el, sunColor = color, sunLux = lux,
        ibl = ibl, iblIntensity = lux / 4, background = color, ev100 = ev,
        emissive = emissive, bloom = bloom, shadows = shadows, grading = GradingSpec(), darkModeEv = darkEv,
    )

    private val presets = mapOf(
        DayPhase.NIGHT to preset(200.0, 35.0, Rgb(0f, 0f, 0.2f), 4000.0, "night", 10.0, emissive = true, bloom = true, shadows = false, darkEv = 0.0),
        DayPhase.DAWN to preset(100.0, 14.0, Rgb(0.8f, 0.5f, 0.4f), 40000.0, "day_clear", 13.6, darkEv = 0.5),
        DayPhase.DAY to preset(135.0, 50.0, Rgb(1f, 1f, 1f), 100000.0, "day_clear", 15.0),
        DayPhase.GOLDEN to preset(235.0, 16.0, Rgb(1f, 0.6f, 0.2f), 80000.0, "day_clear", 14.4),
        DayPhase.DUSK to preset(255.0, 8.0, Rgb(0.6f, 0.3f, 0.4f), 16000.0, "night", 12.0, emissive = true, bloom = true, darkEv = 0.5),
    )

    @Test fun purePresetIsCopied() {
        val l = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY))
        assertEquals(135.0, l.sunAzimuthDeg, 1e-9)
        assertEquals(50.0, l.sunElevationDeg, 1e-9)
        assertEquals(100000.0, l.sunLux, 1e-9)
        assertEquals("day_clear", l.ibl)
        assertEquals(15.0, l.ev100, 1e-9)
        assertEquals(0f, l.emissive)
        assertEquals(0f, l.bloom)
        assertTrue(l.shadows)
        assertEquals(DayPhase.DAY, l.grading)
    }

    @Test fun nightPresetLightsUpAndHasNoShadows() {
        val l = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.NIGHT))
        assertEquals(1f, l.emissive)
        assertEquals(1f, l.bloom)
        assertFalse(l.shadows)
        assertEquals("night", l.ibl)
    }

    @Test fun continuousParametersBlendLinearly() {
        val l = LightingMixer.mix(presets, PhaseBlend(DayPhase.DAWN, DayPhase.NIGHT, DayPhase.DAWN, 0.25f))
        assertEquals(10.0 + (13.6 - 10.0) * 0.25, l.ev100, 1e-9)
        assertEquals(4000.0 + 36000.0 * 0.25, l.sunLux, 1e-6)
        assertEquals(35.0 + (14.0 - 35.0) * 0.25, l.sunElevationDeg, 1e-9)
        assertEquals(0.8f * 0.25f, l.sunColor.r, 1e-6f)
        assertEquals(0.75f, l.emissive, 1e-6f) // lights fade out instead of switching off
        assertEquals(0.75f, l.bloom, 1e-6f)
    }

    @Test fun discreteParametersSwitchInTheMiddle() {
        val before = LightingMixer.mix(presets, PhaseBlend(DayPhase.DAWN, DayPhase.NIGHT, DayPhase.DAWN, 0.49f))
        val after = LightingMixer.mix(presets, PhaseBlend(DayPhase.DAWN, DayPhase.NIGHT, DayPhase.DAWN, 0.5f))
        assertEquals("night", before.ibl)
        assertEquals(DayPhase.NIGHT, before.grading)
        assertFalse(before.shadows)
        assertEquals("day_clear", after.ibl)
        assertEquals(DayPhase.DAWN, after.grading)
        assertTrue(after.shadows)
    }

    @Test fun sunAzimuthTakesTheShortWayRound() {
        assertEquals(355.0, LightingMixer.lerpAngle(340.0, 10.0, 0.5), 1e-9)
        assertEquals(5.0, LightingMixer.lerpAngle(350.0, 20.0, 0.5), 1e-9)
        assertEquals(227.5, LightingMixer.lerpAngle(200.0, 255.0, 0.5), 1e-9)
    }

    @Test fun overcastSwitchesShadowsOff() {
        assertTrue(LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 0.85f)).shadows)
        assertFalse(LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 0.86f)).shadows)
    }

    @Test fun cloudsWeakenTheSunFromOneToAThird() {
        val clear = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY))
        val half = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 0.5f))
        val full = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 1f))
        assertEquals(100000.0, clear.sunLux, 1e-6)
        assertEquals(100000.0 * 0.675, half.sunLux, 0.1)
        assertEquals(100000.0 * 0.35, full.sunLux, 0.1)
    }

    @Test fun cloudsSwapClearIblForOvercastWithMatchedIntensity() {
        val day = presets.getValue(DayPhase.DAY)
        val partly = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 0.49f))
        val cloudy = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 0.5f))
        assertEquals("day_clear", partly.ibl)
        assertEquals("day_overcast", cloudy.ibl)
        // The overcast HDRI is brighter: its intensity is scaled down so the ambient level does not jump.
        val ratio = cloudy.iblIntensity / partly.iblIntensity
        assertEquals(LightingMixer.OVERCAST_IBL_SCALE * (1 + 0.25 * 0.5) / (1 + 0.25 * 0.49), ratio, 1e-6)
        assertTrue(cloudy.iblIntensity < day.iblIntensity * 1.2)
        // Night never swaps to a day set.
        assertEquals("night", LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.NIGHT), sky = SkyState(1f)).ibl)
        assertEquals(setOf("night", "day_clear", "day_overcast"), LightingMixer.iblSets(presets))
    }

    @Test fun cloudsTurnTheBackgroundGrey() {
        val p = presets.mapValues { (_, v) -> v.copy(background = Rgb(0.4f, 0.6f, 0.9f)) }
        val clear = LightingMixer.mix(p, PhaseBlend.pure(DayPhase.DAY)).background
        val cloudy = LightingMixer.mix(p, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 1f)).background
        fun spread(c: Rgb) = maxOf(c.r, c.g, c.b) - minOf(c.r, c.g, c.b)
        assertTrue(spread(cloudy) < spread(clear) * 0.5f)
        assertEquals(clear.luminance(), cloudy.luminance(), 1e-4f) // greyer, not darker
    }

    @Test fun stormDarkensTheSkyWithoutFlashes() {
        val rain = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 1f))
        val storm = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(cloudiness = 1f, storm = true))
        assertEquals(rain.background.luminance() * LightingMixer.STORM_SKY, storm.background.luminance(), 1e-4f)
        // Nothing else jumps: same sun, same exposure, no emissive or bloom.
        assertEquals(rain.sunLux, storm.sunLux, 1e-9)
        assertEquals(rain.ev100, storm.ev100, 1e-9)
        assertEquals(0f, storm.bloom)
        assertEquals(0f, storm.emissive)
    }

    @Test fun hazeAndFogUseTheCityDensities() {
        val fog = FogConfig(hazeDensity = 0.003, fogDensity = 0.02, hazeMaxOpacity = 0.2f, fogMaxOpacity = 0.7f)
        val none = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), fog = fog)
        val haze = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(fog = FogLevel.HAZE), fog = fog)
        val thick = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), sky = SkyState(fog = FogLevel.FOG), fog = fog)
        assertEquals(0.0, none.fogDensity, 0.0)
        assertEquals(0.003, haze.fogDensity, 0.0)
        assertEquals(0.2f, haze.fogMaxOpacity)
        assertEquals(0.02, thick.fogDensity, 0.0)
        assertEquals(0.7f, thick.fogMaxOpacity)
    }

    @Test fun darkModeDimsTheDayButNotTheNight() {
        val day = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.DAY), darkMode = true)
        assertEquals(16.0, day.ev100, 1e-9) // −1 EV of light = +1 EV100
        assertEquals(0.5f, day.background.r, 1e-6f)
        val night = LightingMixer.mix(presets, PhaseBlend.pure(DayPhase.NIGHT), darkMode = true)
        assertEquals(10.0, night.ev100, 1e-9)
        assertEquals(0.2f, night.background.b, 1e-6f)
    }

    @Test fun equalInputsGiveEqualLighting() {
        val a = LightingMixer.mix(presets, PhaseBlend(DayPhase.DUSK, DayPhase.DUSK, DayPhase.NIGHT, 0.3f))
        val b = LightingMixer.mix(presets, PhaseBlend(DayPhase.DUSK, DayPhase.DUSK, DayPhase.NIGHT, 0.3f))
        assertEquals(a, b)
    }
}
