package info.olli.weatherlwp.rendering

import android.graphics.Path
import android.os.Trace
import info.olli.weatherlwp.simulation.SimulationState

/**
 * Pure hill silhouette, frost contour, and ridge self-shadow path builders extracted from [TerrainLayer].
 */
internal object TerrainHillGeometry {
    private const val HILL_SHADOW_RAY_LENGTH = 0.16f
    private const val HILL_SHADOW_MAX_DEPTH = 0.028f
    private const val HILL_SHADOW_RAY_SAMPLES = 4

    internal data class HillPathsResult(
        val fillPaths: Array<Path?>,
        val frostPaths: Array<Path?>,
        val minYs: FloatArray
    )

    fun <T> buildHillPaths(
        hills: List<T>,
        width: Float,
        height: Float,
        transform: WorldViewportTransform,
        hillYAtWorldX: (worldX: Float, hill: T) -> Float
    ): HillPathsResult {
        if (hills.isEmpty() || width <= 0f || height <= 0f) {
            return HillPathsResult(emptyArray(), emptyArray(), FloatArray(0))
        }

        Trace.beginSection("WeatherWall.GeometryBuild")
        try {
            val parallaxMargin = height * 0.3f
            val padding = height * 0.45f + width * 0.1f  // parallax + edge padding
            val startX = -padding
            val endX = width + padding
            // Number of line segments: ~3px per step for smooth curves
            val numSteps = ((endX - startX) / 3f).toInt().coerceIn(80, 800)
            val stepX = (endX - startX) / numSteps
            val bottomY = height + parallaxMargin

            val paths = arrayOfNulls<Path>(hills.size)
            val contours = arrayOfNulls<Path>(hills.size)
            val minYs = FloatArray(hills.size)

            for (h in hills.indices) {
                val hill = hills[h]
                val fill = Path()
                val contour = Path()
                var minY = bottomY

                fill.moveTo(startX, bottomY)
                for (i in 0..numSteps) {
                    val screenX = startX + i * stepX
                    val worldX = (screenX - transform.centerX) / transform.heightScale
                    val y = hillYAtWorldX(worldX, hill) * height
                    if (y < minY) minY = y
                    fill.lineTo(screenX, y)
                    if (i == 0) contour.moveTo(screenX, y) else contour.lineTo(screenX, y)
                }
                fill.lineTo(endX, bottomY)
                fill.close()

                paths[h] = fill
                contours[h] = contour
                minYs[h] = minY
            }

            return HillPathsResult(paths, contours, minYs)
        } finally {
            Trace.endSection()
        }
    }

    /**
     * Build per-hill ridge-shadow bands for the current light direction.
     *
     * Each hill layer is a 1-D height field, so a point on the surface is in shadow when the
     * ray toward the light passes below the terrain further along.
     */
    fun <T> buildHillShadowBands(
        hills: List<T>,
        width: Float,
        height: Float,
        transform: WorldViewportTransform,
        state: SimulationState,
        hillYAtWorldX: (worldX: Float, hill: T) -> Float
    ): Array<Path?> {
        if (hills.isEmpty() || width <= 0f || height <= 0f) {
            return emptyArray()
        }

        Trace.beginSection("WeatherWall.HillShadowBuild")
        try {
            val padding = height * 0.45f + width * 0.1f
            val startX = -padding
            val endX = width + padding
            val numSteps = ((endX - startX) / 6f).toInt().coerceIn(60, 400)
            val stepX = (endX - startX) / numSteps

            val rayLen = height * HILL_SHADOW_RAY_LENGTH
            val rayDx = state.lightDirX * rayLen / transform.heightScale
            val rayRise = state.lightElevation01 * rayLen
            val softness = (height * 0.005f).coerceAtLeast(1f)
            val maxDepth = height * HILL_SHADOW_MAX_DEPTH

            val surfaceYs = FloatArray(numSteps + 1)
            val depths = FloatArray(numSteps + 1)
            val paths = arrayOfNulls<Path>(hills.size)

            for (h in hills.indices) {
                val hill = hills[h]
                var anyShadow = false
                for (i in 0..numSteps) {
                    val screenX = startX + i * stepX
                    val worldX = (screenX - transform.centerX) / transform.heightScale
                    val y0 = hillYAtWorldX(worldX, hill) * height
                    surfaceYs[i] = y0
                    var buried = 0f
                    for (s in 1..HILL_SHADOW_RAY_SAMPLES) {
                        val t = s.toFloat() / HILL_SHADOW_RAY_SAMPLES
                        val sampleY = hillYAtWorldX(worldX + rayDx * t, hill) * height
                        val d = (y0 - rayRise * t) - sampleY
                        if (d > buried) buried = d
                    }
                    val occlusion = (buried / softness).coerceIn(0f, 1f)
                    depths[i] = maxDepth * occlusion
                    if (occlusion > 0f) anyShadow = true
                }

                if (!anyShadow) {
                    paths[h] = null
                } else {
                    val band = Path()
                    band.moveTo(startX, surfaceYs[0])
                    for (i in 1..numSteps) band.lineTo(startX + i * stepX, surfaceYs[i])
                    for (i in numSteps downTo 0) {
                        band.lineTo(startX + i * stepX, surfaceYs[i] + depths[i])
                    }
                    band.close()
                    paths[h] = band
                }
            }

            return paths
        } finally {
            Trace.endSection()
        }
    }

    /** Horizontal bias of hill shading toward the light. Zero at noon or when shadows are disabled. */
    fun computeHillLightBias(state: SimulationState): Float {
        if (!state.shadowsEnabled) return 0f
        return state.lightDirX * (1f - state.lightElevation01) * state.getEffectiveShadowStrength()
    }
}
