package info.olli.weatherlwp.rendering

import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withRotation

/**
 * Procedural tileable surface textures used by [TerrainLayer] (grass blades and autumn leaf carpet).
 * Extracted from [TerrainLayer] to isolate bitmap shader generation from hill/vegetation rendering.
 */
internal class TerrainTextureFactory {
    companion object {
        const val GRASS_TILE = 160
        const val LEAF_CARPET_TILE = 256
    }

    private var grassPaint: Paint? = null
    private var grassScaleHeight = 0f
    private var leafCarpetPaint: Paint? = null

    /**
     * Soft, painterly tileable autumn leaf-litter texture drawn translucently over
     * near-to-mid hills. Uses a transparent base so the hill's vertical shading and
     * atmospheric haze remain intact instead of turning into flat high-frequency noise.
     */
    fun getLeafCarpetPaint(): Paint {
        return leafCarpetPaint ?: Paint().apply {
            isAntiAlias = true
            isFilterBitmap = true
            val tile = createBitmap(LEAF_CARPET_TILE, LEAF_CARPET_TILE)
            val tileCanvas = Canvas(tile)
            val leafDrawPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
            val palette = intArrayOf(
                Color.rgb(168, 76, 30),    // Muted burnt sienna
                Color.rgb(176, 118, 38),   // Warm golden ochre
                Color.rgb(142, 54, 28),    // Deep autumn russet
                Color.rgb(192, 144, 52),   // Soft amber-gold
                Color.rgb(118, 66, 28),    // Earthy leaf-litter brown
                Color.rgb(156, 86, 32)     // Warm chestnut
            )
            val rng = kotlin.random.Random(913)
            val tileF = LEAF_CARPET_TILE.toFloat()

            // Pass 1: broad, soft tonal dapples so the ground reads as organic leaf drifts
            repeat(120) {
                val lx = rng.nextFloat() * tileF
                val ly = rng.nextFloat() * tileF
                val rx = 18f + rng.nextFloat() * 28f
                val ry = rx * (0.45f + rng.nextFloat() * 0.28f)
                val rot = rng.nextFloat() * 360f
                val baseColor = palette[rng.nextInt(palette.size)]
                leafDrawPaint.color = baseColor
                leafDrawPaint.alpha = 18 + rng.nextInt(22)
                for (ox in -1..1) for (oy in -1..1) {
                    val cx = lx + ox * tileF
                    val cy = ly + oy * tileF
                    if (cx + rx < 0f || cx - rx > tileF || cy + rx < 0f || cy - rx > tileF) continue
                    tileCanvas.withRotation(rot, cx, cy) {
                        tileCanvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, leafDrawPaint)
                    }
                }
            }

            // Pass 2: soft, painterly oval leaf flecks (low contrast so the carpet blends naturally)
            repeat(180) {
                val lx = rng.nextFloat() * tileF
                val ly = rng.nextFloat() * tileF
                val rx = 5.0f + rng.nextFloat() * 5.5f
                val ry = rx * (0.45f + rng.nextFloat() * 0.20f)
                val rot = rng.nextFloat() * 360f
                val baseColor = palette[rng.nextInt(palette.size)]
                val shade = 0.85f + rng.nextFloat() * 0.20f
                leafDrawPaint.color = Color.rgb(
                    (Color.red(baseColor) * shade).toInt().coerceIn(0, 255),
                    (Color.green(baseColor) * shade).toInt().coerceIn(0, 255),
                    (Color.blue(baseColor) * shade).toInt().coerceIn(0, 255)
                )
                leafDrawPaint.alpha = 24 + rng.nextInt(28)
                for (ox in -1..1) for (oy in -1..1) {
                    val cx = lx + ox * tileF
                    val cy = ly + oy * tileF
                    if (cx + rx < 0f || cx - rx > tileF || cy + rx < 0f || cy - rx > tileF) continue
                    tileCanvas.withRotation(rot, cx, cy) {
                        tileCanvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, leafDrawPaint)
                    }
                }
            }
            shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }.also { leafCarpetPaint = it }
    }

    /** Tileable dark/light blade strokes; drawn with low alpha so they only add texture. */
    fun getGrassTexturePaint(height: Float): Paint {
        val paint = grassPaint ?: Paint().apply {
            val tile = createBitmap(GRASS_TILE, GRASS_TILE)
            val tileCanvas = Canvas(tile)
            val blade = Paint().apply { isAntiAlias = true; strokeWidth = 1.2f; strokeCap = Paint.Cap.ROUND }
            val random = kotlin.random.Random(77)
            repeat(220) {
                val bx = random.nextFloat() * GRASS_TILE
                val by = random.nextFloat() * GRASS_TILE
                val length = 3f + random.nextFloat() * 6f
                val tilt = (random.nextFloat() - 0.5f) * 3f
                blade.color = if (random.nextFloat() < 0.6f) Color.BLACK else Color.WHITE
                // Wrapped copies keep the tile seamless
                for (ox in -1..1) for (oy in -1..1) {
                    val sx = bx + ox * GRASS_TILE
                    val sy = by + oy * GRASS_TILE
                    tileCanvas.drawLine(sx, sy, sx + tilt, sy - length, blade)
                }
            }
            shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }.also { grassPaint = it }
        if (grassScaleHeight != height) {
            grassScaleHeight = height
            val scale = (height / RenderConstants.REFERENCE_HEIGHT).coerceAtLeast(0.5f)
            paint.shader.setLocalMatrix(Matrix().apply { setScale(scale, scale) })
        }
        return paint
    }

    fun release() {
        grassPaint = null
        grassScaleHeight = 0f
        leafCarpetPaint = null
    }
}
