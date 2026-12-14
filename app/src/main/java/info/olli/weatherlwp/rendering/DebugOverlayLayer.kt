package info.olli.weatherlwp.rendering

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import info.olli.weatherlwp.parallax.ParallaxCalculator
import info.olli.weatherlwp.simulation.SimulationSettings
import info.olli.weatherlwp.simulation.SimulationState
import java.util.Locale

/**
 * Debug overlay layer that displays performance and state information.
 * Renders on top of vignette so it's always visible.
 * 
 * Displays selectable info:
 * - FPS (current and average)
 * - Frame time in ms
 * - Power saving / idle mode status
 * - Time of day
 * - Weather type
 * - Wind strength
 * - Cloud density
 * - Active events count
 * - Moon phase (at night)
 * - Parallax offset
 */
class DebugOverlayLayer(private val context: Context) : SceneLayer {
    override val layerType = LayerType.DEBUG_OVERLAY
    
    // Available debug data items
    enum class DebugItem(val key: String, val label: String) {
        FPS("fps", "FPS"),
        FRAME_TIME("frame_time", "Frame Time"),
        POWER_MODE("power_mode", "Power Mode"),
        TIME_OF_DAY("time_of_day", "Time of Day"),
        WEATHER("weather", "Weather"),
        WIND("wind", "Wind"),
        CLOUDS("clouds", "Cloud Density"),
        EVENTS("events", "Active Events"),
        MOON("moon", "Moon Phase"),
        PARALLAX("parallax", "Parallax Offset"),
        SIMULATION("simulation", "Simulation")
    }
    
    private var enabled = false
    private var enabledItems = mutableSetOf<DebugItem>()
    private var simulationEnabled = false
    
    private var height = 0f
    
    // Frame timing
    private var lastFrameTimeNanos = 0L
    private var currentFps = 0f
    private var avgFps = 0f
    private var frameTimeMs = 0f
    private var frameCount = 0
    private var fpsAccumulator = 0f
    private val FPS_SAMPLE_SIZE = 30
    
