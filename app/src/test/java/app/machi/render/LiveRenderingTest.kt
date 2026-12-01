package app.machi.render

import app.machi.scene.DayPhase
import app.machi.scene.Lighting
import app.machi.scene.PhaseBlend
import app.machi.scene.Precip
import app.machi.scene.Rgb
import app.machi.scene.lerpTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Post-processing per mode, parked transitions, particles: the pure parts of the live mode. */
class LiveRenderingTest {

    // ---- RenderQuality (spec table "Постобработка", ThermalGovernor) ----

    @Test fun staticFrameKeepsTheM3PostProcessing() {
        val q = RenderQuality.of(FrameMode.ON_DEMAND, ThermalLevel.NORMAL)
        assertTrue(q.msaa)
        assertFalse(q.fxaa)
        assertTrue(q.depthOfField)
        assertTrue(q.bloom)
        assertFalse(q.dynamicResolution)
        assertEquals(q, RenderQuality.of(FrameMode.ON_DEMAND, ThermalLevel.WARM))
        assertEquals(q, RenderQuality.of(FrameMode.ON_DEMAND, ThermalLevel.BATTERY))
    }

    @Test fun animatedHasFxaaNoDofReducedBloomAndDynamicResolution() {
        val q = RenderQuality.of(FrameMode.ANIMATED, ThermalLevel.NORMAL)
        // FXAA: MSAA left dark specks where rain streaks cross the buildings.
        assertFalse(q.msaa)
        assertTrue(q.fxaa)
        assertFalse(q.depthOfField)
        assertTrue(q.bloom)
        assertTrue(q.bloomResolution < RenderQuality.BLOOM_FULL)
        assertTrue(q.dynamicResolution)
        assertEquals(0.6f, q.minScale)
        assertEquals(1.0f, q.maxScale)
    }

    @Test fun warmAnimationUsesFxaaNoBloomAndLowerResolution() {
        val q = RenderQuality.of(FrameMode.ANIMATED, ThermalLevel.WARM)
        assertFalse(q.msaa)
        assertTrue(q.fxaa)
        assertFalse(q.bloom)
        assertEquals(0.5f, q.minScale)
        assertEquals(0.8f, q.maxScale)
    }

    @Test fun hotStaticFramesAtThreeQuarters() {
        val q = RenderQuality.of(FrameMode.ON_DEMAND, ThermalLevel.HOT)
        assertTrue(q.fxaa)
        assertFalse(q.msaa)
        assertTrue(q.dynamicResolution)
        assertEquals(0.75f, q.minScale)
        assertEquals(0.75f, q.maxScale)
    }

    // ---- Ramps and fades ----

    @Test fun rampTakesThreeSecondsAndSnaps() {
        val r = Ramp(0f)
        r.target = 1f
        assertTrue(r.step(1_500))
        assertEquals(0.5f, r.value, 1e-6f)
        assertEquals(0.5f, r.eased, 1e-6f)
        r.step(1_500)
        assertTrue(r.settled)
        assertFalse(r.step(100))
        r.target = 0f
        r.step(300)
        assertTrue(r.snap())
        assertEquals(0f, r.value)
    }

    @Test fun easeHasNoJumps() {
        var prev = ease(0f)
        assertEquals(0f, prev)
        for (i in 1..100) {
            val v = ease(i / 100f)
            assertTrue(v - prev in 0f..0.016f)
            prev = v
        }
        assertEquals(1f, ease(1f))
    }

    @Test fun precipitationFadesInOverThreeSeconds() {
        val f = PrecipFader()
        f.setTarget(Precip.RAIN)
        f.step(16, animated = false)
        assertFalse("never in static frames", f.visible)
        f.step(0, animated = true)
        f.step(1_500, animated = true)
        assertTrue(f.visible)
        assertEquals(Precip.RAIN, f.kind)
        assertEquals(0.5f, f.level, 1e-6f)
        f.step(1_500, animated = true)
        assertEquals(1f, f.level)
    }

    @Test fun rainTurnsIntoSnowThroughZero() {
        val f = PrecipFader()
        f.setTarget(Precip.RAIN)
        repeat(4) { f.step(1_000, animated = true) }
        f.setTarget(Precip.SNOW)
        f.step(1_500, animated = true)
        assertEquals(Precip.RAIN, f.kind)
        assertEquals(0.5f, f.level, 1e-6f)
        f.step(1_500, animated = true)
        assertEquals(Precip.SNOW, f.kind)
        assertEquals(0f, f.level)
        f.step(3_000, animated = true)
        assertEquals(1f, f.level)
        f.setTarget(Precip.NONE)
        f.step(3_000, animated = true)
        assertFalse(f.visible)
        assertEquals(Precip.NONE, f.kind)
    }

    @Test fun leavingAnimationHidesParticlesAtOnce() {
        val f = PrecipFader()
        f.setTarget(Precip.SNOW)
        f.step(3_000, animated = true)
        assertTrue(f.visible)
        f.step(0, animated = false)
        assertFalse(f.visible)
    }

    // ---- Lighting transition ----

