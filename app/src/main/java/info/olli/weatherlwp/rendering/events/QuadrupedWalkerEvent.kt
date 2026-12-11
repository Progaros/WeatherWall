package info.olli.weatherlwp.rendering.events

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import info.olli.weatherlwp.parallax.ParallaxCalculator
import info.olli.weatherlwp.rendering.RenderConstants
import info.olli.weatherlwp.util.ColorMath

/**
 * Shared boilerplate for ground animals walking a horizontal path along the hill contour.
 *
 * Consumes no random values itself: subclasses keep drawing their own randoms in their
 * original order and expose the results through the abstract properties, which the base
 * only reads after construction.
 */
abstract class QuadrupedWalkerEvent : RandomEvent {
    override val layer = EventLayer.GROUND

    protected abstract val traversal: EventTraversal.HorizontalPath
    protected abstract val speed: Float
    /** Ground Y ratio used when no terrain data is available. */
    protected abstract val fallbackGroundY: Float

    protected val startX: Float get() = traversal.startX
    protected val direction: Float get() = traversal.direction

    protected val path = Path()

    protected var sceneDullness: Float = 0f
        private set
    protected var sceneNight: Float = 0f
        private set

    override fun setSceneContext(dullness: Float, night: Float, windDirX: Float, windStrength: Float, windGust: Float) {
        sceneDullness = dullness
        sceneNight = night
    }

    /**
     * Shade an animal colour with the same atmospheric haze, overcast dullness and night tint
     * used by the terrain band at [depthFactor], so animals sit inside the scene instead of
     * glowing like pasted sprites.
     */
    protected fun animalColor(baseColor: Int, ambientColor: Int): Int {
        val nearness = ((depthFactor - RenderConstants.PARALLAX_HILLS_MIN) /
            (RenderConstants.PARALLAX_HILLS_MAX - RenderConstants.PARALLAX_HILLS_MIN).coerceAtLeast(0.01f))
            .coerceIn(0f, 1f)
        val lightLevel = (1f - sceneNight).coerceIn(0.15f, 1f)
        val haze = maxOf(0.18f, RenderConstants.bandHaze(nearness, lightLevel))
        val lit = RenderConstants.sceneLight(baseColor, ambientColor, haze, sceneDullness, sceneNight)
        val nightDim = 1f - 0.55f * sceneNight.coerceIn(0f, 1f)
        val dimmed = ColorMath.darkenColor(lit, nightDim)
        val alpha = Color.alpha(baseColor)
        return if (alpha == 255) dimmed else Color.argb(alpha, Color.red(dimmed), Color.green(dimmed), Color.blue(dimmed))
    }

    /** Soft ground contact shadow beneath the animal's feet in facing-local coordinates. */
    protected fun drawContactShadow(canvas: Canvas, paint: Paint, halfW: Float, halfH: Float, footY: Float) {
        val alpha = (48f * (1f - sceneDullness * 0.45f) * (1f - sceneNight * 0.55f)).toInt().coerceIn(0, 60)
        if (alpha <= 2) return
        val prevColor = paint.color
        paint.color = Color.argb(alpha, 0, 0, 0)
        canvas.drawOval(-halfW, footY - halfH, halfW, footY + halfH, paint)
        paint.color = prevColor
    }

    /** Maps raw elapsed time to time spent moving; override for animals that pause. */
    protected open fun movingElapsedMs(elapsedMs: Long): Long = elapsedMs

    protected fun xAt(movingMs: Long): Float = startX + direction * speed * movingMs

    /**
     * X ratio at [screenHeight]; draw() and the sort/preview anchors all go through this.
     * Default scales elapsed time first, then applies [movingElapsedMs].
     */
    protected open fun traversalX(absoluteTimeMs: Long, screenHeight: Float): Float =
        xAt(movingElapsedMs(EventTraversal.scaledElapsed(absoluteTimeMs - spawnTimeMs, screenHeight)))

    protected fun currentX(absoluteTimeMs: Long): Float =
        traversalX(absoluteTimeMs, RenderConstants.REFERENCE_HEIGHT)

    protected fun groundY(x: Float, hillHeightProvider: EventTerrainProvider?): Float =
        hillHeightProvider?.invoke(x, depthFactor) ?: fallbackGroundY

    override fun getCurrentYRatio(
        absoluteTimeMs: Long,
        hillHeightProvider: EventTerrainProvider?,
        screenHeight: Float
    ): Float = groundY(traversalX(absoluteTimeMs, screenHeight), hillHeightProvider)

    override fun getPreviewAnchorXRatio(absoluteTimeMs: Long): Float = currentX(absoluteTimeMs)

    /** Saves the canvas and applies the parallax offset for [depthFactor]; pair with restore(). */
    protected fun saveParallax(canvas: Canvas, parallaxCalculator: ParallaxCalculator) {
        val px = parallaxCalculator.getOffsetXForDepth(depthFactor)
        val py = parallaxCalculator.getOffsetYForDepth(depthFactor)
        canvas.save()
        canvas.translate(px, py)
    }

    /** Saves the canvas, moves the origin to ([x], [y]) and mirrors when walking left; pair with restore(). */
    protected fun saveFacing(canvas: Canvas, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        if (direction < 0f) canvas.scale(-1f, 1f)
    }
}
