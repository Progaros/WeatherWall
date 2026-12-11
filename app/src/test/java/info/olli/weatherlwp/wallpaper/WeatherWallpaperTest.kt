package info.olli.weatherlwp.wallpaper

import android.content.ComponentCallbacks2
import info.olli.weatherlwp.rendering.SurfaceRenderLoop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [WeatherWallpaper] and [SurfaceRenderLoop] pacing/lifecycle behavior.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeatherWallpaperTest {

    @Test
    fun `atmosphere phase bucketing maps night, blue hour, golden hour, and day`() {
        assertEquals(0, WeatherWallpaper.bucketAtmospherePhase(-1.0f))
        assertEquals(3, WeatherWallpaper.bucketAtmospherePhase(-0.5f))
        assertEquals(1, WeatherWallpaper.bucketAtmospherePhase(0.0f))
        assertEquals(2, WeatherWallpaper.bucketAtmospherePhase(0.8f))
    }

    @Test
    fun `render threshold subtracts pacing slack and stays positive`() {
        val t30 = SurfaceRenderLoop.computeRenderThresholdNanos(30)
        val t60 = SurfaceRenderLoop.computeRenderThresholdNanos(60)
        assertEquals(1_000_000_000L / 30L - SurfaceRenderLoop.FRAME_PACING_SLACK_NANOS, t30)
        assertEquals(1_000_000_000L / 60L - SurfaceRenderLoop.FRAME_PACING_SLACK_NANOS, t60)
        assertTrue(t30 > t60)
        assertTrue(SurfaceRenderLoop.computeRenderThresholdNanos(0) > 0L)
    }

    @Test
    fun `engine computeEffectiveFps respects power-save cap and idle mode`() {
        val service = Robolectric.buildService(WeatherWallpaper::class.java).create().get()
        val engine = service.onCreateEngine() as WeatherWallpaper.WeatherEngine

        val targetField = WeatherWallpaper.WeatherEngine::class.java.getDeclaredField("targetFps").apply { isAccessible = true }
        val idleFpsField = WeatherWallpaper.WeatherEngine::class.java.getDeclaredField("idleFps").apply { isAccessible = true }
        val isIdleField = WeatherWallpaper.WeatherEngine::class.java.getDeclaredField("isIdle").apply { isAccessible = true }
        val powerSaveField = WeatherWallpaper.WeatherEngine::class.java.getDeclaredField("powerSaveActive").apply { isAccessible = true }

        targetField.setInt(engine, 60)
        idleFpsField.setInt(engine, 10)
        isIdleField.setBoolean(engine, false)
        powerSaveField.setBoolean(engine, false)
        assertEquals(60, engine.computeEffectiveFps())

        // Battery Saver caps active FPS to POWER_SAVE_MAX_FPS (30)
        powerSaveField.setBoolean(engine, true)
        assertEquals(WeatherWallpaper.POWER_SAVE_MAX_FPS, engine.computeEffectiveFps())

        // Idle mode overrides with lower idleFps
        isIdleField.setBoolean(engine, true)
        assertEquals(10, engine.computeEffectiveFps())

        // Lower target FPS is not raised by power-save cap
        isIdleField.setBoolean(engine, false)
        targetField.setInt(engine, 20)
        assertEquals(20, engine.computeEffectiveFps())
    }

    @Test
    fun `service creates engine and handles onTrimMemory safely`() {
        val controller = Robolectric.buildService(WeatherWallpaper::class.java).create()
        val service = controller.get()
        val engine = service.onCreateEngine()
        assertNotNull(engine)

        // Should not throw even when no engines have completed onCreate
        service.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        controller.destroy()
    }
}
