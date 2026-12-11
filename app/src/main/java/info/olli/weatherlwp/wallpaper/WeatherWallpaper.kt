package info.olli.weatherlwp.wallpaper

import android.app.WallpaperColors
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import androidx.core.content.ContextCompat
import info.olli.weatherlwp.BuildConfig
import info.olli.weatherlwp.PreferenceDefaults
import info.olli.weatherlwp.PreferenceKeys
import info.olli.weatherlwp.simulation.SimulationSettings
import info.olli.weatherlwp.simulation.SimulationSettingsRepository
import info.olli.weatherlwp.rendering.ParallaxScene
import info.olli.weatherlwp.rendering.RenderConstants
import info.olli.weatherlwp.rendering.SurfaceRenderLoop
import info.olli.weatherlwp.weather.WeatherRepository
import info.olli.weatherlwp.parallax.ParallaxSensorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WeatherWallpaper : WallpaperService() {
    companion object {
        private const val TAG = "WeatherWallpaper"

        // When the OS Battery Saver is active, cap the active frame rate to conserve power.
        // This only ever lowers the rate; idle mode still applies its own (lower) cap.
        internal const val POWER_SAVE_MAX_FPS = 30
        /** Bucket atmosphere phase into discrete categories: 0=night, 1=golden hour, 2=day, 3=blue hour. */
        internal fun bucketAtmospherePhase(phaseVal: Float): Int = when {
            phaseVal >= 0.5f -> 2
            phaseVal >= -0.25f -> 1
            phaseVal >= -0.75f -> 3
            else -> 0
        }
    }

    // Engines receive no onTrimMemory themselves; the service forwards it. Main thread only.
    private val activeEngines = LinkedHashSet<WeatherEngine>()

    override fun onCreateEngine(): Engine = WeatherEngine()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        for (engine in activeEngines.toList()) {
            engine.handleTrimMemory(level)
        }
    }

    inner class WeatherEngine : Engine() {
        @Volatile private var isVisible: Boolean = false

        // OS Battery Saver awareness: cached flag updated via broadcast, capping FPS when active.
        private var powerManager: PowerManager? = null
        @Volatile private var powerSaveActive = false
        private var powerSaveReceiver: BroadcastReceiver? = null

        private lateinit var renderLoop: SurfaceRenderLoop
        private lateinit var sensorManager: ParallaxSensorManager
        private lateinit var scene: ParallaxScene
        private val weatherRepo = WeatherRepository
        private lateinit var settingsRepository: SimulationSettingsRepository
        private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var settingsCollectionJob: Job? = null
        @Volatile private var currentSettings: SimulationSettings = SimulationSettings.fromSnapshot(emptyMap<String, Any?>())
        
        // Track atmosphere phase for notifyColorsChanged()
        private var lastAtmospherePhase = -1

        private fun fallbackSkyClearColor(phase: Int): Int = when (phase) {
            1 -> RenderConstants.SKY_DAWN_TOP
            2 -> RenderConstants.SKY_DAY_TOP
            3 -> RenderConstants.SKY_DUSK_TOP
            else -> RenderConstants.SKY_NIGHT_TOP
        }

        // Preferences (read on render thread, written on main thread)
        @Volatile private var targetFps = 30

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            activeEngines.add(this)
            // This wallpaper uses device tilt for parallax, not scroll offsets.
            // Disabling offset notifications is a performance optimization per Android docs.
            setOffsetNotificationsEnabled(false)
            try {
                powerManager = this@WeatherWallpaper.getSystemService(Context.POWER_SERVICE) as? PowerManager
                powerSaveActive = powerManager?.isPowerSaveMode == true
                registerPowerSaveReceiver()
                renderLoop = SurfaceRenderLoop(
                    tag = TAG,
                    threadName = "WallpaperRenderThread",
                    traceSectionName = "Wallpaper_Frame",
                    targetFpsProvider = { computeEffectiveFps() },
                    surfaceHolderProvider = { if (isVisible) this.surfaceHolder else null },
                    onBeforeFrame = { updateIdleState() },
                    onDrawFrame = { canvas, deltaTimeMs, _ -> renderSceneFrame(canvas, deltaTimeMs) },
                    onAfterDraw = { dt -> trackPerfMetrics(dt) }
                )
                sensorManager = ParallaxSensorManager(this@WeatherWallpaper, callbackHandler = renderLoop.handler)
                settingsRepository = SimulationSettingsRepository(this@WeatherWallpaper)
                currentSettings = settingsRepository.settingsFlow.value
                scene = ParallaxScene(this@WeatherWallpaper, sensorManager, weatherRepo)
                applySettings(currentSettings)
                startSettingsCollection()
            } catch (e: Exception) {
                Log.e(TAG, "Error in onCreate", e)
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            try {
                // Some wallpaper preview flows create a surface without reliably calling
                // onVisibilityChanged(true) first. Treat a created surface as visible.
                isVisible = true
                startRender()
                // Paint at least one frame immediately so previews don't stay black.
                if (::renderLoop.isInitialized) {
                    renderLoop.renderImmediateFrame()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in onSurfaceCreated", e)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            try {
                isVisible = false
                if (::renderLoop.isInitialized) {
                    renderLoop.stopAndWait {
                        if (::scene.isInitialized) {
                            scene.stop()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in onSurfaceDestroyed", e)
            }
            super.onSurfaceDestroyed(holder)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            try {
                if (::renderLoop.isInitialized) {
                    // Reset frame timing when surface geometry changes to avoid delta spikes.
                    renderLoop.resetTiming()
                    // Render one frame immediately so resized surfaces don't show stale buffers.
                    if (isVisible && width > 0 && height > 0) {
                        renderLoop.renderImmediateFrame()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in onSurfaceChanged", e)
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.isVisible = visible
            try {
                if (visible) {
                    Log.d(TAG, "Wallpaper visible - starting render loop and sensors")
                    startRender()
                } else {
                    Log.d(TAG, "Wallpaper hidden - stopping render loop and sensors (battery optimization)")
                    stopRender()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in onVisibilityChanged", e)
            }
        }

        override fun onDestroy() {
            isVisible = false
            activeEngines.remove(this)

            runCatching { unregisterPowerSaveReceiver() }
                .onFailure { Log.e(TAG, "Error unregistering power-save receiver", it) }

            // Stop settings collection before closing repository/scope.
            runCatching {
                settingsCollectionJob?.cancel()
                settingsCollectionJob = null
            }.onFailure { Log.e(TAG, "Error cancelling settings collection", it) }

            if (::settingsRepository.isInitialized) {
                runCatching { settingsRepository.close() }
                    .onFailure { Log.e(TAG, "Error closing settings repository", it) }
            }

            runCatching { engineScope.cancel() }
                .onFailure { Log.e(TAG, "Error cancelling engine scope", it) }

            if (::renderLoop.isInitialized) {
                runCatching {
                    renderLoop.destroy {
                        if (::scene.isInitialized) {
                            scene.stop()
                            if (::sensorManager.isInitialized) {
                                sensorManager.clearCallbacks()
                            }
                            scene.destroy()
                        }
                    }
                }.onFailure { Log.e(TAG, "Error destroying render loop", it) }
            }

            currentSettings = SimulationSettings.fromSnapshot(emptyMap<String, Any?>())
            super.onDestroy()
        }

        fun handleTrimMemory(level: Int) {
            if (!::scene.isInitialized || !::renderLoop.isInitialized) return
            renderLoop.post {
                runCatching { scene.onTrimMemory(level, isVisible) }
                    .onFailure { Log.e(TAG, "Error handling onTrimMemory($level)", it) }
            }
        }

        /**
         * Report wallpaper colors to the system for Material You dynamic theming.
         * Uses current sky and terrain colors based on time of day.
         */
        override fun onComputeColors(): WallpaperColors? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
            try {
                val simState = if (::scene.isInitialized) scene.getSimulationState() else null
                val phaseVal = simState?.getAtmospherePhase() ?: -1f
                val phase = bucketAtmospherePhase(phaseVal)
                
                val (primary, secondary, tertiary) = when (phase) {
                    1 -> Triple(  // Dawn
                        RenderConstants.SKY_DAWN_MID,
                        RenderConstants.SKY_DAWN_BOTTOM,
                        RenderConstants.HILL_BASE_COLOR
                    )
                    2 -> Triple(  // Day
                        RenderConstants.SKY_DAY_TOP,
                        RenderConstants.SKY_DAY_BOTTOM,
                        RenderConstants.HILL_BASE_COLOR
                    )
                    3 -> Triple(  // Dusk
                        RenderConstants.SKY_DUSK_MID,
                        RenderConstants.SKY_DUSK_BOTTOM,
                        RenderConstants.HILL_BASE_COLOR
                    )
                    else -> Triple(  // Night
                        RenderConstants.SKY_NIGHT_TOP,
                        RenderConstants.SKY_NIGHT_MID,
                        RenderConstants.HILL_BASE_COLOR
                    )
                }
                val hints = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    when (phase) {
                        2 -> WallpaperColors.HINT_SUPPORTS_DARK_TEXT
                        0 -> WallpaperColors.HINT_SUPPORTS_DARK_THEME
                        else -> 0
                    }
                } else {
                    0
                }
                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    WallpaperColors(
                        Color.valueOf(primary),
                        Color.valueOf(secondary),
                        Color.valueOf(tertiary),
                        hints
                    )
                } else {
                    WallpaperColors(
                        Color.valueOf(primary),
                        Color.valueOf(secondary),
                        Color.valueOf(tertiary)
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in onComputeColors", e)
                return null
            }
        }

        private fun startSettingsCollection() {
            if (settingsCollectionJob != null) return

            settingsCollectionJob = engineScope.launch {
                settingsRepository.settingsFlow.collect { settings ->
                    applySettings(settings)
                }
            }
        }

        private fun registerPowerSaveReceiver() {
            if (powerSaveReceiver != null) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    powerSaveActive = powerManager?.isPowerSaveMode == true
                }
            }
            powerSaveReceiver = receiver
            runCatching {
                ContextCompat.registerReceiver(
                    this@WeatherWallpaper,
                    receiver,
                    IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }.onFailure { Log.e(TAG, "Failed to register power-save receiver", it) }
        }

        private fun unregisterPowerSaveReceiver() {
            val receiver = powerSaveReceiver ?: return
            powerSaveReceiver = null
            runCatching { this@WeatherWallpaper.unregisterReceiver(receiver) }
                .onFailure { Log.e(TAG, "Failed to unregister power-save receiver", it) }
        }

        private fun applySettings(settings: SimulationSettings) {
            currentSettings = settings

            try {
                targetFps = settings.getString(PreferenceKeys.MAX_FPS, PreferenceDefaults.MAX_FPS).toIntOrNull() ?: 30
                targetFps = targetFps.coerceIn(10, 60)
                
                // Idle mode for battery optimization
                idleModeEnabled = settings.getBoolean(PreferenceKeys.IDLE_MODE_ENABLED, PreferenceDefaults.IDLE_ENABLED)
                idleFps = settings.getInt(PreferenceKeys.IDLE_FPS, PreferenceDefaults.IDLE_FPS).coerceIn(5, 20)
                // Idle timeout is now a ListPreference (String) with values in seconds
                idleTimeoutMs = (settings.getString(PreferenceKeys.IDLE_TIMEOUT, PreferenceDefaults.IDLE_TIMEOUT).toLongOrNull() ?: 5L) * 1000L
                
                // Push full immutable settings snapshot into the scene graph on the render thread.
                if (::scene.isInitialized && ::renderLoop.isInitialized) {
                    renderLoop.post {
                        runCatching { scene.reloadSettings(settings) }
                            .onFailure { Log.e(TAG, "Error reloading scene settings", it) }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading prefs", e)
            }
        }

        // Performance tracking for debug logging (render thread only)
        private var frameCount = 0L
        private var totalDrawTimeMs = 0L
        private var lastLogTime = 0L
        private var maxFrameTimeMs = 0L
        
        // Idle mode for battery optimization: reduce FPS when scene is static
        @Volatile private var idleModeEnabled = true
        @Volatile private var idleFps = 10  // Frame rate when idle (minimal updates for time/weather changes)
        private var lastActivityTimeMs = 0L
        @Volatile private var idleTimeoutMs = 5000L  // 5 seconds of no activity before entering idle
        @Volatile private var isIdle = false

        internal fun computeEffectiveFps(): Int {
            val activeFps = if (powerSaveActive) minOf(targetFps, POWER_SAVE_MAX_FPS) else targetFps
            return (if (isIdle) idleFps else activeFps).coerceAtLeast(1)
        }
        
        // Check if there's any scene activity (parallax movement, weather, etc.)
        private fun checkSceneActivity(): Boolean {
            if (!::scene.isInitialized) return false
            // Consider active if:
            // 1. Parallax is moving (sensor input detected)
            // 2. Weather effects are active
            // 3. Random events are playing
            val parallaxActive = scene.isParallaxActive()
            val weatherActive = scene.isWeatherActive()
            val eventsActive = scene.hasActiveEvents()
            
            return parallaxActive || weatherActive || eventsActive
        }

        private fun updateIdleState() {
            val nowMs = SystemClock.uptimeMillis()
            if (idleModeEnabled) {
                if (checkSceneActivity()) {
                    lastActivityTimeMs = nowMs
                    isIdle = false
                } else if (nowMs - lastActivityTimeMs > idleTimeoutMs) {
                    isIdle = true
                }
            } else {
                isIdle = false
            }
        }

        private fun trackPerfMetrics(dt: Long) {
            if (!BuildConfig.DEBUG) return
            val now = SystemClock.uptimeMillis()
            frameCount++
            totalDrawTimeMs += dt
            if (dt > maxFrameTimeMs) maxFrameTimeMs = dt

            val elapsedLogMs = now - lastLogTime
            if (elapsedLogMs > 5000) {
                val avgFrameMs = if (frameCount > 0) totalDrawTimeMs / frameCount else 0
                val actualFps = (frameCount * 1000L) / elapsedLogMs
                val idleInfo = if (isIdle) " (IDLE)" else ""
                Log.d(TAG, "Perf: ${frameCount} frames, avg=${avgFrameMs}ms, max=${maxFrameTimeMs}ms, ~${actualFps}fps$idleInfo")
                frameCount = 0L
                totalDrawTimeMs = 0L
                maxFrameTimeMs = 0L
                lastLogTime = now
            }
        }
        
        private fun startRender() {
            if (!isVisible || !::renderLoop.isInitialized) return
            renderLoop.start {
                frameCount = 0L
                totalDrawTimeMs = 0L
                lastLogTime = SystemClock.uptimeMillis()
                maxFrameTimeMs = 0L
                lastActivityTimeMs = lastLogTime
                isIdle = false
                if (::scene.isInitialized) {
                    runCatching { scene.start() }
                        .onFailure { Log.e(TAG, "scene.start() failed, continuing without sensors", it) }
                }
            }
        }

        private fun stopRender() {
            if (!::renderLoop.isInitialized) return
            renderLoop.stop {
                if (::scene.isInitialized) {
                    scene.stop()
                }
            }
        }

        private fun renderSceneFrame(canvas: Canvas, deltaTimeMs: Long) {
            if (!::scene.isInitialized) return

            // Clear canvas with sky-matched color (defensive: invisible if overscan is correct)
            canvas.drawColor(fallbackSkyClearColor(lastAtmospherePhase))

            // Parallax scene (sky, clouds, mountains, trees, weather overlays, seasonal)
            // Pass actual frame delta for accurate physics/smoothing
            scene.render(canvas, deltaTimeMs, isIdle)
            
            // Notify system when atmosphere phase changes (dawn/day/dusk/night)
            // for Material You dynamic theming updates
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val state = scene.getSimulationState()
                // Bucket: -1=night, -0.5=blue hour, 0=golden hour, 1=day
                val phaseVal = state?.getAtmospherePhase() ?: -1f
                val currentPhase = bucketAtmospherePhase(phaseVal)
                if (currentPhase != lastAtmospherePhase && lastAtmospherePhase >= 0) {
                    notifyColorsChanged()
                }
                lastAtmospherePhase = currentPhase
            }
        }

    }
}
