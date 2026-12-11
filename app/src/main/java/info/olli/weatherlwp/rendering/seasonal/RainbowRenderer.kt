package info.olli.weatherlwp.rendering.seasonal

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import info.olli.weatherlwp.PreferenceDefaults
import info.olli.weatherlwp.simulation.SimulationSettings

/** St. Patrick's Day shimmering rainbow arc with edge and vertical fades. */
internal class RainbowRenderer {

    private val rainbowColors = intArrayOf(
        Color.rgb(255, 0, 0),      // Red
        Color.rgb(255, 127, 0),    // Orange
        Color.rgb(255, 255, 0),    // Yellow
        Color.rgb(0, 255, 0),      // Green
        Color.rgb(0, 0, 255),      // Blue
        Color.rgb(75, 0, 130),     // Indigo
        Color.rgb(148, 0, 211)     // Violet
    )

    private var rainbowPhase = 0f

    // Pre-allocated paint for rainbow bands (avoid allocation in render loop)
    private val rainbowBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }

    // Cached origin-centered rainbow shaders — only depend on arcRadius (no per-frame Shader allocations)
    private var cachedArcRadius = -1f
    private val cachedBandShaders = arrayOfNulls<android.graphics.ComposeShader>(rainbowColors.size)

    private var rainbowPositionX = PreferenceDefaults.RAINBOW_POSITION_X    // 0-100, horizontal position (50 = center)
    private var rainbowPositionY = PreferenceDefaults.RAINBOW_POSITION_Y    // 0-100, vertical position (0 = top, 100 = bottom)
    private var rainbowSize = PreferenceDefaults.RAINBOW_SIZE               // 10-120, size percentage

    fun applySettings(settings: SimulationSettings) {
        rainbowPositionX = settings.getInt("pref_rainbow_position_x", PreferenceDefaults.RAINBOW_POSITION_X).coerceIn(0, 100)
        rainbowPositionY = settings.getInt("pref_rainbow_position_y", PreferenceDefaults.RAINBOW_POSITION_Y).coerceIn(0, 100)
        rainbowSize = settings.getInt("pref_rainbow_size", PreferenceDefaults.RAINBOW_SIZE).coerceIn(10, 120)
    }

    fun draw(
        canvas: Canvas,
        screenWidth: Int,
        screenHeight: Int,
        parallaxOffsetX: Float = 0f,
        parallaxOffsetY: Float = 0f,
        alphaScale: Float = 1f
    ) {
        if (alphaScale <= 0.01f) return
        rainbowPhase = (rainbowPhase + 0.02f) % (2f * kotlin.math.PI.toFloat())

        // Position and size based on settings
        val centerX = screenWidth * (rainbowPositionX / 100f) + parallaxOffsetX
        val baseY = screenHeight * (rainbowPositionY / 100f) + parallaxOffsetY
        val sizeMultiplier = rainbowSize / 100f
        // Keep rainbow size stable across portrait/landscape by anchoring to height.
        // Width cap prevents clipping on very narrow canvases.
        val arcRadius = (screenHeight * 0.36f * sizeMultiplier)
            .coerceAtMost(screenWidth * 0.48f)

        // Full semi-circle: 180° to 360° (or equivalently 180° sweep starting at 180°)
        val startAngle = 180f
        val sweepAngle = 180f

        // Rebuild origin-centered composite shaders only when arcRadius changes
        if (cachedArcRadius != arcRadius || cachedBandShaders[0] == null) {
            val fadeTop = -arcRadius * 0.6f
            val fadeBottom = arcRadius * 0.1f
            val fadeShader = android.graphics.LinearGradient(
                0f, fadeTop,
                0f, fadeBottom,
                intArrayOf(Color.WHITE, Color.WHITE, Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            val stops = floatArrayOf(0f, 0.47f, 0.54f, 0.75f, 0.96f, 0.995f, 1f)
            for (i in rainbowColors.indices) {
                val bandColor = rainbowColors[i]
                val transparentColor = Color.argb(0, Color.red(bandColor), Color.green(bandColor), Color.blue(bandColor))
                val visibleColor = Color.argb(255, Color.red(bandColor), Color.green(bandColor), Color.blue(bandColor))
                val sweepGradient = android.graphics.SweepGradient(
                    0f, 0f,
                    intArrayOf(
                        transparentColor,
                        transparentColor,
                        visibleColor,
                        visibleColor,
                        visibleColor,
                        transparentColor,
                        transparentColor
                    ),
                    stops
                )
                cachedBandShaders[i] = android.graphics.ComposeShader(
                    sweepGradient,
                    fadeShader,
                    android.graphics.PorterDuff.Mode.DST_IN
                )
            }
            cachedArcRadius = arcRadius
        }

        canvas.save()
        canvas.translate(centerX, baseY)
        // Draw rainbow arc bands from outer (red) to inner (violet)
        val bandWidth = arcRadius * 0.055f
        for (i in rainbowColors.indices.reversed()) {
            val bandRadius = arcRadius - i * bandWidth

            // Shimmer effect - subtle pulsing
            val shimmer = kotlin.math.sin(rainbowPhase + i * 0.5f) * 0.1f + 0.9f
            val centerAlpha = (90 * shimmer * alphaScale.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)

            rainbowBandPaint.strokeWidth = bandWidth
            rainbowBandPaint.shader = cachedBandShaders[i]
            rainbowBandPaint.alpha = centerAlpha

            // Draw full semi-circle arc (180° sweep from 180°) in origin-centered space
            canvas.drawArc(
                -bandRadius,
                -bandRadius,
                bandRadius,
                bandRadius,
                startAngle, sweepAngle, false, rainbowBandPaint
            )
        }
        rainbowBandPaint.shader = null
        rainbowBandPaint.alpha = 255
        canvas.restore()

        // Clear shader to avoid affecting other drawing
        rainbowBandPaint.shader = null
    }
}