    // External state (set by ParallaxScene)
    var activeEventCount: Int = 0
    var isIdleMode: Boolean = false
    var parallaxOffsetX: Float = 0f
    var parallaxOffsetY: Float = 0f
    
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 0, 0, 0)
        style = Paint.Style.FILL
    }
    
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        typeface = Typeface.MONOSPACE
    }
    
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 150, 255, 150)  // Light green for values
        textSize = 28f
        typeface = Typeface.MONOSPACE
    }
    
    private val warningPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 255, 150, 100)  // Orange for warnings
        textSize = 28f
        typeface = Typeface.MONOSPACE
    }
    
    private val enabledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 80, 220, 80)  // Green for enabled
        textSize = 28f
        typeface = Typeface.MONOSPACE
    }
    
    private val disabledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 220, 80, 80)  // Red for disabled
        textSize = 28f
        typeface = Typeface.MONOSPACE
    }
    
    init {
        reloadSettings(SimulationSettings.fromSnapshot(emptyMap<String, Any?>()))
    }
    
    override fun resize(w: Float, h: Float) {
        height = h
        // Scale text size based on screen density
        val scaleFactor = (h / 2000f).coerceIn(0.6f, 1.5f)
        textPaint.textSize = 28f * scaleFactor
        valuePaint.textSize = 28f * scaleFactor
        warningPaint.textSize = 28f * scaleFactor
        enabledPaint.textSize = 28f * scaleFactor
        disabledPaint.textSize = 28f * scaleFactor
    }
    
    override fun update(state: SimulationState, deltaTimeMs: Long) {
        if (!enabled) return
        
        // Calculate FPS
        val currentNanos = System.nanoTime()
        if (lastFrameTimeNanos > 0) {
            val deltaNanos = currentNanos - lastFrameTimeNanos
            frameTimeMs = deltaNanos / 1_000_000f
            currentFps = 1_000_000_000f / deltaNanos
            
            // Accumulate for average
            fpsAccumulator += currentFps
            frameCount++
            
            if (frameCount >= FPS_SAMPLE_SIZE) {
                avgFps = fpsAccumulator / frameCount
                fpsAccumulator = 0f
                frameCount = 0
            }
        }
        lastFrameTimeNanos = currentNanos
    }
    
    private class DebugLine(
        var label: String = "",
        var value: String = "",
        var isWarning: Boolean = false
    )

    // Pre-allocated line pool and StringBuilder to avoid per-frame List/Triple allocations
    private val linePool = Array(DebugItem.entries.size) { DebugLine() }
    private val sb = StringBuilder(64)

    private fun formatOneDecimal(value: Float): String {
        sb.setLength(0)
        val scaled = kotlin.math.round(value * 10f).toInt()
        if (scaled < 0) sb.append('-')
        val absScaled = kotlin.math.abs(scaled)
        sb.append(absScaled / 10).append('.').append(absScaled % 10)
        return sb.toString()
    }

    override fun draw(canvas: Canvas, state: SimulationState, parallaxCalculator: ParallaxCalculator) {
        if (!enabled || enabledItems.isEmpty()) return
        
        var lineCount = 0
        var hasSimulation = false

        // Populate pre-allocated line pool based on enabled items
        for (item in enabledItems) {
            if (lineCount >= linePool.size) break
            val line = linePool[lineCount++]
            when (item) {
                DebugItem.FPS -> {
                    sb.setLength(0)
                    val cur = kotlin.math.round(currentFps * 10f).toInt()
                    val avg = kotlin.math.round(avgFps * 10f).toInt()
                    sb.append(cur / 10).append('.').append(kotlin.math.abs(cur % 10))
                        .append(" / ")
                        .append(avg / 10).append('.').append(kotlin.math.abs(avg % 10))
                    line.label = "FPS (cur/avg):"
                    line.value = sb.toString()
                    line.isWarning = currentFps < 25f
                }
                DebugItem.FRAME_TIME -> {
                    sb.setLength(0)
                    val ft = kotlin.math.round(frameTimeMs * 10f).toInt()
                    sb.append(ft / 10).append('.').append(kotlin.math.abs(ft % 10)).append(" ms")
                    line.label = "Frame Time:"
                    line.value = sb.toString()
                    line.isWarning = frameTimeMs > 30f
                }
                DebugItem.POWER_MODE -> {
                    line.label = "Power Mode:"
                    line.value = if (isIdleMode) "IDLE (Power Save)" else "Normal"
                    line.isWarning = isIdleMode
                }
                DebugItem.TIME_OF_DAY -> {
                    val hours = state.timeOfDayHours.toInt()
                    val minutes = ((state.timeOfDayHours - hours) * 60).toInt()
                    val period = when {
                        state.isNight -> "Night"
                        state.isDawn -> "Dawn"
                        state.isDusk -> "Dusk"
                        else -> "Day"
                    }
                    sb.setLength(0)
                    if (hours < 10) sb.append('0')
                    sb.append(hours).append(':')
                    if (minutes < 10) sb.append('0')
                    sb.append(minutes).append(" (").append(period).append(')')
                    line.label = "Time:"
                    line.value = sb.toString()
                    line.isWarning = false
                }
                DebugItem.WEATHER -> {
                    line.label = "Weather:"
                    line.value = state.weather.name
                    line.isWarning = false
                }
                DebugItem.WIND -> {
                    sb.setLength(0)
                    sb.append(kotlin.math.round(state.windStrength * 100f).toInt())
                        .append("% @ ")
                        .append(kotlin.math.round(state.windDirection).toInt())
                        .append('°')
                    line.label = "Wind:"
                    line.value = sb.toString()
                    line.isWarning = state.windStrength > 0.8f
                }
                DebugItem.CLOUDS -> {
                    val cloudCount = state.getCloudCount()
                    sb.setLength(0)
                    sb.append(cloudCount).append(" (")
                    if (state.cloudDensity.name == "AUTO") {
                        sb.append((state.cloudCover * 100).toInt()).append("%)")
                    } else {
                        sb.append(state.cloudDensity.name).append(')')
                    }
                    line.label = "Clouds:"
                    line.value = sb.toString()
                    line.isWarning = false
                }
                DebugItem.EVENTS -> {
                    line.label = "Events:"
                    line.value = activeEventCount.toString()
                    line.isWarning = false
                }
                DebugItem.MOON -> {
                    line.label = "Moon:"
                    line.value = if (state.isNight) {
                        when {
                            state.moonPhase < 0.1f || state.moonPhase > 0.9f -> "New"
                            state.moonPhase < 0.25f -> "Waxing Crescent"
                            state.moonPhase < 0.35f -> "First Quarter"
                            state.moonPhase < 0.45f -> "Waxing Gibbous"
                            state.moonPhase < 0.55f -> "Full"
                            state.moonPhase < 0.65f -> "Waning Gibbous"
                            state.moonPhase < 0.75f -> "Last Quarter"
                            else -> "Waning Crescent"
                        }
                    } else {
                        "N/A (day)"
                    }
                    line.isWarning = false
                }
                DebugItem.PARALLAX -> {
                    val ox = formatOneDecimal(parallaxOffsetX)
                    val oy = formatOneDecimal(parallaxOffsetY)
                    sb.setLength(0)
                    sb.append(ox).append(", ").append(oy)
                    line.label = "Parallax:"
                    line.value = sb.toString()
                    line.isWarning = false
                }
                DebugItem.SIMULATION -> {
                    hasSimulation = true
                    line.label = "Simulation:"
                    line.value = if (simulationEnabled) "true" else "false"
                    line.isWarning = false
                }
            }
        }
        
        if (lineCount == 0) return
        
        // Check if simulation item is present (needs extra line for button)
        val buttonLineExtra = if (hasSimulation) textPaint.textSize * 1.3f else 0f
        
        // Calculate background size dynamically based on content
        val padding = 16f
        val lineHeight = textPaint.textSize * 1.4f
        val bgHeight = lineCount * lineHeight + buttonLineExtra + padding * 2
        
        // Calculate minimum width needed for label + gap + value
        var maxContentWidth = 0f
        val labelValueGap = textPaint.textSize * 2f  // Gap between label and value
        for (i in 0 until lineCount) {
            val line = linePool[i]
            val labelWidth = textPaint.measureText(line.label)
            val paint = if (line.isWarning) warningPaint else valuePaint
            val valueWidth = paint.measureText(line.value)
            val totalWidth = labelWidth + labelValueGap + valueWidth
            if (totalWidth > maxContentWidth) maxContentWidth = totalWidth
        }
        
        // Minimum width to avoid overlapping (at least 400 scaled, or content width + padding)
        val minWidth = 400f * (textPaint.textSize / 28f)
        val bgWidth = maxOf(maxContentWidth + padding * 2, minWidth)
        
        // Position at bottom-left, above vignette
        val bgLeft = padding
        val bgTop = height - bgHeight - padding - (height * 0.08f)  // Above bottom vignette
        
        // Draw background
        canvas.drawRoundRect(bgLeft, bgTop, bgLeft + bgWidth, bgTop + bgHeight, 12f, 12f, backgroundPaint)
        
        // Draw lines
        var y = bgTop + padding + textPaint.textSize
        for (i in 0 until lineCount) {
            val line = linePool[i]
            // Draw label
            canvas.drawText(line.label, bgLeft + padding, y, textPaint)
            
            // Draw value (right-aligned area)
            val paint = if (line.isWarning) warningPaint else valuePaint
            val valueWidth = paint.measureText(line.value)
            canvas.drawText(line.value, bgLeft + bgWidth - padding - valueWidth, y, paint)
            
            y += lineHeight
            
            // Draw centered "Enabled"/"Disabled" button below simulation line
            if (line.label == "Simulation:") {
                val buttonPaint = if (simulationEnabled) enabledPaint else disabledPaint
                val buttonText = if (simulationEnabled) "Enabled" else "Disabled"
                val buttonWidth = buttonPaint.measureText(buttonText)
                val buttonX = bgLeft + (bgWidth - buttonWidth) / 2f
                canvas.drawText(buttonText, buttonX, y, buttonPaint)
                y += textPaint.textSize * 1.3f
            }
        }
    }
    
    override fun reloadSettings(settings: SimulationSettings) {
        enabled = settings.getBoolean("pref_debug_overlay_enabled", false)
        simulationEnabled = settings.debugEnabled

        // Load enabled items from settings snapshot
        enabledItems.clear()
        val raw = settings.snapshot["pref_debug_overlay_items"]
        val itemsSet = raw as? Set<*>
        if (itemsSet != null) {
            for (key in itemsSet) {
                val keyString = key as? String ?: continue
                DebugItem.entries.find { it.key == keyString }?.let { enabledItems.add(it) }
            }
        } else {
            // Default: show FPS and Frame Time
            enabledItems.add(DebugItem.FPS)
            enabledItems.add(DebugItem.FRAME_TIME)
        }
    }
    
    override fun destroy() {
        // No resources to release
    }
}