    private fun lighting(ev: Double, ibl: String, bg: Float, fog: Double = 0.0) = Lighting(
        blend = PhaseBlend(DayPhase.DAY, DayPhase.DAY, DayPhase.DAY, 0f),
        sunAzimuthDeg = 350.0,
        sunElevationDeg = 50.0,
        sunColor = Rgb(1f, 1f, 1f),
        sunLux = 100_000.0,
        ibl = ibl,
        iblIntensity = 8_000.0,
        background = Rgb(bg, bg, bg),
        ev100 = ev,
        emissive = 0f,
        bloom = 0f,
        shadows = true,
        grading = DayPhase.DAY,
        fogDensity = fog,
    )

    @Test fun lightingMovesLinearlyAndSwitchesSetsInTheMiddle() {
        val a = lighting(15.0, "day_clear", 0.8f)
        val b = lighting(13.0, "day_overcast", 0.4f, fog = 0.008).copy(sunAzimuthDeg = 10.0, shadows = false)
        val q = a.lerpTo(b, 0.25f)
        assertEquals(14.5, q.ev100, 1e-9)
        assertEquals(0.7f, q.background.r, 1e-6f)
        assertEquals("day_clear", q.ibl)
        assertTrue(q.shadows)
        assertEquals(0.002, q.fogDensity, 1e-9)
        assertTrue("short way round 350° → 10°", abs(q.sunAzimuthDeg - 355.0) < 1e-9)
        val h = a.lerpTo(b, 0.5f)
        assertEquals("day_overcast", h.ibl)
        assertFalse(h.shadows)
        assertEquals(a, a.lerpTo(b, 0f))
        assertEquals(b, a.lerpTo(b, 1f))
    }

    @Test fun materialValuesLerp() {
        val a = MaterialLook.Values(listOf(1f, 1f, 1f, 1f), 0.8f)
        val b = MaterialLook.Values(listOf(0.8f, 0.6f, 0.4f, 1f), 0.32f)
        val m = MaterialLook.lerp(a, b, 0.5f)
        assertEquals(listOf(0.9f, 0.8f, 0.7f, 1f), m.baseColor)
        assertEquals(0.56f, m.roughness, 1e-6f)
    }

    // ---- Precipitation mesh ----

    @Test fun precipMeshIsThousandsOfQuadsInOneBuffer() {
        val m = PrecipMesh.build()
        // A street-level camera: thousands of drops in the volume in front of it, 16-bit indices.
        assertTrue(m.count in 2000..16_383)
        assertEquals(m.count * 4, m.vertexCount)
        assertEquals(m.count * 4 * 3, m.positions.size)
        assertEquals(m.count * 4 * 2, m.corners.size)
        assertEquals(m.count * 4 * 4, m.custom.size)
        assertEquals(m.count * 6, m.indices.size)
        assertTrue(m.positions.all { it in -1f..1f })
        assertTrue(m.corners.all { it == -1f || it == 1f })
        assertEquals(m.vertexCount - 1, m.indices.maxOf { it.toInt() and 0xFFFF })
    }

    @Test fun precipCyclesAreWholeSoTheClockWrapsWithoutAJump() {
        val m = PrecipMesh.build()
        for (v in 0 until m.vertexCount) {
            val rain = m.custom[v * 4]
            val snow = m.custom[v * 4 + 1]
            assertEquals(rain, Math.round(rain).toFloat())
            assertEquals(snow, Math.round(snow).toFloat())
            val rainFall = PrecipMesh.WRAP_SECONDS / rain
            val snowFall = PrecipMesh.WRAP_SECONDS / snow
            assertTrue("rain $rainFall s", rainFall in PrecipMesh.RAIN_FALL_MIN_S - 0.1f..PrecipMesh.RAIN_FALL_MAX_S + 0.1f)
            assertTrue("snow $snowFall s", snowFall in PrecipMesh.SNOW_FALL_MIN_S - 1f..PrecipMesh.SNOW_FALL_MAX_S + 1f)
            assertTrue(m.custom[v * 4 + 2] in 0f..1f)
        }
        // All four corners of a quad share the drop's data.
        for (q in 0 until m.count) {
            val base = q * 16
            for (c in 1..3) for (k in 0..3) assertEquals(m.custom[base + k], m.custom[base + c * 4 + k])
        }
        assertEquals("deterministic", m.custom.toList(), PrecipMesh.build().custom.toList())
    }

    @Test fun particlesAreNeverBrighterThanTheirSurroundingsAtNight() {
        val night = floatArrayOf(0.01f, 0.012f, 0.03f)
        val day = floatArrayOf(0.6f, 0.75f, 0.9f)
        assertTrue(PrecipLook.snowColor(night).all { it < 0.2f })
        assertTrue(PrecipLook.snowColor(day).all { it > 0.8f })
        assertTrue("dim at night", PrecipLook.rainColor(night).all { it < 0.05f })
        // Additive: a streak adds a fraction of the sky's light, so it is soft but always lighter.
        assertTrue(PrecipLook.rainColor(day).zip(day.toList()).all { (r, b) -> r > 0.3f * b && r < 0.7f * b })
    }
}
